package com.lavacrafter.notes.math

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset

/** Samples graph coordinates without coupling callers to rendering. */
fun sampleFunctionGraph(graph: GeoObject.FunctionGraph, viewport: RectF, zoom: Float = 1f): List<Offset> {
    val expression = buildExpression(normalizeMathExpression(graph.expression, graph.variableName), graph.variableName) ?: return emptyList()
    val spacing = (graph.sampleSpacingPx / zoom.coerceAtLeast(.001f)).coerceIn(.001f, 24f)
    val points = mutableListOf<Offset>()
    val start = graph.domainStart ?: if (graph.orientation == GraphOrientation.Y_OF_X) viewport.left.toDouble() else viewport.top.toDouble()
    val end = graph.domainEnd ?: if (graph.orientation == GraphOrientation.Y_OF_X) viewport.right.toDouble() else viewport.bottom.toDouble()
    var axis = start
    while (axis <= end + .0001) {
        val value = evaluateExpression(expression, graph.variableName, axis)?.toFloat()
        points += if (value != null && value.isFinite()) {
            if (graph.orientation == GraphOrientation.Y_OF_X) Offset(axis.toFloat(), value) else Offset(value, axis.toFloat())
        } else Offset(Float.NaN, Float.NaN)
        axis += spacing.toDouble()
    }
    return points
}
