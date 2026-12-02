// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.data.MathSnapshot
import com.lavacrafter.notes.data.MathSourceSnapshotStore
import com.lavacrafter.notes.data.toMathWidget
import com.lavacrafter.notes.data.toSnapshot
import com.lavacrafter.notes.math.compute.*
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * P7-B4: the host curve object. Its source (raw text, kind, typed range) is saved as source v10 and
 * reopened unchanged; its geometry is prepared per view by the plugin (math2/7), drawn, hit and
 * labelled like a function's; without curves in the plugin it keeps its text and is not drawn.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalSerializationApi::class)
class MathCurveObjectTest {
    private val circle = GeoObject.Curve("(\\cos(t), \\sin(t))", MathCurveKind.PARAMETRIC,
        MathScalarInput("0", 0.0), MathScalarInput("2\\pi", 2 * PI), color = Color.BLUE)
    private fun widget(shape: GeoObject = circle, id: Long = 7) = MathWidget(id = id, bounds = RectF(0f, 0f, 100f, 50f),
        contentViewport = RectF(-2f, -1f, 2f, 1f), geoObjects = listOf(shape), storageRole = MathWidgetStorageRole.WORKSPACE,
        workspaceId = 1, workspacePageId = 1)

    /** A plugin stand-in: the unit circle for any request, or no curves at all. */
    private fun curveResult(q: MathCurveQuery, kind: MathCurveKind = MathCurveKind.PARAMETRIC) = MathCurveResult(q, "fixture",
        MathFunctionStatus.READY, kind, (0..256).map { i -> val t = 2 * PI * i / 256; MathCurvePoint(cos(t), sin(t), i > 0) })
    private fun line(q: MathGraphQuery) = MathFunctionResult(q, "fixture", MathFunctionStatus.READY,
        ParsedGraphInput("x", "x", GraphOrientation.Y_OF_X), List(q.sampleCount) { i ->
            val axis = q.minAxis + (q.maxAxis - q.minAxis) * i / (q.sampleCount - 1)
            MathFunctionSample(axis, axis, i > 0)
        })

    @Test fun curveSourceIsVersion10AndReopensUnchanged() {
        val root = Files.createTempDirectory("math-curve-source-").toFile()
        try {
            val file = java.io.File(root, "math_snapshot.bin")
            val store = MathSourceSnapshotStore(ProtoBuf)
            val polar = GeoObject.Curve("r=2\\cos(3\\theta)", MathCurveKind.POLAR, MathScalarInput("-\\pi", -PI), MathScalarInput("\\pi", PI), label = "rose")
            val implicit = GeoObject.Curve("x^3+y^3=3xy", MathCurveKind.IMPLICIT)
            store.write(file, MathSnapshot(widgets = listOf(widget(circle, 1), widget(polar, 2), widget(implicit, 3)).map { it.toSnapshot() }))
            val read = store.read(file)!!
            assertEquals(10, read.version)
            val shapes = read.widgets.map { it.toMathWidget().geoObjects.single() as GeoObject.Curve }
            assertEquals(listOf(circle, polar, implicit).map { it.copy(metadata = null) }, shapes.map { it.copy(metadata = null) })
            // The raw text is the object's mathematical source; there is no v7 copy of a curve.
            assertEquals("r=2\\cos(3\\theta)", shapes[1].metadata!!.rawInputs["expression"])
            assertTrue(read.widgets.all { it.geoObjects.isEmpty() })
            store.write(file, read)
            assertEquals(shapes, store.read(file)!!.widgets.map { it.toMathWidget().geoObjects.single() })
            // Without curves the source stays v9, readable by older versions.
            store.write(file, MathSnapshot(widgets = listOf(widget(GeoObject.FunctionGraph("x", rawInput = "y=x")).toSnapshot())))
            assertEquals(9, store.read(file)!!.version)
        } finally { root.deleteRecursively() }
    }

    @Test fun rangesAreCheckedAgainstTheContract() {
        assertThrows(IllegalArgumentException::class.java) { circle.copy(parameterStart = MathScalarInput("3", 3.0), parameterEnd = MathScalarInput("1", 1.0)) }
        assertThrows(IllegalArgumentException::class.java) { circle.copy(parameterEnd = MathScalarInput("10^7", 1e7)) }
        // Implicit curves take no range.
        GeoObject.Curve("xy=1", MathCurveKind.IMPLICIT, MathScalarInput("3", 3.0), MathScalarInput("1", 1.0))
    }

