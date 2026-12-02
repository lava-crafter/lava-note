// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import com.lavacrafter.notes.data.math.MathOperator
import com.lavacrafter.notes.data.math.MathValueKind
import com.lavacrafter.notes.data.math.MathValueNode
import com.lavacrafter.notes.math.compute.*
import com.lavacrafter.plugin.math.GraphAnalysis
import com.lavacrafter.plugin.math.GraphResult
import com.lavacrafter.plugin.math.MathValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** P6-3: function conditions and removable holes from the plugin, as the host keeps and draws them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MathFunctionAnalysisTest {
    private fun int(n: Int) = MathValueNode(MathValueKind.INTEGER, n.toString())
    private val sqrt2 = MathValueNode(MathValueKind.APPLY, operator = MathOperator.SQRT, arguments = listOf(int(2)))
    private val holeAt01 = MathFunctionAnalysis("x", true, listOf(MathFunctionCondition(MathConditionRelation.NOT_EQUAL, int(0), 0.0)),
        listOf(MathFunctionHole(int(0), int(1), 0.0, 1.0)))
    private fun graph(raw: String = "y=x+1") = GeoObject.FunctionGraph("x+1", rawInput = raw, metadata = MathObjectMetadata("object", sourceId = "source"))
    private fun widget(graph: GeoObject.FunctionGraph = graph(), id: Long = 21) = MathWidget(id = id, bounds = RectF(0f, 0f, 200f, 200f),
        contentViewport = RectF(-2f, -2f, 2f, 2f), gridVisible = false, axisVisible = false, showMeasurements = false, geoObjects = listOf(graph))
    private fun line(q: MathGraphQuery) = MathFunctionResult(q, "fixture", MathFunctionStatus.READY,
        ParsedGraphInput("x+1", "x", GraphOrientation.Y_OF_X), List(q.sampleCount) { i ->
            val axis = q.minAxis + (q.maxAxis - q.minAxis) * i / (q.sampleCount - 1)
            MathFunctionSample(axis, axis + 1, i > 0)
        })

    @Test fun analysesAreAskedOncePerInputAndAttachedToEachFunction() = runBlocking {
        val asked = mutableListOf<Pair<String, String>>()
        val preparer = MathFunctionPreparer(analyze = { input, variable -> asked += input to variable; holeAt01 }) { line(it) }
        val first = widget(); val copy = widget(id = 22)
        val prepared = preparer.prepare(listOf(first, copy))
        assertEquals(listOf("y=x+1" to "x"), asked)
        assertEquals(holeAt01, prepared.analysisFor(first, first.geoObjects.single() as GeoObject.FunctionGraph))
        assertEquals(holeAt01, prepared.analysisFor(copy, copy.geoObjects.single() as GeoObject.FunctionGraph))
        // Without math2/6 there is simply no analysis; geometry is unaffected.
        val without = MathFunctionPreparer(analyze = { _, _ -> null }) { line(it) }.prepare(listOf(first))
        assertNull(without.analysisFor(first, first.geoObjects.single() as GeoObject.FunctionGraph))
        assertNotNull(without.geometryFor(first, first.geoObjects.single() as GeoObject.FunctionGraph))
    }

    /** P6-4: analyses (exact lane) run beside the sampling (graph lane), so a cold page does not wait for them in turn. */
    @Test fun analysesDoNotHoldBackTheNextFunctionsGeometry() = runBlocking {
        val evaluated = mutableListOf<String>()
        val allSampled = kotlinx.coroutines.CompletableDeferred<Unit>()
        val widgets = listOf(widget(graph(raw = "y=x+1")), widget(graph(raw = "y=x+2"), id = 22))
        val preparer = MathFunctionPreparer(analyze = { _, _ -> allSampled.await(); holeAt01 }) { query ->
            synchronized(evaluated) { evaluated += query.input; if (evaluated.size == widgets.size) allSampled.complete(Unit) }
            line(query)
        }
        val prepared = kotlinx.coroutines.withTimeout(5_000) { preparer.prepare(widgets) }
        assertEquals(listOf("y=x+1", "y=x+2"), evaluated)
        widgets.forEach { assertEquals(holeAt01, prepared.analysisFor(it, it.geoObjects.single() as GeoObject.FunctionGraph)) }
    }

    @Test fun conditionsAndHoleCoordinatesReadAsWritten() {
        val analysis = MathFunctionAnalysis("x", false, listOf(
            MathFunctionCondition(MathConditionRelation.GREATER_EQUAL, int(-2), -2.0),
            MathFunctionCondition(MathConditionRelation.NOT_EQUAL, sqrt2, 1.41)), listOf(MathFunctionHole(sqrt2, int(3), 1.41, 3.0)))
        assertEquals("x ≥ -2, x ≠ √2", analysis.conditionsText())
        assertEquals("(√2, 3)", analysis.holes.single().coordinateText(xOfY = false))
        assertEquals("(3, √2)", analysis.holes.single().coordinateText(xOfY = true))
    }

    @Test fun wireAnalysesConvertAndOnlyReadyOnesAreKept() {
        val hash = GraphResult.hashInput("y=(x^2-1)/(x-1)", "x")
        val ready = GraphAnalysis(1, hash, "engine", GraphAnalysis.READY, "x", GraphResult.Y_OF_X, true, 0,
            listOf(GraphAnalysis.Condition(GraphAnalysis.NOT_EQUAL, MathValue.integer("1"), 1.0)),
            listOf(GraphAnalysis.Hole(MathValue.integer("1"), MathValue.integer("2"), 1.0, 2.0))).toHostAnalysis()!!
        assertEquals("x ≠ 1", ready.conditionsText())
        assertEquals("(1, 2)", ready.holes.single().coordinateText(false))
        assertNull(GraphAnalysis(1, hash, "engine", GraphAnalysis.TIMEOUT, "x", GraphResult.Y_OF_X, false, 0, emptyList(), emptyList()).toHostAnalysis())
    }

    @Test fun failuresAreRememberedButCancellationIsNot() = runBlocking {
        var calls = 0
        val failing = MathFunctionAnalysisCache { _, _ -> calls++; error("plugin older than math2/6") }
        assertNull(failing.get("y=x", "x")); assertNull(failing.get("y=x", "x"))
        assertEquals(1, calls)
        var cancel = true
        val canceling = MathFunctionAnalysisCache { _, _ -> if (cancel) throw CancellationException("left the screen") else holeAt01 }
        try { canceling.get("y=x", "x"); fail("cancellation must propagate") } catch (_: CancellationException) { }
        cancel = false
        assertEquals(holeAt01, canceling.get("y=x", "x"))
    }

    @Test fun aHoleIsDrawnAsAnOpenCircleOnTheCurve() = runBlocking {
        val widget = widget()
        val graph = widget.geoObjects.single() as GeoObject.FunctionGraph
        fun draw(analysis: MathFunctionAnalysis?): Int {
            val prepared = runBlocking { MathFunctionPreparer(analyze = { _, _ -> analysis }) { line(it) }.prepare(listOf(widget)) }
            val bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
            try {
                MathWidgetRenderer(preparedFunctions = prepared).drawBody(Canvas(bitmap), widget, 1f)
                val at = widget.contentToDocument(androidx.compose.ui.geometry.Offset(0f, 1f))
                return bitmap.getPixel(at.x.toInt(), at.y.toInt())
            } finally { bitmap.recycle() }
        }
        assertTrue("the curve passes through the hole", Color.red(draw(null)) < 128)
        assertEquals("the hole is open", Color.WHITE, draw(holeAt01))
        assertNotNull(graph)
    }
}
