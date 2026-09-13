package com.lavacrafter.notes.canvas.viewport

import kotlin.math.min

internal enum class ViewportEdge {
    Top,
    Bottom,
}

internal data class VerticalDragBoundaryResult(
    val resolvedDocumentY: Double,
    val overscrollDistancePx: Float,
    val pullDistancePx: Float,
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
            return VerticalDragBoundaryResult(strictDocumentY, 0f, 0f, null)
        }
        val edge = if (proposedDocumentY < strictDocumentY) ViewportEdge.Top else ViewportEdge.Bottom
        val pullDistancePx = kotlin.math.abs((proposedDocumentY - strictDocumentY) * safeScale).toFloat()
        if (pullDistancePx <= 0f) {
            return VerticalDragBoundaryResult(strictDocumentY, 0f, 0f, null)
        }
        val dampedOverscrollPx = damp(pullDistancePx, maximumOverscrollPx)
        val resolvedDocumentY = when (edge) {
            ViewportEdge.Top -> strictDocumentY - dampedOverscrollPx / safeScale
            ViewportEdge.Bottom -> strictDocumentY + dampedOverscrollPx / safeScale
        }
        return VerticalDragBoundaryResult(resolvedDocumentY, dampedOverscrollPx, pullDistancePx, edge)
    }

    /** Restores the portion of a direct drag hidden by visual edge resistance. */
    fun undampedProposedDocumentY(
        visualProposedDocumentY: Double,
        previousResult: VerticalDragBoundaryResult?,
        scale: Float,
    ): Double {
        val previous = previousResult ?: return visualProposedDocumentY
        val safeScale = scale.coerceAtLeast(0.001f).toDouble()
        val hiddenPullDocumentY =
            (previous.pullDistancePx - previous.overscrollDistancePx).coerceAtLeast(0f) / safeScale
        return when (previous.edge) {
            ViewportEdge.Top -> visualProposedDocumentY - hiddenPullDocumentY
            ViewportEdge.Bottom -> visualProposedDocumentY + hiddenPullDocumentY
            null -> visualProposedDocumentY
        }
    }

    private fun damp(rawOverscrollPx: Float, maximumOverscrollPx: Float): Float {
        return maximumOverscrollPx * rawOverscrollPx / (maximumOverscrollPx + rawOverscrollPx)
    }
}

internal data class BottomEdgePullRelease(
    val pullDistancePx: Float,
    val overscrollDistancePx: Float,
    val releaseVelocityPxPerSecond: Float,
    val gestureDurationMs: Long,
    val wasDirectTouch: Boolean,
)

internal fun interface BottomEdgePullReleaseListener {
    /** Returns true when the caller consumes the release instead of requesting spring-back. */
    fun onBottomEdgePullReleased(metrics: BottomEdgePullRelease): Boolean
}

internal object BottomEdgePageCreationPolicy {
    fun progress(pullDistancePx: Float, requiredPullDistancePx: Float): Float {
        if (!pullDistancePx.isFinite() || !requiredPullDistancePx.isFinite() || requiredPullDistancePx <= 0f) {
            return 0f
        }
        return (pullDistancePx / requiredPullDistancePx).coerceIn(0f, 1f)
    }

    fun shouldCreatePage(release: BottomEdgePullRelease, requiredPullDistancePx: Float): Boolean {
        return release.wasDirectTouch && progress(release.pullDistancePx, requiredPullDistancePx) >= 1f
    }
}
