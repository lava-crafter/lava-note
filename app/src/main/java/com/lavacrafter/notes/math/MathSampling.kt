package com.lavacrafter.notes.math

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.roundToInt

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

internal const val MAX_FUNCTION_SAMPLE_POINTS = 16_384
private const val GRAPH_SAMPLE_SPACING_SCREEN_PX = 2f
private const val GRAPH_VIEWPORT_EXPANSION_SCREEN_PX = 24f
private const val GRAPH_ZOOM_BUCKETS_PER_E_FOLD = 16f
private const val FUNCTION_POLYLINE_CACHE_SIZE = 96

internal data class FunctionGraphSampleKey(
    val expression: String,
    val variableName: String,
    val orientation: GraphOrientation,
    val domainStartBits: Long?,
    val domainEndBits: Long?,
    val sampleSpacingBits: Int,
    val zoomBucket: Int,
    val viewportLeftBits: Int,
    val viewportTopBits: Int,
    val viewportRightBits: Int,
    val viewportBottomBits: Int,
    val ignoreDomain: Boolean,
)

/** Immutable sampled geometry shared by drawing and function hit-testing. */
internal data class FunctionGraphPolyline(
    val key: FunctionGraphSampleKey,
    val points: List<Offset>,
)

private object FunctionGraphPolylineCache {
    private val lock = Any()
    private val entries = object : LinkedHashMap<FunctionGraphSampleKey, FunctionGraphPolyline>(32, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<FunctionGraphSampleKey, FunctionGraphPolyline>,
        ): Boolean = size > FUNCTION_POLYLINE_CACHE_SIZE
    }

    fun get(key: FunctionGraphSampleKey): FunctionGraphPolyline? = synchronized(lock) { entries[key] }

    fun putIfAbsent(polyline: FunctionGraphPolyline): FunctionGraphPolyline = synchronized(lock) {
        entries[polyline.key] ?: polyline.also { entries[polyline.key] = it }
    }
}

/**
 * Samples a graph through one bounded, viewport-aware implementation. NaN points are immutable
 * segment separators, so drawing and hit-testing agree about discontinuities.
 */
