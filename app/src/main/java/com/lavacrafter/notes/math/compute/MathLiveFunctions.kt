// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.compute

import android.graphics.RectF
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import com.lavacrafter.notes.R
import com.lavacrafter.notes.math.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.*

/** One function graph ([query]) or, P7-B4, one curve ([curve]) to prepare for a view. */
internal data class MathFunctionDemand(val key: MathFunctionGeometryKey, val query: MathGraphQuery?, val curve: MathCurveQuery? = null,
    /** P8-4: the sample spacing the view asks for (content units) before the grid rounds it to a power of two. */
    val spacing: Double = Double.NaN) {
    init { require((query == null) != (curve == null)) }
    val viewport: RectF get() = if (curve != null) RectF(curve.minX.toFloat(), curve.minY.toFloat(), curve.maxX.toFloat(), curve.maxY.toFloat())
        else if (query == null) RectF() else if (key.orientation == GraphOrientation.Y_OF_X)
        RectF(query.minAxis.toFloat(), query.minValue.toFloat(), query.maxAxis.toFloat(), query.maxValue.toFloat()) else
        RectF(query.minValue.toFloat(), query.minAxis.toFloat(), query.maxValue.toFloat(), query.maxAxis.toFloat())
}

/**
 * The functions and curves of [widgets] to prepare for a view of [visibleDocumentRect] at [zoom]. The
 * prepared area extends [margin] of the view's size beyond each edge (in screen terms, at any zoom), so
 * a pan within it needs no new geometry.
 */
internal fun functionDemands(widgets: List<MathWidget>, visibleDocumentRect: RectF? = null, zoom: Float = 1f,
    margin: Float = LIVE_FUNCTION_MARGIN): List<MathFunctionDemand> {
    val scale = if (visibleDocumentRect == null) 1f else exp(round(ln(zoom.coerceAtLeast(.001f).toDouble()) * 16) / 16).toFloat()
    return snapshotMathRenderWidgets(widgets.filter { it.isDefined }).flatMap { widget ->
        if (visibleDocumentRect != null && !widget.rendersFunctionOutsideBounds() && !RectF.intersects(widget.documentBounds(), visibleDocumentRect)) emptyList()
        else {
            val viewport = widget.functionRenderViewport(visibleDocumentRect, scale, margin)
            if (visibleDocumentRect != null) {
                val quantum = (32f / (scale * widget.contentToDocumentScale()).coerceAtLeast(.001f)).coerceIn(.05f, 128f)
                viewport.set(floor(viewport.left / quantum) * quantum, floor(viewport.top / quantum) * quantum,
                    ceil(viewport.right / quantum) * quantum, ceil(viewport.bottom / quantum) * quantum)
            }
            viewport.set(viewport.left.coerceIn(-1e8f, 1e8f), viewport.top.coerceIn(-1e8f, 1e8f),
                viewport.right.coerceIn(-1e8f, 1e8f), viewport.bottom.coerceIn(-1e8f, 1e8f))
            if (viewport.width() <= 0 || viewport.height() <= 0) emptyList() else
                widget.geoObjects.mapNotNull { shape ->
                    when (shape) {
                        is GeoObject.FunctionGraph -> MathFunctionDemand(widget.functionGeometryKey(shape), widget.functionQuery(shape, 0, viewport, scale),
                            spacing = widget.sampleSpacing(shape, scale))
                        is GeoObject.Curve -> MathFunctionDemand(widget.curveGeometryKey(shape), null, widget.curveQuery(shape, 0, viewport, scale))
                        else -> null
                    }
                }
        }
    }.distinct()
}

/** The first pause before a failed preparation is tried again; each further failure doubles it, up to the max. */
internal const val LIVE_FUNCTION_RETRY_MILLIS = 2_000L
internal const val LIVE_FUNCTION_RETRY_MAX_MILLIS = 60_000L

/** Half the view beyond each edge: a pan of half a screen keeps the prepared geometry. */
internal const val LIVE_FUNCTION_MARGIN = .5f