    @Test fun demandsCarryTheViewThePixelSizeOfEachAxisAndTheRange() {
        val demand = functionDemands(listOf(widget())).single()
        val query = requireNotNull(demand.curve)
        assertNull(demand.query)
        assertEquals(circle.rawInput, query.input)
        assertEquals(listOf(-2.0, 2.0, -1.0, 1.0), listOf(query.minX, query.maxX, query.minY, query.maxY))
        // 100 × 50 document px over 4 × 2 content units, both axes 25 px per unit.
        assertEquals(.04, query.unitsPerPixelX, 1e-9); assertEquals(.04, query.unitsPerPixelY, 1e-9)
        assertEquals(0.0 to 2 * PI, query.parameterMin to query.parameterMax)
        query.validate()
        // Stretched: 100 px over 4 units across, 50 px over 1 unit up.
        val stretched = functionDemands(listOf(widget().copy(contentViewport = RectF(-2f, -.5f, 2f, .5f)))).single().curve!!
        assertEquals(.04, stretched.unitsPerPixelX, 1e-9); assertEquals(.02, stretched.unitsPerPixelY, 1e-9)
        // Zooming in on the document halves the pixel size.
        // (The document zoom is bucketed in 1/16 steps of ln zoom.)
        assertEquals(.02, functionDemands(listOf(widget()), RectF(0f, 0f, 100f, 50f), 2f).single().curve!!.unitsPerPixelX, 5e-4)
    }

    @Test fun preparedCurvesAreDrawnHitAndLabelledLikeFunctions() = runBlocking<Unit> {
        val curve = widget()
        val function = widget(GeoObject.FunctionGraph("x", rawInput = "y=x"), id = 8)
        val prepared = MathFunctionPreparer(evaluateCurve = { curveResult(it) }) { line(it) }.prepare(listOf(curve, function))
        assertEquals(2, prepared.functionCount)
        assertNotNull(prepared.geometryFor(curve, circle))
        val onCircle = curve.contentToDocument(Offset(1f, 0f))
        assertTrue(prepared.hitTest(curve, circle, onCircle, 2f))
        assertFalse(prepared.hitTest(curve, circle, curve.contentToDocument(Offset(0f, 0f)), 2f))
        assertEquals(MathWidgetPickTarget.Widget(curve.id), curve.hitTestGeometry(onCircle, 2f, prepared))
        assertNotNull(prepared.labelPoint(curve, circle, curve.contentViewportOrDefault()))
        // The drawn circle: blue on the curve, white at the centre.
        val bitmap = Bitmap.createBitmap(100, 50, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            MathWidgetRenderer(preparedFunctions = prepared, strictFunctions = true)
                .draw(Canvas(bitmap), curve.copy(gridVisible = false, axisVisible = false), RectF(0f, 0f, 100f, 50f), 1f, showWidgetChrome = false)
            val right = curve.contentToDocument(Offset(1f, 0f))
            assertTrue((-2..2).any { val p = bitmap.getPixel((right.x + it).toInt(), right.y.toInt()); Color.blue(p) > Color.red(p) + 60 })
            assertEquals(Color.WHITE, bitmap.getPixel(50, 25))
        } finally { bitmap.recycle() }
        // A changed range is another curve.
        assertNull(prepared.geometryFor(curve, circle.copy(parameterEnd = MathScalarInput("\\pi", PI))))
    }

    /**
     * A function or curve made while another widget was selected used to record that widget as its
     * source; editing the selected widget then rebuilt the function without the plugin's reading and
     * deleted it. Functions have no sources now, and ones saved that way are never rebuilt.
     */
    @Test fun editingTheSelectedWidgetKeepsFunctionsAndCurvesMadeAfterIt() {
        val widgets = mutableListOf<MathWidget>()
        fun add(raw: String, kind: MathCurveKind) {
            val request = defaultMathEditorRequest(MathEditorOperation.FUNCTION, Offset.Zero, widgets.indices.lastOrNull(), widgets)
                .copy(expression = raw, preparedCurve = PreparedCurveInput(raw, kind))
            widgets += buildMathWidgetsFromRequest(request, widgets, solver = PureGeometryOnly)
        }
        add("(2\\cos(t), 2\\sin(t))", MathCurveKind.PARAMETRIC)
        add("r=2\\cos(3\\theta)", MathCurveKind.POLAR)
        assertTrue(widgets.all { it.dependency!!.sourceWidgetIds.isEmpty() })
        // As saved by an older version: the graph lists the circle as its source.
        val graph = createMathFunctionWidget(input = "y=x", preparedInput = ParsedGraphInput("x", "x", GraphOrientation.Y_OF_X),
            dependency = widgets[1].dependency!!.copy(groupId = 99, sourceWidgetIds = listOf(widgets[0].id)))
        widgets += graph
        val ids = widgets.map { it.id }
        rebuildMathWorkspaceDependentWidgets(widgets, setOf(widgets[0].id), MathSolveCache())
        assertEquals(ids, widgets.map { it.id })
    }

