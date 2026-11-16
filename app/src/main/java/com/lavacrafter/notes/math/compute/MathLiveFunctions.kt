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
import kotlin.math.*

/** One function graph ([query]) or, P7-B4, one curve ([curve]) to prepare for a view. */
internal data class MathFunctionDemand(val key: MathFunctionGeometryKey, val query: MathGraphQuery?, val curve: MathCurveQuery? = null) {
    init { require((query == null) != (curve == null)) }
    val viewport: RectF get() = if (curve != null) RectF(curve.minX.toFloat(), curve.minY.toFloat(), curve.maxX.toFloat(), curve.maxY.toFloat())
        else if (query == null) RectF() else if (key.orientation == GraphOrientation.Y_OF_X)
        RectF(query.minAxis.toFloat(), query.minValue.toFloat(), query.maxAxis.toFloat(), query.maxValue.toFloat()) else
        RectF(query.minValue.toFloat(), query.minAxis.toFloat(), query.maxValue.toFloat(), query.maxAxis.toFloat())
}

internal fun functionDemands(widgets: List<MathWidget>, visibleDocumentRect: RectF? = null, zoom: Float = 1f): List<MathFunctionDemand> {
    val scale = if (visibleDocumentRect == null) 1f else exp(round(ln(zoom.coerceAtLeast(.001f).toDouble()) * 16) / 16).toFloat()
    return snapshotMathRenderWidgets(widgets.filter { it.isDefined }).flatMap { widget ->
        if (visibleDocumentRect != null && !widget.rendersFunctionOutsideBounds() && !RectF.intersects(widget.documentBounds(), visibleDocumentRect)) emptyList()
        else {
            val viewport = widget.functionRenderViewport(visibleDocumentRect, scale)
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
                        is GeoObject.FunctionGraph -> MathFunctionDemand(widget.functionGeometryKey(shape), widget.functionQuery(shape, 0, viewport, scale))
                        is GeoObject.Curve -> MathFunctionDemand(widget.curveGeometryKey(shape), null, widget.curveQuery(shape, 0, viewport, scale))
                        else -> null
                    }
                }
        }
    }.distinct()
}

/** Host coordinate conversion only; computation never runs here. */
internal fun MathWidget.functionRenderViewport(visible: RectF?, zoom: Float): RectF {
    val content = contentViewportOrDefault()
    if (visible == null || visible.width() <= 0 || visible.height() <= 0) return RectF(content)
    val corners = listOf(Offset(visible.left, visible.top), Offset(visible.right, visible.top),
        Offset(visible.left, visible.bottom), Offset(visible.right, visible.bottom)).mapNotNull(::documentToContent)
    if (corners.size != 4) return RectF(content)
    val rect = RectF(corners.minOf { it.x }, corners.minOf { it.y }, corners.maxOf { it.x }, corners.maxOf { it.y })
    val margin = (48f / (zoom * contentToDocumentScale()).coerceAtLeast(.001f)).coerceIn(.05f, 48f)
    rect.inset(-margin, -margin)
    if (rendersFunctionOutsideBounds()) return rect
    return if (rect.intersect(content)) rect else RectF(content)
}

internal data class MathLiveFunctions(val functions: MathPreparedFunctions, val pending: Boolean, val failed: Boolean) {
    fun message(context: android.content.Context): String = context.getString(when {
        !failed && !pending && functions.unsupportedCurveCount > 0 -> R.string.math_curve_needs_plugin_update
        failed || (!pending && functions.functionCount == 0) -> R.string.math_compute_unavailable
        pending -> R.string.math_calculating
        else -> R.string.math_function_validated
    })
}

@Composable
internal fun rememberMathPreparedFunctions(widgets: List<MathWidget>, viewport: RectF?, zoom: Float,
    active: Boolean = true): MathLiveFunctions {
    val context = LocalContext.current.applicationContext
    val preparer = remember(context) { MathFunctionPreparer(context) }
    val demands = functionDemands(if (active) widgets else emptyList(), viewport, zoom)
    var completed by remember { mutableStateOf<Pair<List<MathFunctionDemand>, MathPreparedFunctions>?>(null) }
    var failed by remember { mutableStateOf<List<MathFunctionDemand>?>(null) }
    LaunchedEffect(demands, preparer) {
        if (demands.isEmpty()) { completed = demands to MathPreparedFunctions.Empty; failed = null; return@LaunchedEffect }
        delay(120)
        try {
            val functions = preparer.prepareDemands(demands)
            currentCoroutineContext().ensureActive()
            completed = demands to functions
            failed = null
        } catch (cancel: CancellationException) { throw cancel
        } catch (_: Exception) { failed = demands }
    }
    return MathLiveFunctions(if (active) completed?.second ?: MathPreparedFunctions.Empty else MathPreparedFunctions.Empty,
        demands.isNotEmpty() && completed?.first != demands, failed == demands)
}