/** Host coordinate conversion only; computation never runs here. */
internal fun MathWidget.functionRenderViewport(visible: RectF?, zoom: Float, margin: Float = LIVE_FUNCTION_MARGIN): RectF {
    val content = contentViewportOrDefault()
    if (visible == null || visible.width() <= 0 || visible.height() <= 0) return RectF(content)
    val corners = listOf(Offset(visible.left, visible.top), Offset(visible.right, visible.top),
        Offset(visible.left, visible.bottom), Offset(visible.right, visible.bottom)).mapNotNull(::documentToContent)
    if (corners.size != 4) return RectF(content)
    val rect = RectF(corners.minOf { it.x }, corners.minOf { it.y }, corners.maxOf { it.x }, corners.maxOf { it.y })
    // At least 48 screen pixels; the margin follows the view's size, so it is the same on screen at any zoom.
    val minimum = 48f / (zoom * contentToDocumentScale()).coerceAtLeast(.001f)
    rect.inset(-max(minimum, rect.width() * margin), -max(minimum, rect.height() * margin))
    if (rendersFunctionOutsideBounds()) return rect
    return if (rect.intersect(content)) rect else RectF(content)
}

/**
 * [pending]: geometry for the current view is being prepared. [stale]: some shown function's geometry is
 * not for its current definition (or preparing failed), so functions are drawn faded; geometry that is
 * only for another part of the plane is drawn as it is.
 */
internal data class MathLiveFunctions(val functions: MathPreparedFunctions, val pending: Boolean, val failed: Boolean, val stale: Boolean = pending || failed) {
    fun message(context: android.content.Context): String = context.getString(when {
        !failed && !pending && functions.unsupportedCurveCount > 0 -> R.string.math_curve_needs_plugin_update
        failed || (!pending && functions.functionCount == 0) -> R.string.math_compute_unavailable
        pending -> R.string.math_calculating
        else -> R.string.math_function_validated
    })
}

/**
 * The prepared [previous] demands still serve a view needing [visible] (the demands with no margin):
 * the same functions in the same order, each prepared area containing the visible one, sampled at
 * about the same density (within [ZOOM_TOLERANCE]).
 */
internal fun List<MathFunctionDemand>.covers(visible: List<MathFunctionDemand>): Boolean {
    if (size != visible.size) return false
    return zip(visible).all { (prepared, needed) ->
        prepared.key == needed.key && prepared.viewport.contains(needed.viewport) && when {
            prepared.query != null && needed.query != null -> {
                val a = prepared.query; val b = needed.query
                a.copy(minAxis = 0.0, maxAxis = 0.0, minValue = 0.0, maxValue = 0.0, sampleCount = 2) ==
                    b.copy(minAxis = 0.0, maxAxis = 0.0, minValue = 0.0, maxValue = 0.0, sampleCount = 2) &&
                    if (needed.spacing.isNaN()) similar((a.sampleCount - 1) / (a.maxAxis - a.minAxis), (b.sampleCount - 1) / (b.maxAxis - b.minAxis))
                    // The prepared grid's step against the spacing the view asks for: kept unless it is too coarse
                    // or much finer than needed, so a zoom across a power of two does not re-sample at once.
                    else ((a.maxAxis - a.minAxis) / (a.sampleCount - 1) / needed.spacing).let { ratio -> ratio in 1 / GRID_TOLERANCE..GRID_TOLERANCE }
            }
            prepared.curve != null && needed.curve != null -> {
                val a = prepared.curve; val b = needed.curve
                a.input == b.input && a.parameterMin == b.parameterMin && a.parameterMax == b.parameterMax &&
                    similar(a.unitsPerPixelX, b.unitsPerPixelX) && similar(a.unitsPerPixelY, b.unitsPerPixelY)
            }
            else -> false
        }
    }
}

private const val ZOOM_TOLERANCE = 1.3
/** A grid step is within √2 of the asked spacing when prepared; it serves until 20% beyond that. */
private val GRID_TOLERANCE = kotlin.math.sqrt(2.0) * 1.2
private fun similar(a: Double, b: Double) = a > 0 && b > 0 && a / b in (1 / ZOOM_TOLERANCE)..ZOOM_TOLERANCE

