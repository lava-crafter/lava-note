// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import com.lavacrafter.notes.data.math.MathCalculation
import com.lavacrafter.notes.data.math.MathCalculationStatus
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max

/** How a zero, extremum or crossing point relates to the exact solution set of its construction. */
@Serializable
enum class MathSolutionStatus {
    /** Every solution on the searched range is known; this point is one of them. */
    COMPLETE,
    /** This point is an exact solution; others may exist on the range. */
    PARTIAL,
    /** A numerical candidate: the plugin could not reduce the equation (or has no math2/9). */
    NUMERIC,
}

/**
 * Exact solution set cache on a constructed point, recomputed with its construction: the set's status, how many
 * solutions the range holds, this point's residual, and the excluded axis values (domain conditions)
 * as MathCalculation JSON, named by the function's [variable].
 */
@Serializable
data class MathSolutionInfo(
    val status: MathSolutionStatus,
    val count: Int = 0,
    val residual: Double? = null,
    val excludedJson: List<String> = emptyList(),
    val variable: String = "x",
) {
    val excluded: List<MathCalculation> get() = excludedJson.mapNotNull { runCatching { MathCalculation.read(org.json.JSONObject(it)) }.getOrNull() }
}

/** A constructed point and, for a function construction, its exact coordinates and solution set. */
internal data class MathConstructedPoint(
    val point: MathPoint,
    val solution: MathSolutionInfo? = null,
    val x: MathCalculation? = null,
    val y: MathCalculation? = null,
)

/** The exact operand of [key] on [shape]: its exact value when known, else its Double. */
internal fun GeoObject.exactOperand(key: String): MathExactOperand {
    val exact = exactValue(key)?.takeIf { it.status == MathCalculationStatus.EXACT }?.value
    return exact?.let(MathExactOperand::Exact) ?: MathExactOperand.Approximate(exactFieldValue(key) ?: Double.NaN)
}

internal fun GeoObject.LineSegment.exactPointOperands() = listOf("startX", "startY", "endX", "endY").map(::exactOperand)
internal fun GeoObject.Circle.exactCircleOperands() = listOf("centerX", "centerY", "radius").map(::exactOperand)

/**
 * The exact solution of [numeric]'s construction that [chosen] (the numerical candidate the host picked)
 * is: the same equation and range solved by the plugin (math2/9). Pending, it is recorded and [chosen]
 * stays as it is; without an exact set (unsupported, an older plugin, a transcendental function) the
 * point is a numerical candidate.
 */
internal fun MathGraphSolver.refineExact(chosen: MathPoint, numeric: MathSolveProblem, graph: GeoObject.FunctionGraph,
    operands: List<MathExactOperand> = emptyList()): MathConstructedPoint {
    val problem = numeric.copy(params = emptyList(), exact = true, operands = operands)
    val outcome = solveOptional(problem) ?: return MathConstructedPoint(chosen)
    val numericInfo = MathSolutionInfo(MathSolutionStatus.NUMERIC, variable = graph.variableName)
    val set = outcome.solutionSet
    if (outcome.status != MathSolveStatus.READY || set == null || outcome.orientation != graph.orientation) return MathConstructedPoint(chosen, numericInfo)
    fun axis(point: MathPoint) = if (graph.orientation == GraphOrientation.Y_OF_X) point.x else point.y
    fun value(point: MathPoint) = if (graph.orientation == GraphOrientation.Y_OF_X) point.y else point.x
    // Numerical extrema are refined on a grid of the range; roots and crossings to about 1e-6.
    val axisTolerance = if (numeric.kind == MathSolveKind.MINIMA || numeric.kind == MathSolveKind.MAXIMA)
        max(1e-6, (numeric.maxAxis - numeric.minAxis) / 240) else 1e-5 * max(1.0, abs(axis(chosen)))
    val match = set.solutions.mapNotNull { solution -> solution.point?.let { solution to it } }
        .filter { (_, point) -> abs(axis(point) - axis(chosen)) <= axisTolerance && abs(value(point) - value(chosen)) <= 1e-2 * max(1.0, abs(value(chosen))) }
        .minByOrNull { (_, point) -> point.distanceTo(chosen) }
        ?: return MathConstructedPoint(chosen, numericInfo)
    val (solution, point) = match
    val info = MathSolutionInfo(if (set.complete) MathSolutionStatus.COMPLETE else MathSolutionStatus.PARTIAL, set.solutions.size,
        solution.residual, set.excluded.map { it.json().toString() }, graph.variableName)
    return MathConstructedPoint(point, info, solution.x, solution.y)
}

/** Attaches [constructed]'s solution set and exact coordinates to [this] point widget's point. */
internal fun MathWidget.withSolution(constructed: MathConstructedPoint): MathWidget {
    val info = constructed.solution ?: return this
    return copy(geoObjects = geoObjects.map { shape ->
        if (shape !is GeoObject.Point) return@map shape
        val base = shape.metadata ?: MathObjectMetadata(java.util.UUID.randomUUID().toString())
        val derived = buildMap {
            constructed.x?.let { put("x", MathDerivedValue.of(shape.x, it)) }
            constructed.y?.let { put("y", MathDerivedValue.of(shape.y, it)) }
        }
        shape.copy(metadata = base.copy(derivedValues = base.derivedValues + derived, solution = info))
    })
}

/** The solution set's status for the point settings, or null for a point without one. */
internal fun GeoObject.Point.solutionInfo(): MathSolutionInfo? = metadata?.solution
