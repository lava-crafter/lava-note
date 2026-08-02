package com.lavacrafter.notes.canvas.viewport

import kotlin.math.min

internal enum class ViewportEdge {
    Top,
    Bottom,
}

internal data class VerticalDragBoundaryResult(
    val resolvedDocumentY: Double,
    val overscrollDistancePx: Float,
    val edge: ViewportEdge?,
)

internal data class VerticalViewportBoundaryConfiguration(
    val maximumOverscrollPx: Float,
    val viewportFractionLimit: Float = 0.08f,
)

internal object VerticalViewportBoundaryPolicy {
    fun resolveDirectDrag(
        proposedDocumentY: Double,
        strictDocumentY: Double,
        scale: Float,
        viewportHeightPx: Float,
        configuration: VerticalViewportBoundaryConfiguration,
    ): VerticalDragBoundaryResult {
        val safeScale = scale.coerceAtLeast(0.001f).toDouble()
        val maximumOverscrollPx = min(
            configuration.maximumOverscrollPx.coerceAtLeast(0f),
            (viewportHeightPx.coerceAtLeast(0f) * configuration.viewportFractionLimit).coerceAtLeast(0f),
        )
        if (proposedDocumentY == strictDocumentY || maximumOverscrollPx <= 0f) {
            return VerticalDragBoundaryResult(strictDocumentY, 0f, null)
        }
        val edge = if (proposedDocumentY < strictDocumentY) ViewportEdge.Top else ViewportEdge.Bottom
        val rawOverscrollPx = kotlin.math.abs((proposedDocumentY - strictDocumentY) * safeScale).toFloat()
        val dampedOverscrollPx = damp(rawOverscrollPx, maximumOverscrollPx)
        val resolvedDocumentY = when (edge) {
            ViewportEdge.Top -> strictDocumentY - dampedOverscrollPx / safeScale
            ViewportEdge.Bottom -> strictDocumentY + dampedOverscrollPx / safeScale
        }
        return VerticalDragBoundaryResult(resolvedDocumentY, dampedOverscrollPx, edge)
    }

    private fun damp(rawOverscrollPx: Float, maximumOverscrollPx: Float): Float {
        return maximumOverscrollPx * rawOverscrollPx / (maximumOverscrollPx + rawOverscrollPx)
    }
}

/** Future page-creation signal. The phase 3 production callback is intentionally a no-op. */
internal data class BottomEdgePullRelease(
    val overscrollDistancePx: Float,
    val releaseVelocityPxPerSecond: Float,
    val gestureDurationMs: Long,
    val wasDirectTouch: Boolean,
)

internal fun interface BottomEdgePullReleaseListener {
    fun onBottomEdgePullReleased(metrics: BottomEdgePullRelease)
}
