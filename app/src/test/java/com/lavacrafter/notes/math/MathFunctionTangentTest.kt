// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import com.lavacrafter.notes.data.MathSnapshot
import com.lavacrafter.notes.data.MathSourceSnapshotStore
import com.lavacrafter.notes.data.math.MathCalculation
import com.lavacrafter.notes.data.math.MathCalculationStatus
import com.lavacrafter.notes.data.math.MathValueKind
import com.lavacrafter.notes.data.math.MathValueNode
import com.lavacrafter.notes.data.toMathWidget
import com.lavacrafter.notes.data.toSnapshot
import com.lavacrafter.notes.math.compute.MathCapabilityUnsupportedException
import com.lavacrafter.notes.math.compute.MathConstructionSolver
import com.lavacrafter.notes.math.compute.toDerivativeRequestOrNull
import com.lavacrafter.notes.math.compute.toHostOutcome
import com.lavacrafter.plugin.math.DerivativeEval
import com.lavacrafter.plugin.math.GeometryEval
import com.lavacrafter.plugin.math.GraphResult
import com.lavacrafter.plugin.math.MathResult
import com.lavacrafter.plugin.math.MathValue
import java.nio.file.Files
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * P7-C2: tangents to functions at a typed position (exact slope from the plugin, else a checked
 * numeric slope) and derivative functions that follow their source.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class MathFunctionTangentTest {
    private val hash = "a".repeat(64)
    private fun calc(status: MathCalculationStatus, node: MathValueNode? = null, approximation: String? = null) =
        MathCalculation(1, hash, "test", status, node, approximation, if (approximation == null) 0 else 53)
    private fun rational(p: String, q: String) = calc(MathCalculationStatus.EXACT, MathValueNode(MathValueKind.RATIONAL, p, q),
        (p.toDouble() / q.toDouble()).toString())
    private fun integer(n: Int) = calc(MathCalculationStatus.EXACT, MathValueNode(MathValueKind.INTEGER, n.toString()), n.toDouble().toString())
    private val undefined = calc(MathCalculationStatus.UNDEFINED)

    private fun function(id: Long, input: String, body: String, label: String? = "f", orientation: GraphOrientation = GraphOrientation.Y_OF_X,
        variable: String = if (orientation == GraphOrientation.Y_OF_X) "x" else "y") =
        createMathFunctionWidget(input = input, label = label, preparedInput = ParsedGraphInput(body, variable, orientation)).copy(id = id)

    private fun tangentRequest(sourceId: Long, raw: String, at: Double, sideways: Boolean = false) = MathEditorRequest(
        MathEditorOperation.TANGENT, MathPoint(0.0, 0.0), selectedWidgetIds = listOf(sourceId),
        guess = if (sideways) MathPoint(0.0, at) else MathPoint(at, 0.0),
        scalarInputs = mapOf((if (sideways) "guessY" else "guessX") to MathScalarInput(raw, at)),
        measurementDisplayMode = MathMeasurementDisplayMode.ALWAYS_ON)

    private fun MathWidget.line() = geoObjects.single() as GeoObject.LineSegment
    private fun GeoObject.exactText(key: String) = exactValue(key)?.takeIf { it.status == MathCalculationStatus.EXACT }?.value?.displayText()

    @Test fun aTangentAtATypedPositionUsesTheExactSlope() {
        val f = function(1, "y=x^2", "x^2")
        val asked = mutableListOf<MathSolveProblem>()
        val solver = MathGraphSolver { problem ->
            asked += problem
            MathSolveOutcome(MathSolveStatus.READY, GraphOrientation.Y_OF_X, listOf(MathPoint(1.0 / 9, 2.0 / 3)),
                values = listOf(MathDerivativeValues(rational("1", "3"), rational("1", "9"), rational("2", "3"))))
        }
        val tangent = buildMathWidgetsFromRequest(tangentRequest(1, "1/3", 1.0 / 3), listOf(f), solver = solver).single()
        assertEquals(listOf("1/3"), asked.single().positionInputs)
        assertEquals(MathSolveKind.DERIVATIVE, asked.single().kind)
        val line = tangent.line()
        assertEquals(LineRepresentation.LINE, line.representation)
        assertEquals(1.0 / 3, line.startX, 0.0)
        assertEquals(1.0 / 9, line.startY, 0.0)
        assertEquals(2.0 / 3, line.functionTangentSlope()!!, 1e-15)
        // The point of tangency and the slope are exact; the label shows the slope.
        assertEquals("1/3", line.exactText("startX"))
        assertEquals("1/9", line.exactText("startY"))
        assertEquals("2/3", line.exactText(FUNCTION_TANGENT_SLOPE_KEY))
        assertEquals("k=2/3", line.lineLabelValue(4))
        assertTrue(tangent.measurements().any { it.label.endsWith(".slope") && it.exactText == "2/3" })
        assertEquals(MathEditorOperation.TANGENT, tangent.dependency!!.operation)
        assertEquals(listOf(1L), tangent.dependency!!.sourceWidgetIds)
        // A plain line keeps showing its length.
        assertFalse(GeoObject.LineSegment(0.0, 0.0, 3.0, 4.0).lineLabelValue(2).startsWith("k="))
    }

    @Test fun withoutTheDerivativeTheSlopeIsNumericAndCornersHaveNone() {
        fun numeric(f: (Double) -> Double) = MathGraphSolver { problem ->
            when (problem.kind) {
                MathSolveKind.DERIVATIVE -> MathSolveOutcome(MathSolveStatus.UNSUPPORTED)
                MathSolveKind.VALUES -> MathSolveOutcome(MathSolveStatus.READY, GraphOrientation.Y_OF_X, problem.params.map { MathPoint(it, f(it)) })
                else -> error("unexpected $problem")
            }
        }
        val square = function(1, "y=\\max(x^2, 0)", "max(x^2,0)")
        val line = buildMathWidgetsFromRequest(tangentRequest(1, "1/3", 1.0 / 3), listOf(square), solver = numeric { it * it }).single().line()
        assertEquals(2.0 / 3, line.functionTangentSlope()!!, 1e-8)
        assertTrue(line.isFunctionTangent)
        assertNull("numeric slopes are not exact", line.exactValue(FUNCTION_TANGENT_SLOPE_KEY))
        assertTrue(line.lineLabelValue(4).startsWith("k=≈"))
        // |x| at 0: the one-sided slopes are −1 and 1, so there is no tangent.
        val corner = function(2, "y=\\max(x, -x)", "max(x,-x)")
        assertTrue(buildMathWidgetsFromRequest(tangentRequest(2, "0", 0.0), listOf(corner), solver = numeric { abs(it) }).isEmpty())
    }

    @Test fun anUndefinedSlopeLeavesTheTangentUndefinedUntilTheFunctionAllowsIt() {
        val cache = MathSolveCache()
        val square = function(1, "y=x^2", "x^2")
        val root = function(1, "y=\\sqrt{x}", "\\sqrt{x}")
        val at = MathSolveProblem(MathSolveKind.DERIVATIVE, "y=x^2", "x", Double.NaN, Double.NaN, listOf(0.0), positionInputs = listOf("0"))
        cache.put(at, MathSolveOutcome(MathSolveStatus.READY, GraphOrientation.Y_OF_X, listOf(MathPoint(0.0, 0.0)),
            values = listOf(MathDerivativeValues(integer(0), integer(0), integer(0)))))
        // √x at 0: a value but a vertical tangent.
        cache.put(at.copy(input = "y=\\sqrt{x}"), MathSolveOutcome(MathSolveStatus.READY, GraphOrientation.Y_OF_X, listOf(MathPoint(0.0, Double.NaN)),
            values = listOf(MathDerivativeValues(integer(0), integer(0), undefined))))
        val built = buildMathWidgetsFromRequest(tangentRequest(1, "0", 0.0), listOf(square), solver = cache.recorder()).single()
        // Named in the app's language; a rebuild must not bring back the builder's fallback name.
        val tangent = built.copy(id = 2, label = "切线", geoObjects = listOf(built.line().copy(label = "切线")))
        val widgets = mutableListOf(square, tangent)
        widgets[0] = root
        rebuildMathWorkspaceDependentWidgets(widgets, setOf(1L), cache)
        assertEquals(MathUndefinedReason.NO_RESULT, widgets[1].undefinedReason)
        widgets[0] = square
        rebuildMathWorkspaceDependentWidgets(widgets, setOf(1L), cache)
        assertTrue(widgets[1].isDefined)
        assertEquals(2L, widgets[1].id)
        assertEquals(0.0, widgets[1].line().functionTangentSlope()!!, 0.0)
        assertEquals("切线", widgets[1].label)
        assertEquals("切线", widgets[1].line().label)
    }

    @Test fun aSidewaysTangentHasTheReciprocalSlope() {
        val parabola = function(1, "x=y^2", "y^2", orientation = GraphOrientation.X_OF_Y)
        val solver = MathGraphSolver { MathSolveOutcome(MathSolveStatus.READY, GraphOrientation.X_OF_Y, listOf(MathPoint(9.0, 6.0)),
            values = listOf(MathDerivativeValues(integer(3), integer(9), integer(6)))) }
        val line = buildMathWidgetsFromRequest(tangentRequest(1, "3", 3.0, sideways = true), listOf(parabola), solver = solver).single().line()
        assertEquals(9.0, line.startX, 0.0)
        assertEquals(3.0, line.startY, 0.0)
        assertEquals("9", line.exactText("startX"))
        assertEquals("3", line.exactText("startY"))
        assertEquals("1/6", line.exactText(FUNCTION_TANGENT_SLOPE_KEY))
    }

    @Test fun theDerivativeIsAFunctionThatFollowsItsSource() {
        val cache = MathSolveCache()
        fun text(input: String, derivative: String) = cache.put(MathSolveProblem(MathSolveKind.DERIVATIVE, input, "x", Double.NaN, Double.NaN),
            MathSolveOutcome(MathSolveStatus.READY, GraphOrientation.Y_OF_X, derivative = derivative))
        text("y=x^2", "2x")
        text("y=x^3", "3x^{2}")
        cache.put(MathSolveProblem(MathSolveKind.DERIVATIVE, "y=\\max(x,0)", "x", Double.NaN, Double.NaN), MathSolveOutcome(MathSolveStatus.UNSUPPORTED))
        val f = function(1, "y=x^2", "x^2").let { w -> w.copy(geoObjects = w.geoObjects.map { (it as GeoObject.FunctionGraph).copy(domainStart = -2.0, domainEnd = 2.0) }) }
        val derivative = buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.DERIVATIVE, MathPoint(0.0, 0.0), selectedWidgetIds = listOf(1L)),
            listOf(f), solver = cache.recorder()).single().copy(id = 2)
        val graph = derivative.geoObjects.single() as GeoObject.FunctionGraph
        assertEquals("y=2x", graph.rawInput)
        assertEquals("2x", graph.expression)
        assertEquals("f'", graph.label)
        assertEquals(-2.0, graph.domainStart!!, 0.0)
        assertEquals(MathEditorOperation.DERIVATIVE, derivative.dependency!!.operation)
        assertEquals(listOf(1L), derivative.dependency!!.sourceWidgetIds)
        assertEquals("f''", derivativeLabel("f'"))

        // f changes: the same derivative widget follows; one Core cannot write is undefined, not deleted.
        val widgets = mutableListOf(f, derivative)
        widgets[0] = function(1, "y=x^3", "x^3")
        rebuildMathWorkspaceDependentWidgets(widgets, setOf(1L), cache)
        assertEquals(2L, widgets[1].id)
        assertEquals("y=3x^{2}", (widgets[1].geoObjects.single() as GeoObject.FunctionGraph).rawInput)
        widgets[0] = function(1, "y=\\max(x,0)", "max(x,0)")
        rebuildMathWorkspaceDependentWidgets(widgets, setOf(1L), cache)
        assertEquals(MathUndefinedReason.NO_RESULT, widgets[1].undefinedReason)
    }

    @Test fun derivativesAndFunctionTangentsAreSavedAsVersion11() {
        val cache = MathSolveCache()
        cache.put(MathSolveProblem(MathSolveKind.DERIVATIVE, "y=x^2", "x", Double.NaN, Double.NaN),
            MathSolveOutcome(MathSolveStatus.READY, GraphOrientation.Y_OF_X, derivative = "2x"))
        cache.put(MathSolveProblem(MathSolveKind.DERIVATIVE, "y=x^2", "x", Double.NaN, Double.NaN, listOf(1.0 / 3), positionInputs = listOf("1/3")),
            MathSolveOutcome(MathSolveStatus.READY, GraphOrientation.Y_OF_X, listOf(MathPoint(1.0 / 9, 2.0 / 3)),
                values = listOf(MathDerivativeValues(rational("1", "3"), rational("1", "9"), rational("2", "3")))))
        val f = function(1, "y=x^2", "x^2")
        val derivative = buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.DERIVATIVE, MathPoint(0.0, 0.0), selectedWidgetIds = listOf(1L)),
            listOf(f), solver = cache.recorder()).single().copy(id = 2)
        val tangent = buildMathWidgetsFromRequest(tangentRequest(1, "1/3", 1.0 / 3), listOf(f), solver = cache.recorder()).single().copy(id = 3)
        val root = Files.createTempDirectory("math-derivative-").toFile()
        try {
            val store = MathSourceSnapshotStore(ProtoBuf)
            fun roundTrip(widgets: List<MathWidget>): Pair<Int, List<MathWidget>> {
                val file = java.io.File(root, "math_snapshot.bin")
                store.write(file, MathSnapshot(widgets = widgets.map {
                    it.copy(storageRole = MathWidgetStorageRole.WORKSPACE, workspaceId = 1, workspacePageId = 1).toSnapshot() }))
                return store.read(file)!!.let { it.version to it.widgets.map { w -> w.toMathWidget() } }
            }
            assertEquals(9, roundTrip(listOf(f)).first)
            val (version, read) = roundTrip(listOf(f, derivative, tangent))
            assertEquals(11, version)
            assertEquals(MathEditorOperation.DERIVATIVE, read[1].dependency!!.operation)
            assertEquals("2/3", read[2].line().exactText(FUNCTION_TANGENT_SLOPE_KEY))
            assertEquals(11, roundTrip(listOf(f, tangent)).first)
        } finally { root.deleteRecursively() }
    }

    @Test fun derivativeProblemsTravelAloneAndAnOldPluginMeansUnsupported() = runBlocking<Unit> {
        val values = MathSolveProblem(MathSolveKind.VALUES, "y=x", "x", Double.NaN, Double.NaN, listOf(1.0))
        val zeros = MathSolveProblem(MathSolveKind.ZEROS, "y=x", "x", -1.0, 1.0)
        val derivative = MathSolveProblem(MathSolveKind.DERIVATIVE, "y=x^2", "x", Double.NaN, Double.NaN, listOf(1.0), positionInputs = listOf("1"))
        val batches = mutableListOf<List<MathSolveKind>>()
        val solver = MathConstructionSolver { problems -> batches += problems.map { it.kind }; problems.map { MathSolveOutcome(MathSolveStatus.READY) } }
        solver.resolve(listOf(values, derivative, zeros))
        assertTrue(batches.contains(listOf(MathSolveKind.DERIVATIVE)))
        assertTrue(batches.none { MathSolveKind.DERIVATIVE in it && it.size > 1 })
        assertFalse(solver.derivativesUnavailable)

        val old = MathConstructionSolver { throw MathCapabilityUnsupportedException() }
        assertTrue(old.resolve(listOf(derivative)).isEmpty())
        assertEquals(MathSolveStatus.UNSUPPORTED, old.cache.get(derivative)!!.status)
        assertTrue(old.derivativesUnavailable)
    }

    /** Review H3: after the plugin is bound again (e.g. updated), what an older one lacked is asked again. */
    @Test fun anUpdatedPluginIsAskedAgainForWhatTheOldOneLacked() = runBlocking<Unit> {
        val derivative = MathSolveProblem(MathSolveKind.DERIVATIVE, "y=x^2", "x", Double.NaN, Double.NaN, listOf(1.0), positionInputs = listOf("1"))
        var epoch = 1L
        var updated = false
        var calls = 0
        val solver = MathConstructionSolver({ epoch }) { problems ->
            calls++
            if (!updated) throw MathCapabilityUnsupportedException()
            problems.map { MathSolveOutcome(MathSolveStatus.READY) }
        }
        solver.resolve(listOf(derivative))
        assertTrue(solver.derivativesUnavailable)
        // The same binding: the cached answer stands and the plugin is not asked again.
        solver.resolve(listOf(derivative))
        assertEquals(1, calls)
        updated = true
        epoch = 2L
        solver.resolve(listOf(derivative))
        assertEquals(2, calls)
        assertFalse(solver.derivativesUnavailable)
        assertEquals(MathSolveStatus.READY, solver.cache.get(derivative)!!.status)
    }

    @Test fun requestsCarryTypedPositionsAndOutcomesKeepExactValues() {
        val problem = MathSolveProblem(MathSolveKind.DERIVATIVE, "y=x^2", "x", Double.NaN, Double.NaN, listOf(1.0 / 3, .5), positionInputs = listOf("1/3", ""))
        val request = problem.toDerivativeRequestOrNull()!!
        assertEquals(listOf(GeometryEval.Operand.raw("1/3"), GeometryEval.Operand.approximate(.5)), request.positions)
        val h = request.hash()
        fun exact(value: MathValue, approximation: String) = MathResult(7, h, "engine", MathResult.Status.EXACT, value, approximation, 53, "real", emptyList(), "")
        val none = MathResult(7, h, "engine", MathResult.Status.UNDEFINED, null, null, 0, "real", emptyList(), "")
        val result = DerivativeEval(7, h, "engine", DerivativeEval.READY, "x", GraphResult.Y_OF_X, "2x", 1, listOf(
            DerivativeEval.Point(exact(MathValue.rational("1", "3"), "0.3333333333333333"), exact(MathValue.rational("1", "9"), "0.1111111111111111"),
                exact(MathValue.rational("2", "3"), "0.6666666666666666")),
            DerivativeEval.Point(exact(MathValue.rational("1", "2"), "0.5"), none, none)))
        val outcome = result.toHostOutcome(request, 7, "engine")
        assertEquals("2x", outcome.derivative)
        assertEquals(2.0 / 3, outcome.points[0].y, 1e-15)
        assertTrue(outcome.points[1].x.isNaN() && outcome.points[1].y.isNaN())
        assertEquals("2/3", outcome.values[0].slope.value!!.displayText())
        assertThrows(IllegalArgumentException::class.java) { result.toHostOutcome(request, 8, "engine") }
        assertThrows(IllegalArgumentException::class.java) { result.toHostOutcome(request, 7, "other") }
        // Positions the plugin cannot take are unsupported before anything is sent.
        assertNull(problem.copy(params = List(DerivativeEval.MAX_POSITIONS + 1) { it.toDouble() }).toDerivativeRequestOrNull())
    }
}