    @Test fun aTapPicksTheNearestOverlappingCurveNotTheTopmost() = runBlocking<Unit> {
        // Circles of radius 1 (below) and 1.3 (on top); the touch radius covers both near (1.05, 0).
        val inner = widget(GeoObject.Curve("(\\cos(t), \\sin(t))", MathCurveKind.PARAMETRIC), id = 1)
        val outer = widget(GeoObject.Curve("(1.3\\cos(t), 1.3\\sin(t))", MathCurveKind.PARAMETRIC), id = 2)
        val prepared = MathFunctionPreparer(evaluateCurve = { q ->
            val r = if (q.input.startsWith("(1.3")) 1.3 else 1.0
            MathCurveResult(q, "fixture", MathFunctionStatus.READY, MathCurveKind.PARAMETRIC,
                (0..512).map { i -> val t = 2 * PI * i / 512; MathCurvePoint(r * cos(t), r * sin(t), i > 0) })
        }) { line(it) }.prepare(listOf(inner, outer))
        val widgets = listOf(inner, outer)
        val router = MathTouchRouter(widgetsProvider = { widgets }, updateWidget = { _, _ -> }, screenToDocument = { x, y -> Offset(x, y) },
            hitRadiusPx = 10f, functionGeometryProvider = { prepared })
        assertEquals(MathWidgetPickTarget.Widget(inner.id), router.pickTargetAt(inner.contentToDocument(Offset(1.05f, 0f))))
        assertEquals(MathWidgetPickTarget.Widget(outer.id), router.pickTargetAt(inner.contentToDocument(Offset(1.25f, 0f))))
    }

