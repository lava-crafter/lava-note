// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import com.lavacrafter.notes.math.compute.MathConstructionSolver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Host half of function constructions: which problem is sent to the plugin, how its candidates are
 * filtered and chosen, and how pending or failed answers affect previews and dependent widgets.
 * The numerical root finding itself is tested in the plugin (MathGraphSolverTest).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MathGraphSolvingTest {
    private class FakeSolver(private val answer: (MathSolveProblem) -> MathSolveOutcome?) : MathGraphSolver {
        val asked = mutableListOf<MathSolveProblem>()
        override fun solve(problem: MathSolveProblem): MathSolveOutcome? { asked += problem; return answer(problem) }
    }
    private fun ready(vararg points: MathPoint, orientation: GraphOrientation = GraphOrientation.Y_OF_X) =
        MathSolveOutcome(MathSolveStatus.READY, orientation, points.toList())

    private fun assertSameBits(expected: Double, actual: Double) =
        assertEquals(java.lang.Double.doubleToRawLongBits(expected), java.lang.Double.doubleToRawLongBits(actual))

    @Test fun lineCrossingSendsTheSharedAxisRangeAndKeepsDoubleBits() {
        val base = 16_777_217.125
        val graph = GeoObject.FunctionGraph("0", domainStart = base, domainEnd = base + 2.0)
        val line = GeoObject.LineSegment(startX = base, startY = 0.0, endX = base + 1.0, endY = 1.0)
        val solver = FakeSolver { ready(MathPoint(base, 0.0)) }
        val point = nearestIntersection(listOf(graph, line), MathPoint(base, 0.0), solver = solver)!!
        assertSameBits(base, point.x)
        val problem = solver.asked.single()
        assertEquals(MathSolveKind.LINE, problem.kind)
        assertEquals("0", problem.input)
        assertSameBits(base, problem.minAxis); assertSameBits(base + 1.0, problem.maxAxis)
        assertEquals(listOf(base, 0.0, 1.0, 1.0), problem.params)
    }

    @Test fun candidatesOutsideTheRepresentedSegmentOrOrientationAreIgnored() {
        val graph = GeoObject.FunctionGraph("x", domainStart = -10.0, domainEnd = 10.0)
        val segment = GeoObject.LineSegment(0.0, 0.0, 1.0, 0.0)
        // (5, 0) lies on the infinite line but not on the segment.
        val outside = FakeSolver { ready(MathPoint(5.0, 0.0)) }
        assertNull(nearestIntersection(listOf(graph, segment), MathPoint(5.0, 0.0), solver = outside))
        // A result parsed as x(y) does not belong to the stored y(x) graph.
        val turned = FakeSolver { ready(MathPoint(0.5, 0.0), orientation = GraphOrientation.X_OF_Y) }
        assertNull(nearestIntersection(listOf(graph, segment), MathPoint(0.5, 0.0), solver = turned))
        val nearest = FakeSolver { ready(MathPoint(0.1, 0.0), MathPoint(0.9, 0.0)) }
        assertEquals(MathPoint(0.9, 0.0), nearestIntersection(listOf(graph, segment), MathPoint(0.8, 0.0), solver = nearest))
    }

    @Test fun disjointDomainsAndOutsideEndpointsAskNothing() {
        val graph = GeoObject.FunctionGraph("0", domainStart = 0.0, domainEnd = 1.0)
        val solver = FakeSolver { error("nothing should be solved: $it") }
        assertNull(nearestIntersection(listOf(graph, GeoObject.FunctionGraph("x - 5", domainStart = 10.0, domainEnd = 11.0)),
            MathPoint(5.0, 0.0), solver = solver))
        listOf(LineRepresentation.SEGMENT, LineRepresentation.RAY).forEach { representation ->
            assertNull(nearestIntersection(listOf(graph, GeoObject.LineSegment(10.0, -1.0, 10.0, 1.0, representation = representation)),
                MathPoint(10.0, 0.0), solver = solver))
        }
        assertNull(nearestIntersection(listOf(graph, GeoObject.LineSegment(1.0001, -1.0, 1.0001, 1.0)), MathPoint(1.0001, 0.0), solver = solver))
        assertTrue(solver.asked.isEmpty())
    }

    @Test fun closedDomainEndpointsBecomeSingleAxisProblems() {
        val graph = GeoObject.FunctionGraph("0", domainStart = 0.0, domainEnd = 1.0)
        val solver = FakeSolver { ready(MathPoint(1.0, 0.0)) }
        assertNotNull(nearestIntersection(listOf(graph, GeoObject.FunctionGraph("0", domainStart = 1.0, domainEnd = 2.0)), MathPoint(1.0, 0.0), solver = solver))
        assertNotNull(nearestIntersection(listOf(graph, GeoObject.Circle(centerX = 2.0, centerY = 0.0, radius = 1.0)), MathPoint(1.0, 0.0), solver = solver))
        val (touching, circle) = solver.asked
        assertEquals(MathSolveKind.FUNCTION, touching.kind)
        assertEquals(1.0 to 1.0, touching.minAxis to touching.maxAxis)
        assertEquals(MathSolveKind.CIRCLE, circle.kind)
        assertEquals(1.0 to 1.0, circle.minAxis to circle.maxAxis)
        assertEquals(listOf(2.0, 0.0, 1.0), circle.params)
    }

    @Test fun crossOrientationSendsTheYOfXFunctionFirstWithTheOtherAxisAsGate() {
        val xOfY = GeoObject.FunctionGraph("y^2", variableName = "y", orientation = GraphOrientation.X_OF_Y, domainStart = -3.0, domainEnd = 3.0)
        val yOfX = GeoObject.FunctionGraph("x^2", domainStart = -2.0, domainEnd = 2.0)
        val solver = FakeSolver { ready(MathPoint(1.0, 1.0)) }
        assertEquals(MathPoint(1.0, 1.0), nearestIntersection(listOf(xOfY, yOfX), MathPoint(1.0, 1.0), solver = solver))
        val problem = solver.asked.single()
        assertEquals("x^2", problem.input); assertEquals("x=y^2", problem.secondInput)
        assertEquals(-2.0 to 2.0, problem.minAxis to problem.maxAxis)
        assertEquals(listOf(-3.0, 3.0), problem.params)
    }

    @Test fun zeroAndExtremumSearchAroundTheGuessInsideTheViewport() {
        val graph = GeoObject.FunctionGraph("x - 16777217.125")
        val axis = 16_777_217.125
        val solver = FakeSolver { ready(MathPoint(axis, 0.0)) }
        assertSameBits(axis, nearestZeroPoint(graph, MathPoint(axis, 0.0), searchRadiusPx = 2.0, solver = solver)!!.x)
        assertEquals(MathSolveProblem(MathSolveKind.ZEROS, "x - 16777217.125", "x", axis - 2.0, axis + 2.0), solver.asked.single())
        val clipped = FakeSolver { ready(MathPoint(1.0, 3.0)) }
        nearestExtremumPoint(graph, MathPoint(0.0, 0.0), searchRadiusPx = 250.0, viewport = android.graphics.RectF(-5f, -5f, 5f, 5f),
            findMax = true, solver = clipped)
        assertEquals(MathSolveKind.MAXIMA, clipped.asked.single().kind)
        assertEquals(-5.0 to 5.0, clipped.asked.single().minAxis to clipped.asked.single().maxAxis)
    }

    @Test fun pointOnFunctionAsksForOneValue() {
        val graph = GeoObject.FunctionGraph("x^2", strokeWidth = 4f)
        val solver = FakeSolver { ready(MathPoint(2.0, 4.0)) }
        assertEquals(MathPoint(2.0, 4.0), nearestIntersection(listOf(GeoObject.Point(2.0, 4.0), graph), MathPoint(2.0, 4.0), solver = solver))
        assertEquals(MathSolveKind.VALUES, solver.asked.single().kind)
        assertEquals(listOf(2.0), solver.asked.single().params)
        val undefined = FakeSolver { ready(MathPoint(2.0, Double.NaN)) }
        assertNull(nearestIntersection(listOf(GeoObject.Point(2.0, 4.0), graph), MathPoint(2.0, 4.0), solver = undefined))
    }

    private fun zeroDependentWorkspace(): MutableList<MathWidget> {
        val functionWidget = MathWidget(id = 1L, geoObjects = listOf(GeoObject.FunctionGraph("x-1", rawInput = "x-1")))
        val zeroRequest = MathEditorRequest(MathEditorOperation.ZERO, MathPoint(0.0, 0.0), guess = MathPoint(1.0, 0.0),
            selectedWidgetIds = listOf(1L))
        val zero = buildMathWidgetsFromRequest(zeroRequest, listOf(functionWidget),
            solver = FakeSolver { ready(MathPoint(1.0, 0.0)) }).single().copy(id = 2L)
        return mutableListOf(functionWidget, zero)
    }

    @Test fun dependentsWaitForAnswersAndSurviveTimeoutsButFollowRealResults() {
        val widgets = zeroDependentWorkspace()
        val moved = (widgets[0].geoObjects.single() as GeoObject.FunctionGraph).copy(expression = "x-3", rawInput = "x-3")
        widgets[0] = widgets[0].copy(geoObjects = listOf(moved))
        val cache = MathSolveCache()
        val pending = rebuildDependentMathWidgets(widgets, setOf(1L), cache)
        assertEquals(MathSolveKind.ZEROS, pending.pending.single().kind)
        assertEquals("x-3", pending.pending.single().input)
        assertEquals(MathPoint(1.0, 0.0), widgets[1].firstPointDocumentMathPointOrNull())

        // A timeout or a missing plugin is not evidence that the zero disappeared.
        val problem = pending.pending.single()
        listOf(MathSolveStatus.TIMEOUT, MathSolveStatus.UNAVAILABLE).forEach { status ->
            val blocked = rebuildDependentMathWidgets(widgets, setOf(1L), cache, mapOf(problem to MathSolveOutcome(status)))
            assertTrue(blocked.pending.isEmpty())
            assertEquals(2, widgets.size)
            assertEquals(MathPoint(1.0, 0.0), widgets[1].firstPointDocumentMathPointOrNull())
            assertTrue("shown faded as the last result", widgets[1].outdated)
        }

        cache.put(problem, ready(MathPoint(3.0, 0.0)))
        assertTrue(rebuildDependentMathWidgets(widgets, setOf(1L), cache).let { it.rebuilt && it.pending.isEmpty() })
        assertEquals(2L, widgets[1].id)
        assertEquals(MathPoint(3.0, 0.0), widgets[1].firstPointDocumentMathPointOrNull())
        assertFalse(widgets[1].outdated)

        // A computed "no zero here" keeps the dependent as undefined (P7-C1; it was deleted before).
        val none = MathSolveCache().apply { put(problem, ready()) }
        assertTrue(rebuildDependentMathWidgets(widgets, setOf(1L), none).rebuilt)
        assertEquals(listOf(1L, 2L), widgets.map { it.id })
        assertEquals(MathUndefinedReason.NO_RESULT, widgets[1].undefinedReason)
    }

    @Test fun resolverCachesOnlyDeterministicOutcomesAndBatchesWithinTheWireLimits() = runBlocking {
        val batches = mutableListOf<Int>()
        var status = MathSolveStatus.TIMEOUT
        val resolver = MathConstructionSolver { problems ->
            batches += problems.size
            problems.map { if (status == MathSolveStatus.READY) ready(MathPoint(it.minAxis, 0.0)) else MathSolveOutcome(status) }
        }
        val problems = (0 until 20).map { MathSolveProblem(MathSolveKind.ZEROS, "x-$it", "x", it.toDouble(), it + 1.0) }
        val transient = resolver.resolve(problems)
        assertEquals(listOf(16, 4), batches)
        assertEquals(20, transient.size)
        assertNull(resolver.cache.get(problems[0]))
        status = MathSolveStatus.READY
        assertTrue(resolver.resolve(problems).isEmpty())
        assertEquals(MathPoint(0.0, 0.0), resolver.cache.get(problems[0])!!.points.single())
        batches.clear()
        resolver.resolve(problems)
        assertTrue(batches.isEmpty())
        // Out-of-range requests never reach the plugin and are not retried.
        val far = MathSolveProblem(MathSolveKind.ZEROS, "x", "x", -2e8, 0.0)
        resolver.resolve(listOf(far))
        assertTrue(batches.isEmpty())
        assertEquals(MathSolveStatus.UNSUPPORTED, resolver.cache.get(far)!!.status)
    }

    @Test fun previewBuildResolvesWhatItNeedsAndReportsAMissingPluginAsNoPreview() = runBlocking {
        val functionWidget = MathWidget(id = 1L, geoObjects = listOf(GeoObject.FunctionGraph("x-1", rawInput = "x-1")))
        val request = MathEditorRequest(MathEditorOperation.ZERO, MathPoint(0.0, 0.0), guess = MathPoint(1.0, 0.0), selectedWidgetIds = listOf(1L))
        val working = MathConstructionSolver { problems -> problems.map { ready(MathPoint(1.0, 0.0)) } }
        val built = working.build { solver -> buildMathWidgetsFromRequest(request, listOf(functionWidget), solver = solver) }
        assertEquals(MathPoint(1.0, 0.0), built.single().firstPointDocumentMathPointOrNull())
        val missing = MathConstructionSolver { error("plugin not installed") }
        assertTrue(missing.build { solver -> buildMathWidgetsFromRequest(request, listOf(functionWidget), solver = solver) }.isEmpty())
    }
}
