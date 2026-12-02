// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import com.lavacrafter.notes.data.math.MathCalculation
import com.lavacrafter.notes.data.math.MathCalculationStatus
import com.lavacrafter.notes.data.math.MathOperator
import com.lavacrafter.notes.data.math.MathValueKind
import com.lavacrafter.notes.data.math.MathValueNode
import kotlin.math.abs
import kotlin.math.max

/**
 * P7-C2: tangents to functions and derivative functions. The math plugin (math2/8) gives the exact
 * derivative and, at a typed position, the exact value and slope; without it (an older plugin, or a
 * function Core cannot differentiate such as max) the slope is a central difference of plugin values
 * that is only accepted when both one-sided slopes agree, so a corner gets no tangent.
 */

/** The derived value key of a function tangent's slope (dy/dx); lines that carry it show their slope. */
internal const val FUNCTION_TANGENT_SLOPE_KEY = "slope"

private fun MathCalculation.isNumber() = status == MathCalculationStatus.EXACT || status == MathCalculationStatus.APPROXIMATE
private fun MathCalculation.number() = approximation?.toDoubleOrNull()?.takeIf { isNumber() && it.isFinite() }

/** The derivative problem for [graph]: at [axis] (typed as [axisInput] when that is its exact meaning), or text only. */
internal fun derivativeProblem(graph: GeoObject.FunctionGraph, axis: Double? = null, axisInput: String? = null) =
    MathSolveProblem(MathSolveKind.DERIVATIVE, graph.solveInput(), graph.variableName, Double.NaN, Double.NaN,
        listOfNotNull(axis), positionInputs = if (axis == null) emptyList() else listOf(axisInput.orEmpty()))

private class TangentAt(val value: Double, val slope: Double, val exact: MathDerivativeValues?)

/** Value and slope of [graph] at [axis]; null while pending or where there is no tangent (undefined, a corner). */
private fun tangentAt(graph: GeoObject.FunctionGraph, axis: Double, axisInput: String?, solver: MathGraphSolver): TangentAt? {
    val outcome = solver.solve(derivativeProblem(graph, axis, axisInput)) ?: return null
    if (outcome.status == MathSolveStatus.READY && outcome.orientation == graph.orientation) {
        val at = outcome.values.singleOrNull() ?: return null
        val value = at.value.number(); val slope = at.slope.number()
        if (value != null && slope != null) return TangentAt(value, slope, at)
        // Undefined: no value or no slope (a pole, a corner, a vertical tangent). Unsupported: decide numerically.
        if (at.value.status != MathCalculationStatus.UNSUPPORTED && at.slope.status != MathCalculationStatus.UNSUPPORTED) return null
    } else if (outcome.status != MathSolveStatus.UNSUPPORTED) return null
    return numericTangentAt(graph, axis, solver)
}

/** A central difference of plugin values (math2/4), accepted only where both one-sided slopes agree. */
private fun numericTangentAt(graph: GeoObject.FunctionGraph, axis: Double, solver: MathGraphSolver): TangentAt? {
    val h = 1e-5 * max(1.0, abs(axis))
    val positions = listOf(axis - h, axis, axis + h)
    val problem = MathSolveProblem(MathSolveKind.VALUES, graph.solveInput(), graph.variableName, Double.NaN, Double.NaN, positions)
    val values = solver.candidates(problem, graph).map { it.y }
    if (values.size != 3 || values.any { !it.isFinite() }) return null
    val (left, center, right) = values
    val backward = (center - left) / h
    val forward = (right - center) / h
    if (abs(forward - backward) > 1e-3 * max(1.0, abs(forward) + abs(backward))) return null
    return TangentAt(center, (right - left) / (2 * h), null)
}

/**
 * The tangent line to [graph] at [axis] (x for y = f(x), y for x = f(y)): an infinite line from the
 * point of tangency one unit along the axis. The point and, for y = f(x), the slope keep the plugin's
 * exact values; null while the slope is being computed or where the function has no tangent.
 */
