// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import com.lavacrafter.notes.data.MathSnapshot
import com.lavacrafter.notes.data.MathSourceSnapshotStore
import com.lavacrafter.notes.data.math.MathCalculation
import com.lavacrafter.notes.data.math.MathCalculationStatus
import com.lavacrafter.notes.data.math.MathOperator
import com.lavacrafter.notes.data.math.MathValueKind
import com.lavacrafter.notes.data.math.MathValueNode
import com.lavacrafter.notes.data.toMathWidget
import com.lavacrafter.notes.data.toSnapshot
import com.lavacrafter.notes.math.compute.MathCapabilityUnsupportedException
import com.lavacrafter.notes.math.compute.MathConstructionSolver
import com.lavacrafter.notes.math.compute.toHostOutcome
import com.lavacrafter.notes.math.compute.toSolveRequestOrNull
import com.lavacrafter.plugin.math.GeometryEval
import com.lavacrafter.plugin.math.GraphResult
import com.lavacrafter.plugin.math.GraphSolve
import com.lavacrafter.plugin.math.MathResult
import com.lavacrafter.plugin.math.MathValue
import com.lavacrafter.plugin.math.SolveEval
import java.nio.file.Files
import kotlin.math.sqrt
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * P7-C3: zeros, extrema and crossings of functions take the exact solution of their construction
 * (math2/9) when the plugin can reduce the equation; otherwise they stay numerical candidates, marked.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class MathExactSolutionTest {
    private val hash = "a".repeat(64)
    private fun calc(status: MathCalculationStatus, node: MathValueNode?, approximation: String) =
        MathCalculation(1, hash, "test", status, node, approximation, 53)
    private fun integer(n: Int) = calc(MathCalculationStatus.EXACT, MathValueNode(MathValueKind.INTEGER, n.toString()), n.toDouble().toString())
    private fun root2(sign: Int) = calc(MathCalculationStatus.EXACT, MathValueNode(MathValueKind.APPLY, operator = MathOperator.TIMES,
        arguments = listOf(MathValueNode(MathValueKind.INTEGER, sign.toString()), MathValueNode(MathValueKind.APPLY, operator = MathOperator.SQRT,
            arguments = listOf(MathValueNode(MathValueKind.INTEGER, "2"))))), (sign * sqrt(2.0)).toString())
    private fun approximate(value: Double) = calc(MathCalculationStatus.APPROXIMATE, MathValueNode(MathValueKind.DECIMAL, value.toString()), value.toString())

    private fun function(id: Long, input: String, body: String) =
        createMathFunctionWidget(input = input, label = "f", preparedInput = ParsedGraphInput(body, "x", GraphOrientation.Y_OF_X)).copy(id = id)

    private fun numeric(vararg points: MathPoint) = MathSolveOutcome(MathSolveStatus.READY, GraphOrientation.Y_OF_X, points.toList())
    private fun exact(complete: Boolean, vararg solutions: MathExactSolution, excluded: List<MathCalculation> = emptyList()) =
        MathSolveOutcome(MathSolveStatus.READY, GraphOrientation.Y_OF_X, solutions.mapNotNull { it.point },
            solutionSet = MathSolutionSet(complete, solutions.toList(), excluded))

    private fun MathWidget.point() = geoObjects.single() as GeoObject.Point
    private fun GeoObject.exactText(key: String) = exactValue(key)?.takeIf { it.status == MathCalculationStatus.EXACT }?.value?.displayText()

    private val zeroRequest = MathEditorRequest(MathEditorOperation.ZERO, MathPoint(0.0, 0.0), guess = MathPoint(1.3, 0.0), selectedWidgetIds = listOf(1L))

    @Test fun aZeroIsTheExactSolutionOfItsEquationAndKnowsItsSet() = runBlocking {
        val f = function(1, "y=x^2-2", "x^2-2")
        val sent = mutableListOf<List<MathSolveProblem>>()
        val solver = MathConstructionSolver { problems ->
            sent += problems
            problems.map { if (it.exact) exact(true, MathExactSolution(root2(-1), integer(0), 0.0), MathExactSolution(root2(1), integer(0), 4e-16))
                else numeric(MathPoint(1.4142136, 0.0)) }
        }
        val zero = solver.build { s -> buildMathWidgetsFromRequest(zeroRequest, listOf(f), solver = s) }.single()
        // The exact solution's own machine value, its exact form and the set it belongs to.
        assertEquals(sqrt(2.0), zero.point().x, 0.0)
        assertEquals("√2", zero.point().exactText("x"))
        assertEquals("0", zero.point().exactText("y"))
        val info = zero.point().solutionInfo()!!
        assertEquals(MathSolutionStatus.COMPLETE, info.status)
        assertEquals(2, info.count)
        assertEquals(4e-16, info.residual!!, 0.0)
        // The exact problem is the numerical one on the same range, sent on its own.
        val exactProblem = sent.flatten().single { it.exact }
        assertEquals(MathSolveKind.ZEROS, exactProblem.kind)
        assertTrue(sent.single { batch -> batch.any { it.exact } }.size == 1)
        val numericProblem = sent.flatten().single { !it.exact && it.kind == MathSolveKind.ZEROS }
        assertEquals(numericProblem.minAxis, exactProblem.minAxis, 0.0)
        assertEquals(numericProblem.maxAxis, exactProblem.maxAxis, 0.0)

        // Saved as source v12 with its set; older versions are refused rather than misread.
        val root = Files.createTempDirectory("math-solution-").toFile()
        try {
            val store = MathSourceSnapshotStore(ProtoBuf)
            val file = java.io.File(root, "math_snapshot.bin")
            store.write(file, MathSnapshot(widgets = listOf(f, zero.copy(id = 2)).map {
                it.copy(storageRole = MathWidgetStorageRole.WORKSPACE, workspaceId = 1, workspacePageId = 1).toSnapshot() }))
            val read = store.read(file)!!
            assertEquals(12, read.version)
            val reopened = read.widgets[1].toMathWidget().point()
            assertEquals(MathSolutionStatus.COMPLETE, reopened.solutionInfo()!!.status)
            assertEquals("√2", reopened.exactText("x"))
        } finally { root.deleteRecursively() }
    }

    @Test fun withoutAnExactSetThePointIsAMarkedNumericalCandidate() = runBlocking {
        val f = function(1, "y=\\sin(x)", "\\sin(x)")
        val request = zeroRequest.copy(guess = MathPoint(3.0, 0.0))
        // A transcendental function: the plugin cannot reduce it.
        val unsupported = MathConstructionSolver { problems -> problems.map { if (it.exact) MathSolveOutcome(MathSolveStatus.UNSUPPORTED) else numeric(MathPoint(Math.PI, 0.0)) } }
        val zero = unsupported.build { s -> buildMathWidgetsFromRequest(request, listOf(f), solver = s) }.single()
        assertEquals(Math.PI, zero.point().x, 0.0)
        assertEquals(MathSolutionStatus.NUMERIC, zero.point().solutionInfo()!!.status)
        assertNull(zero.point().exactText("x"))
        assertFalse(unsupported.exactSolvingUnavailable)
        // A plugin from before math2/9: the same, and remembered.
        val old = MathConstructionSolver { problems -> if (problems.any { it.exact }) throw MathCapabilityUnsupportedException() else problems.map { numeric(MathPoint(Math.PI, 0.0)) } }
        val again = old.build { s -> buildMathWidgetsFromRequest(request, listOf(f), solver = s) }.single()
        assertEquals(MathSolutionStatus.NUMERIC, again.point().solutionInfo()!!.status)
        assertTrue(old.exactSolvingUnavailable)
        // An exact set that does not contain the numerical candidate (it would be another point) is not used.
        val elsewhere = MathConstructionSolver { problems -> problems.map { if (it.exact) exact(true, MathExactSolution(integer(5), integer(0), 0.0)) else numeric(MathPoint(Math.PI, 0.0)) } }
        val kept = elsewhere.build { s -> buildMathWidgetsFromRequest(request, listOf(f), solver = s) }.single()
        assertEquals(Math.PI, kept.point().x, 0.0)
        assertEquals(MathSolutionStatus.NUMERIC, kept.point().solutionInfo()!!.status)
    }

    @Test fun extremaMatchTheirExactCriticalPointAndApproximateRootsStayApproximate() = runBlocking {
        val f = function(1, "y=x^3-3x", "x^3-3x")
        val request = MathEditorRequest(MathEditorOperation.EXTREMUM_MIN, MathPoint(0.0, 0.0), guess = MathPoint(1.2, -1.5), selectedWidgetIds = listOf(1L))
        // The numerical minimum is refined on a grid: a little off the exact critical point (1, −2).
        val solver = MathConstructionSolver { problems -> problems.map { if (it.exact) exact(true, MathExactSolution(integer(1), integer(-2), 0.0))
            else numeric(MathPoint(1.004, -1.99995)) } }
        val minimum = solver.build { s -> buildMathWidgetsFromRequest(request, listOf(f), solver = s) }.single()
        assertEquals(MathPoint(1.0, -2.0), MathPoint(minimum.point().x, minimum.point().y))
        assertEquals("1", minimum.point().exactText("x"))
        // A cubic's root without a real closed form: in a complete set, but approximate.
        val cubic = function(1, "y=x^3-3x+1", "x^3-3x+1")
        val r = 0.34729635533386066
        val approximateSolver = MathConstructionSolver { problems -> problems.map { if (it.exact) exact(true, MathExactSolution(approximate(r), integer(0), 0.0))
            else numeric(MathPoint(0.3472963, 0.0)) } }
        val zero = approximateSolver.build { s -> buildMathWidgetsFromRequest(zeroRequest.copy(guess = MathPoint(0.3, 0.0)), listOf(cubic), solver = s) }.single()
        assertEquals(r, zero.point().x, 0.0)
        assertEquals(MathCalculationStatus.APPROXIMATE, zero.point().exactValue("x")!!.status)
        assertEquals(MathSolutionStatus.COMPLETE, zero.point().solutionInfo()!!.status)
    }

    @Test fun crossingsCarryTheLineOrCircleExactlyAndListExclusions() = runBlocking {
        val f = function(1, "y=\\frac{x^2-1}{x-1}", "\\frac{x^2-1}{x-1}")
        // The segment of y = 2x + 1 between typed points (−1/2, 0) and (1, 3): it crosses x + 1 at (0, 1),
        // and the reduced equation's other root, x = 1, is the function's hole.
        val line = createMathLineWidgetBetween(MathPoint(-.5, 0.0), MathPoint(1.0, 3.0)).copy(id = 3L)
        // Typed values carry their calculation, bound to the raw text.
        fun typed(raw: String, value: Double, node: MathValueNode) = MathScalarInput(raw, value,
            MathCalculation(1, MathCalculation.hash(raw), "test", MathCalculationStatus.EXACT, node, value.toString(), 53).json().toString())
        val typed = line.copy(geoObjects = line.geoObjects.map { shape ->
            (shape as GeoObject.LineSegment).copy(metadata = MathObjectMetadata("line", scalarInputs = mapOf(
                "startX" to typed("-1/2", -.5, MathValueNode(MathValueKind.RATIONAL, "-1", "2")),
                "startY" to typed("0", 0.0, MathValueNode(MathValueKind.INTEGER, "0")),
                "endX" to typed("1", 1.0, MathValueNode(MathValueKind.INTEGER, "1")),
                "endY" to typed("3", 3.0, MathValueNode(MathValueKind.INTEGER, "3")))))
        })
        val sent = mutableListOf<MathSolveProblem>()
        val solver = MathConstructionSolver { problems ->
            sent += problems
            problems.map { if (it.exact) exact(true, MathExactSolution(integer(0), integer(1), 0.0), excluded = listOf(integer(1))) else numeric(MathPoint(1e-7, 1.0000001)) }
        }
        val request = MathEditorRequest(MathEditorOperation.INTERSECTION, MathPoint(0.0, 0.0), guess = MathPoint(0.1, 1.1), selectedWidgetIds = listOf(1L, 3L))
        val crossing = solver.build { s -> buildMathWidgetsFromRequest(request, listOf(f, typed), solver = s) }.single()
        val exactProblem = sent.single { it.exact }
        assertEquals(MathSolveKind.LINE, exactProblem.kind)
        assertEquals(MathPoint(0.0, 1.0), MathPoint(crossing.point().x, crossing.point().y))
        assertEquals(listOf(MathValueKind.RATIONAL, MathValueKind.INTEGER, MathValueKind.INTEGER, MathValueKind.INTEGER),
            exactProblem.operands.map { (it as MathExactOperand.Exact).value.kind })
        assertEquals(listOf("1"), crossing.point().solutionInfo()!!.excluded.map { it.value!!.displayText() })
        // The wire request keeps them exact.
        val wire = exactProblem.toSolveRequestOrNull()!!
        assertEquals(GraphSolve.LINE, wire.kind)
        assertTrue(wire.operands.all { it.tag == GeometryEval.Operand.VALUE })
    }

    @Test fun solveResultsBecomeHostSetsBoundToTheirRequest() {
        val problem = MathSolveProblem(MathSolveKind.ZEROS, "y=x^2-2", "x", -5.0, 5.0, exact = true)
        val request = problem.toSolveRequestOrNull()!!
        val h = request.hash()
        fun result(value: MathValue, approximation: String) = MathResult(4, h, "engine", MathResult.Status.EXACT, value, approximation, 53, "real", emptyList(), "")
        val root = MathValue.apply(MathValue.Operator.SQRT, listOf(MathValue.integer("2")))
        val eval = SolveEval(4, h, "engine", SolveEval.READY, GraphResult.Y_OF_X, true, 1,
            listOf(SolveEval.Solution(result(root, sqrt(2.0).toString()), result(MathValue.integer("0"), "0.0"), 0.0)), emptyList())
        val outcome = eval.toHostOutcome(request, 4, "engine")
        assertTrue(outcome.solutionSet!!.complete)
        assertEquals(listOf(MathPoint(sqrt(2.0), 0.0)), outcome.points)
        assertThrows(IllegalArgumentException::class.java) { eval.toHostOutcome(request, 5, "engine") }
        assertThrows(IllegalArgumentException::class.java) { eval.toHostOutcome(request, 4, "other") }
        // A numerical (approximate) problem or a VALUES problem has no exact request.
        assertNull(problem.copy(exact = false).toSolveRequestOrNull())
        assertNull(problem.copy(kind = MathSolveKind.VALUES).toSolveRequestOrNull())
    }

    @Test fun aDependentZeroFollowsItsFunctionAtOnceAndBecomesExactAfterwards() {
        val f = function(1, "y=x^2-2", "x^2-2")
        val built = runBlocking { MathConstructionSolver { problems -> problems.map { if (it.exact) MathSolveOutcome(MathSolveStatus.UNSUPPORTED) else numeric(MathPoint(1.4142136, 0.0)) } }
            .build { s -> buildMathWidgetsFromRequest(zeroRequest, listOf(f), solver = s) } }.single().copy(id = 2L)
        val widgets = mutableListOf(f, built)
        // f becomes x² − 3: the numerical zero is enough to rebuild; the exact set is fetched afterwards.
        widgets[0] = function(1, "y=x^2-3", "x^2-3")
        val cache = MathSolveCache()
        val numericProblem = rebuildDependentMathWidgets(widgets, setOf(1L), cache).pending.single()
        cache.put(numericProblem, numeric(MathPoint(1.7320508, 0.0)))
        val first = rebuildDependentMathWidgets(widgets, setOf(1L), cache)
        assertTrue(first.rebuilt && first.pending.isEmpty())
        assertEquals(1.7320508, widgets[1].point().x, 0.0)
        val exactProblem = first.optional.single()
        assertTrue(exactProblem.exact && exactProblem.input == "y=x^2-3")
        val root3 = calc(MathCalculationStatus.EXACT, MathValueNode(MathValueKind.APPLY, operator = MathOperator.SQRT,
            arguments = listOf(MathValueNode(MathValueKind.INTEGER, "3"))), sqrt(3.0).toString())
        cache.put(exactProblem, exact(true, MathExactSolution(root3, integer(0), 0.0)))
        val second = rebuildDependentMathWidgets(widgets, setOf(1L), cache)
        assertTrue(second.optional.isEmpty())
        assertEquals(2L, widgets[1].id)
        assertEquals("√3", widgets[1].point().exactText("x"))
        assertEquals(MathSolutionStatus.COMPLETE, widgets[1].point().solutionInfo()!!.status)
    }
}
