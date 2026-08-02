package com.lavacrafter.notes.ink

/** Direction of a live zoom relative to the last settled history scale. */
enum class HistoryZoomDirection {
    ZoomIn,
    ZoomOut,
    NotZooming,
}

/** The ordered sources that may provide pixels for a visible history tile. */
internal enum class HistoryTileDisplayCandidate {
    ExactCurrent,
    ReusableCoverage,
    Fallback,
    ZoomGapRecovery,
    None,
}

/** Pure policy for identifying the only zoom direction that can expose new document area. */
internal object HistoryZoomGapPolicy {
    private const val SCALE_EPSILON = 0.0001f

    fun direction(
        liveViewportScale: Float,
        settledHistoryScale: Float,
    ): HistoryZoomDirection {
        if (!liveViewportScale.isFinite() || liveViewportScale <= 0f ||
            !settledHistoryScale.isFinite() || settledHistoryScale <= 0f
        ) {
            return HistoryZoomDirection.NotZooming
        }
        return when {
            liveViewportScale + SCALE_EPSILON < settledHistoryScale -> HistoryZoomDirection.ZoomOut
            liveViewportScale > settledHistoryScale + SCALE_EPSILON -> HistoryZoomDirection.ZoomIn
            else -> HistoryZoomDirection.NotZooming
        }
    }

    fun direction(state: InkHistoryRenderState): HistoryZoomDirection = direction(
        liveViewportScale = state.viewportTransform.safeScale,
        settledHistoryScale = state.historySettledScale(),
    )

    fun isZoomOutGap(state: InkHistoryRenderState): Boolean =
        state.viewportInteraction == HistoryViewportInteraction.Zoom &&
            direction(state) == HistoryZoomDirection.ZoomOut

    /**
     * Selects a display source without allowing a recovery render to displace any safe cached
     * source. The booleans describe already-verified, current-revision candidates.
     */
    fun selectCandidate(
        hasExactCurrentSnapshot: Boolean,
        hasReusableCoverage: Boolean,
        hasFallback: Boolean,
        allowZoomGapRecovery: Boolean,
    ): HistoryTileDisplayCandidate = when {
        hasExactCurrentSnapshot -> HistoryTileDisplayCandidate.ExactCurrent
        hasReusableCoverage -> HistoryTileDisplayCandidate.ReusableCoverage
        hasFallback -> HistoryTileDisplayCandidate.Fallback
        allowZoomGapRecovery -> HistoryTileDisplayCandidate.ZoomGapRecovery
        else -> HistoryTileDisplayCandidate.None
    }
}

internal fun InkHistoryRenderState.historySettledScale(): Float {
    return historyCoverageAnchorScale
        .takeIf { it.isFinite() && it > 0f }
        ?: stableRenderScale.takeIf { it.isFinite() && it > 0f }
        ?: renderScaleBucket?.takeIf { it.isFinite() && it > 0f }
        ?: viewportTransform.safeScale
}

internal val HistoryZoomDirection.diagnosticName: String
    get() = when (this) {
        HistoryZoomDirection.ZoomIn -> "zoomIn"
        HistoryZoomDirection.ZoomOut -> "zoomOut"
        HistoryZoomDirection.NotZooming -> "none"
    }
