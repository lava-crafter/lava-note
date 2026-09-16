package com.lavacrafter.notes.math

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset

/** Samples graph coordinates without coupling callers to rendering. */
fun sampleFunctionGraph(graph: GeoObject.FunctionGraph, viewport: RectF, zoom: Float = 1f): List<Offset> {
    val expression = buildExpression(normalizeMathExpression(graph.expression, graph.variableName), graph.variableName) ?: return emptyList()
    val spacing = (graph.sampleSpacingPx / zoom.coerceAtLeast(.001f)).coerceIn(.001f, 24f)
    val points = mutableListOf<Offset>()
    val start = graph.domainStart ?: if (graph.orientation == GraphOrientation.Y_OF_X) viewport.left else viewport.top
    val end = graph.domainEnd ?: if (graph.orientation == GraphOrientation.Y_OF_X) viewport.right else viewport.bottom
    var axis = start
    while (axis <= end + .0001f) {
        val value = evaluateExpression(expression, graph.variableName, axis.toDouble())?.toFloat()
        points += if (value != null && value.isFinite()) {
            if (graph.orientation == GraphOrientation.Y_OF_X) Offset(axis, value) else Offset(value, axis)
        } else Offset(Float.NaN, Float.NaN)
        axis += spacing
    }
    return points
}