    @Test fun withoutCurvesInThePluginTheCurveKeepsItsTextAndOtherFunctionsStillDraw() = runBlocking<Unit> {
        val curve = widget()
        val function = widget(GeoObject.FunctionGraph("x", rawInput = "y=x"), id = 8)
        // The default reader is a plugin without math2/7.
        val prepared = MathFunctionPreparer { line(it) }.prepare(listOf(curve, function))
        assertEquals(1, prepared.functionCount)
        assertEquals(1, prepared.unsupportedCurveCount)
        assertTrue(prepared.curveUnsupported(curve, circle))
        assertNull(prepared.geometryFor(curve, circle))
        assertNotNull(prepared.geometryFor(function, function.geoObjects.single()))
        // Strict (export) drawing does not fail on it and draws no curve.
        val bitmap = Bitmap.createBitmap(100, 50, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            MathWidgetRenderer(preparedFunctions = prepared, strictFunctions = true)
                .draw(Canvas(bitmap), curve.copy(gridVisible = false, axisVisible = false), RectF(0f, 0f, 100f, 50f), 1f, showWidgetChrome = false)
            val right = curve.contentToDocument(Offset(1f, 0f))
            assertEquals(Color.WHITE, bitmap.getPixel(right.x.toInt(), right.y.toInt()))
        } finally { bitmap.recycle() }
        // Any other failure is an error, as for functions.
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                MathFunctionPreparer(evaluateCurve = { it -> MathCurveResult(it, "fixture", MathFunctionStatus.TIMEOUT, null, emptyList()) }) { line(it) }
                    .prepare(listOf(curve))
            }
        }
        // The plugin read another kind than the one saved.
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { MathFunctionPreparer(evaluateCurve = { curveResult(it, MathCurveKind.POLAR) }) { line(it) }.prepare(listOf(curve)) }
        }
    }

    @Test fun theFunctionFieldReadsFunctionsFirstThenCurves() = runBlocking<Unit> {
        val noFunction: suspend (MathGraphQuery) -> MathFunctionResult = { MathFunctionResult(it, "fixture", MathFunctionStatus.UNSUPPORTED, null, emptyList()) }
        var curveAsked = 0
        val read = readMathFunctionInput("y=x", "x", { line(it) }) { curveAsked++; curveResult(it) }
        assertNotNull(read.graphFor("y=x", "x")); assertNull(read.curve); assertEquals(0, curveAsked)
        val curve = readMathFunctionInput("x^2+y^2=4", "x", noFunction) { curveResult(it, MathCurveKind.IMPLICIT) }
        assertEquals(MathCurveKind.IMPLICIT, curve.curveFor("x^2+y^2=4")); assertNull(curve.curveFor("x^2+y^2=5"))
        val old = readMathFunctionInput("x^2+y^2=4", "x", noFunction) { throw MathCapabilityUnsupportedException() }
        assertEquals(MathFunctionStatus.UNSUPPORTED, old.status); assertTrue(old.curvesUnavailable)
        val neither = readMathFunctionInput("x+z=1", "x", noFunction) { MathCurveResult(it, "fixture", MathFunctionStatus.UNSUPPORTED, null, emptyList()) }
        assertEquals(MathFunctionStatus.UNSUPPORTED, neither.status); assertFalse(neither.curvesUnavailable); assertNull(neither.curve)
    }

    @Test fun theFunctionFieldCreatesACurveWithItsTypedRange() {
        val start = MathScalarInput("-\\pi", -PI); val end = MathScalarInput("\\pi", PI)
        val request = MathEditorRequest(MathEditorOperation.FUNCTION, MathPoint(0.0, 0.0), expression = "r=\\theta",
            preparedCurve = PreparedCurveInput("r=\\theta", MathCurveKind.POLAR), scalarInputs = mapOf(CURVE_START_FIELD to start, CURVE_END_FIELD to end),
            colorArgb = Color.RED)
        val solver = PureGeometryOnly
        val built = buildMathWidgetsFromRequest(request, emptyList(), solver = solver).single()
        val shape = built.geoObjects.single() as GeoObject.Curve
        assertEquals(MathCurveKind.POLAR, shape.kind); assertEquals(start to end, shape.parameterStart to shape.parameterEnd)
        assertEquals(MathEditorOperation.FUNCTION, built.dependency!!.operation)
        // A range out of order or a stale reading creates nothing.
        assertTrue(buildMathWidgetsFromRequest(request.copy(scalarInputs = mapOf(CURVE_START_FIELD to end, CURVE_END_FIELD to start)), emptyList(), solver = solver).isEmpty())
        assertTrue(buildMathWidgetsFromRequest(request.copy(expression = "r=2\\theta"), emptyList(), solver = solver).isEmpty())
    }

    @Test fun settingsChangeTheRangeOrTurnACurveIntoAFunctionAndBack() {
        val saved = widget()
        val draft = MathFunctionSettingsDraft.fromWidget(saved, circle)
        assertEquals(listOf(circle.rawInput, "0", "2\\pi"), listOf(draft.expressionText, draft.curveStart, draft.curveEnd))
        val half = MathScalarInput("\\pi", PI)
        val ranged = updateMathFunctionSettings(saved, draft.copy(curveEnd = "\\pi"), null, MathCurveKind.PARAMETRIC, circle.parameterStart to half)!!
        assertEquals(half, (ranged.geoObjects.single() as GeoObject.Curve).parameterEnd)
        assertNull(updateMathFunctionSettings(saved, draft.copy(curveEnd = "-1"), null, MathCurveKind.PARAMETRIC, null))
        // Unchanged settings are the same widget (nothing to confirm).
        assertEquals(saved, updateMathFunctionSettings(saved, draft, null, MathCurveKind.PARAMETRIC, circle.parameterStart to circle.parameterEnd))
        val function = updateMathFunctionSettings(saved, draft.copy(expressionText = "y=x"), ParsedGraphInput("x", "x", GraphOrientation.Y_OF_X))!!
        val graph = function.geoObjects.single() as GeoObject.FunctionGraph
        assertEquals("y=x", graph.rawInput); assertEquals(Color.BLUE, graph.color)
        val back = updateMathFunctionSettings(function, MathFunctionSettingsDraft.fromWidget(function, graph).copy(expressionText = "xy=1"), null, MathCurveKind.IMPLICIT)!!
        assertEquals(GeoObject.Curve("xy=1", MathCurveKind.IMPLICIT, color = Color.BLUE), (back.geoObjects.single() as GeoObject.Curve).copy(metadata = null))
    }
}
