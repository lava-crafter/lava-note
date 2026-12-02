// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

/** Transient validation of a specific editor input; not serialized in a dependency or source. */
data class PreparedGraphInput(val input: String, val defaultVariable: String, val graph: ParsedGraphInput) {
    fun matches(raw: String, variable: String): Boolean = input == raw && defaultVariable == variable
}

/** P7-B4: the plugin's reading of an editor input as a curve (math2/7); transient like [PreparedGraphInput]. */
data class PreparedCurveInput(val input: String, val kind: MathCurveKind) {
    fun matches(raw: String): Boolean = input == raw
}

/**
 * The function settings applied to [widget]'s graph or curve. The text becomes whatever the plugin read
 * it as ([prepared] graph or [curve]); an unchanged text keeps its object. A parametric or polar curve
 * takes [range] (null when it is not a valid range).
 */
internal fun updateMathFunctionSettings(widget: MathWidget, draft: MathFunctionSettingsDraft, prepared: ParsedGraphInput?,
    curve: MathCurveKind? = null, range: Pair<MathScalarInput, MathScalarInput>? = null): MathWidget? {
    val index = widget.geoObjects.indexOfFirst { it.isPlotted() }
    val original = widget.geoObjects.getOrNull(index) ?: return null
    val source = MathFunctionSettingsDraft.fromWidget(widget, original)
    val sameText = draft.expressionText == source.expressionText
    fun curveWith(kind: MathCurveKind, base: GeoObject.Curve?): GeoObject.Curve? {
        val (start, end) = if (kind == MathCurveKind.IMPLICIT) (base?.parameterStart ?: DefaultCurveStart) to (base?.parameterEnd ?: DefaultCurveEnd)
            else range ?: return null
        return (base ?: GeoObject.Curve(draft.expressionText, kind, label = (original as? GeoObject.FunctionGraph)?.label,
            strokeWidth = (original as? GeoObject.FunctionGraph)?.strokeWidth ?: 4f, metadata = original.metadata))
            .copy(rawInput = draft.expressionText, kind = kind, parameterStart = start, parameterEnd = end, color = draft.colorArgb)
    }
    val changed: GeoObject = when {
        original is GeoObject.Curve && sameText -> curveWith(original.kind, original) ?: return null
        original is GeoObject.FunctionGraph && sameText && draft.variableText == source.variableText ->
            original.copy(rawInput = draft.expressionText, color = draft.colorArgb)
        prepared != null -> (original as? GeoObject.FunctionGraph ?: GeoObject.FunctionGraph(prepared.expression,
            label = (original as? GeoObject.Curve)?.label, strokeWidth = (original as? GeoObject.Curve)?.strokeWidth ?: 4f, metadata = original.metadata))
            .copy(rawInput = draft.expressionText, expression = prepared.expression, variableName = prepared.variableName,
                orientation = prepared.orientation, color = draft.colorArgb)
        curve != null -> curveWith(curve, original as? GeoObject.Curve) ?: return null
        else -> return null
    }
    val curveInputs = (changed as? GeoObject.Curve)?.takeIf { it.kind != MathCurveKind.IMPLICIT }
        ?.let { mapOf(CURVE_START_FIELD to it.parameterStart, CURVE_END_FIELD to it.parameterEnd) }.orEmpty()
    return widget.copy(geoObjects = widget.geoObjects.mapIndexed { i, value -> if (i == index) changed else value },
        measurementDisplayMode = draft.displayMode, dependency = widget.dependency?.copy(
            expression = draft.expressionText, variableName = draft.variableText.ifBlank { "x" },
            measurementDisplayMode = draft.displayMode, colorArgb = draft.colorArgb,
            scalarInputs = widget.dependency.scalarInputs - setOf(CURVE_START_FIELD, CURVE_END_FIELD) + curveInputs))
}