internal fun functionTangentLine(graph: GeoObject.FunctionGraph, axis: Double, axisInput: String?, solver: MathGraphSolver): GeoObject.LineSegment? {
    if (!axis.isFinite()) return null
    val at = tangentAt(graph, axis, axisInput, solver) ?: return null
    val sideways = graph.orientation == GraphOrientation.X_OF_Y
    val (x, y) = if (sideways) at.value to axis else axis to at.value
    val (dx, dy) = if (sideways) at.slope to 1.0 else 1.0 to at.slope
    val line = GeoObject.LineSegment(x, y, x + dx, y + dy, strokeWidth = graph.strokeWidth, color = graph.color,
        representation = LineRepresentation.LINE)
    val exact = at.exact ?: return line.withFunctionSlope(null)
    val derived = linkedMapOf<String, MathDerivedValue>()
    val (xValue, yValue) = if (sideways) exact.value to exact.position else exact.position to exact.value
    if (xValue.isNumber()) derived["startX"] = MathDerivedValue.of(line.startX, xValue)
    if (yValue.isNumber()) derived["startY"] = MathDerivedValue.of(line.startY, yValue)
    return line.withFunctionSlope(if (sideways) exact.slope.reciprocal() else exact.slope, derived)
}

/** dy/dx of a sideways tangent from its dx/dy: 1/m (no slope when m = 0, the line is vertical). */
private fun MathCalculation.reciprocal(): MathCalculation? {
    val m = number()?.takeIf { it != 0.0 } ?: return null
    val decimal = (1 / m).toString().takeIf { com.lavacrafter.notes.data.math.validApproximation(it) } ?: return null
    if (status != MathCalculationStatus.EXACT || value == null)
        return copy(status = MathCalculationStatus.APPROXIMATE, value = MathValueNode(MathValueKind.DECIMAL, decimal), approximation = decimal)
    return copy(value = MathValueNode(MathValueKind.APPLY, operator = MathOperator.POWER,
        arguments = listOf(value, MathValueNode(MathValueKind.INTEGER, "-1"))), approximation = decimal)
}

/**
 * Marks [this] line as a function tangent: it carries a slope measurement (dy/dx, exact when
 * [slope] is) whose value is what the line's own endpoints give, so the exact value stays valid.
 */
private fun GeoObject.LineSegment.withFunctionSlope(slope: MathCalculation?, derived: Map<String, MathDerivedValue> = emptyMap()): GeoObject.LineSegment {
    val base = metadata ?: MathObjectMetadata(java.util.UUID.randomUUID().toString())
    val values = derived.toMutableMap()
    val shown = functionTangentSlope()
    values[FUNCTION_TANGENT_SLOPE_KEY] = if (slope != null && shown != null) MathDerivedValue.of(shown, slope)
        else MathDerivedValue(shown ?: Double.NaN, "")
    return copy(metadata = base.copy(derivedValues = base.derivedValues + values))
}

/** dy/dx of a line, or null when it is vertical. */
internal fun GeoObject.LineSegment.functionTangentSlope(): Double? =
    (endX - startX).takeIf { it != 0.0 }?.let { (endY - startY) / it }

internal val GeoObject.LineSegment.isFunctionTangent: Boolean
    get() = metadata?.derivedValues?.containsKey(FUNCTION_TANGENT_SLOPE_KEY) == true

/**
 * The derivative of [graph] as a new function: the plugin's derivative text drawn like any typed
 * function, on [graph]'s domain. Null while pending or when the derivative has no form in the dialect.
 */
internal fun derivativeFunctionWidget(graph: GeoObject.FunctionGraph, label: String?, pageIndex: Int,
    dependency: MathWidgetDependencySpec?, solver: MathGraphSolver): MathWidget? {
    val outcome = solver.solve(derivativeProblem(graph)) ?: return null
    if (outcome.status != MathSolveStatus.READY || outcome.orientation != graph.orientation || outcome.derivative.isBlank()) return null
    val input = (if (graph.orientation == GraphOrientation.X_OF_Y) "x=" else "y=") + outcome.derivative
    val widget = createMathFunctionWidget(input = input, variableName = graph.variableName, label = label, pageIndex = pageIndex,
        interactionMode = MathWidgetInteractionMode.FUNCTION, dependency = dependency,
        preparedInput = ParsedGraphInput(outcome.derivative, graph.variableName, graph.orientation))
    return widget.copy(geoObjects = widget.geoObjects.map { shape ->
        if (shape is GeoObject.FunctionGraph) shape.copy(domainStart = graph.domainStart, domainEnd = graph.domainEnd,
            strokeWidth = graph.strokeWidth) else shape
    })
}

/** f → f', f' → f'', an unnamed function → f'. */
internal fun derivativeLabel(source: String?): String = (source?.takeIf { it.isNotBlank() } ?: "f") + "'"