internal fun sampleFunctionGraphPolyline(
    graph: GeoObject.FunctionGraph,
    viewport: RectF,
    zoom: Float = 1f,
    ignoreDomain: Boolean = false,
): FunctionGraphPolyline {
    val safeZoom = zoom.coerceAtLeast(0.001f)
    val zoomBucket = (ln(safeZoom.toDouble()) * GRAPH_ZOOM_BUCKETS_PER_E_FOLD).roundToInt()
    val quantizedZoom = exp(zoomBucket / GRAPH_ZOOM_BUCKETS_PER_E_FOLD.toDouble()).toFloat()
        .coerceAtLeast(0.001f)
    val samplingViewport = quantizedGraphViewport(viewport, quantizedZoom)
    val key = FunctionGraphSampleKey(
        expression = graph.expression,
        variableName = graph.variableName,
        orientation = graph.orientation,
        domainStartBits = graph.domainStart?.toBits(),
        domainEndBits = graph.domainEnd?.toBits(),
        sampleSpacingBits = graph.sampleSpacingPx.toBits(),
        zoomBucket = zoomBucket,
        viewportLeftBits = samplingViewport.left.toBits(),
        viewportTopBits = samplingViewport.top.toBits(),
        viewportRightBits = samplingViewport.right.toBits(),
        viewportBottomBits = samplingViewport.bottom.toBits(),
        ignoreDomain = ignoreDomain,
    )
    FunctionGraphPolylineCache.get(key)?.let { return it }

    val expression = buildExpression(
        normalizeMathExpression(graph.expression, graph.variableName),
        graph.variableName,
    ) ?: return FunctionGraphPolylineCache.putIfAbsent(FunctionGraphPolyline(key, emptyList()))
    val independentViewportStart = when (graph.orientation) {
        GraphOrientation.Y_OF_X -> samplingViewport.left
        GraphOrientation.X_OF_Y -> samplingViewport.top
    }
    val independentViewportEnd = when (graph.orientation) {
        GraphOrientation.Y_OF_X -> samplingViewport.right
        GraphOrientation.X_OF_Y -> samplingViewport.bottom
    }
    val expansion = GRAPH_VIEWPORT_EXPANSION_SCREEN_PX / quantizedZoom
    val expandedStart = independentViewportStart - expansion
    val expandedEnd = independentViewportEnd + expansion
    val axisRange = resolveVisibleGraphAxisRange(graph, expandedStart, expandedEnd, ignoreDomain)
    if (axisRange == null) {
        return FunctionGraphPolylineCache.putIfAbsent(FunctionGraphPolyline(key, emptyList()))
    }
    val start = axisRange.start.toDouble()
    val end = axisRange.end.toDouble()

    val requestedSpacing = (min(graph.sampleSpacingPx, GRAPH_SAMPLE_SPACING_SCREEN_PX) / quantizedZoom)
        .coerceIn(0.001f, 24f)
        .toDouble()
    val intervalCount = ceil((end - start) / requestedSpacing)
        .toLong()
        .coerceIn(1L, (MAX_FUNCTION_SAMPLE_POINTS - 1).toLong())
        .toInt()
    val spacing = (end - start) / intervalCount
    val dependentMin = when (graph.orientation) {
        GraphOrientation.Y_OF_X -> samplingViewport.top
        GraphOrientation.X_OF_Y -> samplingViewport.left
    }
    val dependentMax = when (graph.orientation) {
        GraphOrientation.Y_OF_X -> samplingViewport.bottom
        GraphOrientation.X_OF_Y -> samplingViewport.right
    }
    val dependentSpan = (dependentMax - dependentMin).coerceAtLeast(1f)
    val dependentMargin = dependentSpan * 0.35f
    val jumpThreshold = dependentSpan * 1.5f
    val separator = Offset(Float.NaN, Float.NaN)
    val points = ArrayList<Offset>(intervalCount + 1)
    var previousDependent: Float? = null
    repeat(intervalCount + 1) { index ->
        val axis = if (index == intervalCount) end else start + spacing * index
        val dependent = evaluateExpression(expression, graph.variableName, axis)?.toFloat()
            ?.takeIf { it.isFinite() && it >= dependentMin - dependentMargin && it <= dependentMax + dependentMargin }
        if (dependent == null) {
            if (points.isNotEmpty() && points.last().isFinitePoint()) points += separator
            previousDependent = null
        } else {
            if (previousDependent?.let { kotlin.math.abs(dependent - it) > jumpThreshold } == true &&
                points.isNotEmpty() && points.last().isFinitePoint()
            ) {
                points += separator
            }
            points += when (graph.orientation) {
                GraphOrientation.Y_OF_X -> Offset(axis.toFloat(), dependent)
                GraphOrientation.X_OF_Y -> Offset(dependent, axis.toFloat())
            }
            previousDependent = dependent
        }
    }
    while (points.lastOrNull()?.isFinitePoint() == false) points.removeAt(points.lastIndex)
    return FunctionGraphPolylineCache.putIfAbsent(FunctionGraphPolyline(key, points.toList()))
}

/** Samples graph coordinates without coupling callers to Android Canvas. */
fun sampleFunctionGraph(graph: GeoObject.FunctionGraph, viewport: RectF, zoom: Float = 1f): List<Offset> =
    sampleFunctionGraphPolyline(graph, viewport, zoom).points

private fun quantizedGraphViewport(viewport: RectF, quantizedZoom: Float): RectF {
    val quantum = (32f / quantizedZoom).coerceIn(0.05f, 128f)
    return RectF(
        floor(viewport.left / quantum) * quantum,
        floor(viewport.top / quantum) * quantum,
        ceil(viewport.right / quantum) * quantum,
        ceil(viewport.bottom / quantum) * quantum,
    )
}

private fun Offset.isFinitePoint(): Boolean = x.isFinite() && y.isFinite()
