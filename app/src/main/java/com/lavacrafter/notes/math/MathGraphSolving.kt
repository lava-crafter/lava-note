// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import com.lavacrafter.notes.data.math.MathCalculation

/**
 * Host-side description of the function solving a construction needs. The math plugin computes
 * these (math2/4 solveGraphs); constructions only read finished outcomes and never evaluate
 * expressions themselves. Ranges, line representations and nearest-candidate choice stay here.
 */
enum class MathSolveKind { ZEROS, MINIMA, MAXIMA, LINE, CIRCLE, FUNCTION, VALUES,
    /** P7-C2 (math2/8): the derivative's text, and value and slope at each of [MathSolveProblem.params]. */
    DERIVATIVE }

enum class MathSolveStatus { READY, UNSUPPORTED, TIMEOUT, UNAVAILABLE }

data class MathSolveProblem(
    val kind: MathSolveKind,
    val input: String,
    val variable: String,
    val minAxis: Double,
    val maxAxis: Double,
    val params: List<Double> = emptyList(),
    val secondInput: String = "",
    val secondVariable: String = "",
    /** P7-C2: the typed text of each position in [params] ("" for a plain Double), so the plugin can be exact. */
    val positionInputs: List<String> = emptyList(),
    /**
     * P7-C3 (math2/9): the exact solution set of this zero, extremum or crossing on the same range.
     * [operands] are then the line's two points (x0, y0, x1, y1) or the circle (cx, cy, r).
     */
    val exact: Boolean = false,
    val operands: List<MathExactOperand> = emptyList(),
)

/**
 * Approximate candidates: math (x, y) points, or (axis, value) pairs for [MathSolveKind.VALUES]. For
 * [MathSolveKind.DERIVATIVE], [derivative] is the derivative's raw text ("" when it has no form in
 * the dialect) and [values] holds the plugin's value and slope at each position.
 */
data class MathSolveOutcome(
    val status: MathSolveStatus,
    val orientation: GraphOrientation? = null,
    val points: List<MathPoint> = emptyList(),
    val derivative: String = "",
    val values: List<MathDerivativeValues> = emptyList(),
    /** P7-C3: the exact solution set of an [MathSolveProblem.exact] problem. */
    val solutionSet: MathSolutionSet? = null,
)

/**
 * P7-C3: every solution on the range ([complete]) or those the plugin found; each coordinate is exact
 * or approximate. [excluded] are axis values where the reduced equation holds but the function is
 * undefined (its domain conditions).
 */
data class MathSolutionSet(val complete: Boolean, val solutions: List<MathExactSolution>, val excluded: List<MathCalculation>)

data class MathExactSolution(val x: MathCalculation, val y: MathCalculation, val residual: Double) {
    val point: MathPoint? get() = x.approximation?.toDoubleOrNull()?.let { a -> y.approximation?.toDoubleOrNull()?.let { b -> MathPoint(a, b) } }
}

/** P7-C2: one position of a derivative problem; each value is exact, approximate, undefined or unsupported. */
data class MathDerivativeValues(val position: MathCalculation, val value: MathCalculation, val slope: MathCalculation)

/** Returns a finished outcome, or null while the problem has not been computed yet. */
fun interface MathGraphSolver {
    fun solve(problem: MathSolveProblem): MathSolveOutcome?

    /**
     * P7-C3: an answer that improves a result but is not needed for it (the exact solution set of a
     * numerical candidate): a construction is built without it, and it is fetched for a later pass.
     */
    fun solveOptional(problem: MathSolveProblem): MathSolveOutcome? = solve(problem)
}

/** For intersections that never involve a function (line/circle against the x-axis). */
internal val PureGeometryOnly = MathGraphSolver { error("Pure geometry asked for function solving: $it") }

/** The raw function a solve request carries; identical to the input used for function geometry. */
internal fun GeoObject.FunctionGraph.solveInput(): String =
    rawInput ?: if (orientation == GraphOrientation.Y_OF_X) expression else "x=$expression"

/**
 * Candidates for [graph], or an empty list when pending, failed, or solved under a different
 * orientation than the stored graph (the plugin parsed something other than what is drawn).
 */
internal fun MathGraphSolver.candidates(problem: MathSolveProblem, graph: GeoObject.FunctionGraph): List<MathPoint> {
    val outcome = solve(problem) ?: return emptyList()
    if (outcome.status != MathSolveStatus.READY || outcome.orientation != graph.orientation) return emptyList()
    return outcome.points
}

/** Content-keyed results shared by previews and dependency rebuilds of one screen. */
class MathSolveCache(private val capacity: Int = 512) {
    private val entries = object : LinkedHashMap<MathSolveProblem, MathSolveOutcome>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<MathSolveProblem, MathSolveOutcome>?) = size > capacity
    }

    @Synchronized fun get(problem: MathSolveProblem): MathSolveOutcome? = entries[problem]

    @Synchronized fun remove(problem: MathSolveProblem) { entries.remove(problem) }

    /** Only deterministic outcomes are retained; timeouts and transport failures are retried later. */
    @Synchronized fun put(problem: MathSolveProblem, outcome: MathSolveOutcome) {
        if (outcome.status == MathSolveStatus.READY || outcome.status == MathSolveStatus.UNSUPPORTED) entries[problem] = outcome
    }

    /** A solver view for one build attempt that records what it could not answer yet. */
    fun recorder(transient: Map<MathSolveProblem, MathSolveOutcome> = emptyMap()): MathSolveRecorder = MathSolveRecorder(this, transient)
}

class MathSolveRecorder internal constructor(
    private val cache: MathSolveCache,
    private val transient: Map<MathSolveProblem, MathSolveOutcome>,
) : MathGraphSolver {
    private val misses = linkedSetOf<MathSolveProblem>()
    private val optionalMisses = linkedSetOf<MathSolveProblem>()
    private val failures = linkedSetOf<MathSolveProblem>()
    val missing: Set<MathSolveProblem> get() = synchronized(misses) { misses.toSet() }

    /** Optional answers not known yet: worth fetching, but the build did not need them. */
    val optional: Set<MathSolveProblem> get() = synchronized(misses) { optionalMisses.toSet() }

    override fun solveOptional(problem: MathSolveProblem): MathSolveOutcome? =
        transient[problem] ?: cache.get(problem) ?: run { synchronized(misses) { optionalMisses += problem }; null }

    /** Problems answered only by a timeout or an unreachable plugin: no answer, not "no solution". */
    val blocked: Set<MathSolveProblem> get() = synchronized(misses) { failures.toSet() }

    override fun solve(problem: MathSolveProblem): MathSolveOutcome? {
        transient[problem]?.let { outcome ->
            if (outcome.status == MathSolveStatus.TIMEOUT || outcome.status == MathSolveStatus.UNAVAILABLE) synchronized(misses) { failures += problem }
            return outcome
        }
        return cache.get(problem) ?: run { synchronized(misses) { misses += problem }; null }
    }
}
