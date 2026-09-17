package com.lavacrafter.notes.math

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset

internal data class VisibleGraphAxisRange(val start: Float, val end: Float)

internal fun resolveVisibleGraphAxisRange(
    graph: GeoObject.FunctionGraph,
    visibleStart: Float,
    visibleEnd: Float,
    ignoreDomain: Boolean = false,
): VisibleGraphAxisRange? {
    if (!visibleStart.isFinite() || !visibleEnd.isFinite()) {
        return null
    }
    val viewportStart = minOf(visibleStart, visibleEnd).toDouble()
    val viewportEnd = maxOf(visibleStart, visibleEnd).toDouble()
    val domainStart = if (ignoreDomain) viewportStart else graph.domainStart ?: viewportStart
    val domainEnd = if (ignoreDomain) viewportEnd else graph.domainEnd ?: viewportEnd
    if (domainStart.isNaN() || domainEnd.isNaN()) {
        return null
    }
    val start = maxOf(viewportStart, minOf(domainStart, domainEnd))
    val end = minOf(viewportEnd, maxOf(domainStart, domainEnd))
    if (end <= start) {
        return null
    }
    return VisibleGraphAxisRange(start.toFloat(), end.toFloat())
}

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
