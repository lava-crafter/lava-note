package com.lavacrafter.notes.math

/** Transient validation of a specific editor input; not serialized in a dependency or source. */
data class PreparedGraphInput(val input: String, val defaultVariable: String, val graph: ParsedGraphInput) {
    fun matches(raw: String, variable: String): Boolean = input == raw && defaultVariable == variable
}

internal fun updateMathFunctionSettings(widget: MathWidget, draft: MathFunctionSettingsDraft, prepared: ParsedGraphInput?): MathWidget? {
    val graphIndex = widget.geoObjects.indexOfFirst { it is GeoObject.FunctionGraph }
    val graph = widget.geoObjects.getOrNull(graphIndex) as? GeoObject.FunctionGraph ?: return null
    val original = MathFunctionSettingsDraft.fromWidget(widget, graph)
    val unchanged = draft.expressionText == original.expressionText && draft.variableText == original.variableText
    val definition = if (unchanged) ParsedGraphInput(graph.expression, graph.variableName, graph.orientation) else prepared ?: return null
    val changed = graph.copy(rawInput = draft.expressionText, expression = definition.expression,
        variableName = definition.variableName, orientation = definition.orientation, color = draft.colorArgb)
    return widget.copy(geoObjects = widget.geoObjects.mapIndexed { index, value -> if (index == graphIndex) changed else value },
        measurementDisplayMode = draft.displayMode, dependency = widget.dependency?.copy(
            expression = draft.expressionText, variableName = draft.variableText.ifBlank { "x" },
            measurementDisplayMode = draft.displayMode, colorArgb = draft.colorArgb))
}