@Composable
internal fun rememberMathPreparedFunctions(widgets: List<MathWidget>, viewport: RectF?, zoom: Float,
    active: Boolean = true): MathLiveFunctions {
    val context = LocalContext.current.applicationContext
    val preparer = remember(context) { MathFunctionPreparer(context) }
    val shown = if (active) widgets else emptyList()
    var completed by remember { mutableStateOf<Pair<List<MathFunctionDemand>, MathPreparedFunctions>?>(null) }
    var failed by remember { mutableStateOf<List<MathFunctionDemand>?>(null) }
    val wanted = functionDemands(shown, viewport, zoom)
    // What the view needs (no margin): prepared geometry covering it is kept while panning within the
    // prepared margin or zooming a little.
    val visible = if (viewport == null) null else functionDemands(shown, viewport, zoom, margin = 0f)
    val demands = completed?.first?.takeIf { visible != null && it.covers(visible) } ?: wanted
    // P8-4: the flow sees what the view wants and needs, never the reused demands. Fed with those, two
    // earlier preparations that both covered the view were prepared in turn forever (each finishing made
    // the other the conflated next one), so a still page re-sampled its functions several times a second.
    // A preparation that failed (wholly, or for some functions: a timeout, a dead binding, no plugin yet)
    // is tried again after a growing pause. Without it a still page kept the failure until the view moved.
    var retryTick by remember { mutableIntStateOf(0) }
    var consecutiveFailures by remember { mutableIntStateOf(0) }
    LaunchedEffect(consecutiveFailures) {
        if (consecutiveFailures == 0) return@LaunchedEffect
        delay((LIVE_FUNCTION_RETRY_MILLIS shl (consecutiveFailures - 1).coerceAtMost(5)).coerceAtMost(LIVE_FUNCTION_RETRY_MAX_MILLIS))
        retryTick++
    }
    val latest = rememberUpdatedState(Triple(wanted, visible, retryTick))
    LaunchedEffect(preparer) {
        var handledTick = 0
        // Conflated rather than restarted: during a long pan or pinch each preparation finishes and the
        // next one is for the view at that time, so geometry keeps up instead of waiting for the gesture to end.
        snapshotFlow { latest.value }.distinctUntilChanged().conflate().collect { (next, needed, tick) ->
            val retry = tick != handledTick
            handledTick = tick
            if (next.isEmpty()) { completed = next to MathPreparedFunctions.Empty; failed = null; consecutiveFailures = 0; return@collect }
            val done = completed?.first
            val doneHasFailures = failed != null || (completed?.second?.failedCount ?: 0) > 0
            if (!(retry && doneHasFailures) && (done == next || (done != null && needed != null && done.covers(needed)))) return@collect
            delay(40)
            try {
                val functions = preparer.prepareDemands(next, isolateFailures = true)
                currentCoroutineContext().ensureActive()
                completed = next to functions
                // A function the plugin could not prepare is left undrawn with its own message; the others are current.
                failed = null
                consecutiveFailures = if (functions.failedCount > 0) consecutiveFailures + 1 else 0
            } catch (cancel: CancellationException) { throw cancel
            } catch (_: Exception) { failed = next; consecutiveFailures++ }
        }
    }
    val prepared = if (active) completed?.second ?: MathPreparedFunctions.Empty else MathPreparedFunctions.Empty
    val pending = demands.isNotEmpty() && completed?.first != demands
    val wholeFailure = failed == demands
    // A function the plugin could not prepare is reported, but only a failure of the whole preparation fades the others.
    val isFailed = wholeFailure || (completed?.first == demands && (prepared.failedCount > 0 || prepared.unsupportedFunctionCount > 0))
    // Faded only when a function's current definition has no geometry yet (or preparing failed).
    val definitionsChanged = demands.any { demand -> completed?.first?.none { it.key == demand.key } != false }
    return MathLiveFunctions(prepared, pending, isFailed, stale = wholeFailure || (pending && definitionsChanged))
}
