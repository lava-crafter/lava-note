package com.lavacrafter.notes.ink

/** One of the two source-resolution bands retained while a stable viewport is zoomed out. */
internal enum class HistoryZoomOutCoverageBand {
    Near,
    Primary,
}

internal data class HistoryZoomOutCoverageBandPlan(
    val band: HistoryZoomOutCoverageBand,
    val upperLiveScaleRatio: Float,
    val lowerLiveScaleRatio: Float,
    val sourceScaleBucket: Float,
    val innerDocumentRect: HistoryPrefetchRect,
    val outerDocumentRect: HistoryPrefetchRect,
)

internal data class HistoryZoomOutCoverageReadiness(
    val currentVisibleExactReady: Boolean,
    val nearRequiredCount: Int,
    val nearReadyCount: Int,
    val primaryRequiredCount: Int,
    val primaryReadyCount: Int,
    val blockedByCacheAdmission: Boolean,
) {
    val nearReady: Boolean
        get() = currentVisibleExactReady && nearReadyCount == nearRequiredCount

    val primaryReady: Boolean
        get() = nearReady && primaryReadyCount == primaryRequiredCount

    val guaranteedMinimumLiveScaleRatio: Float
        get() = when {
            primaryReady -> HistoryZoomOutCoveragePolicy.PRIMARY_LOWER_LIVE_SCALE_RATIO
            nearReady -> HistoryZoomOutCoveragePolicy.NEAR_LOWER_LIVE_SCALE_RATIO
            else -> 1f
        }
}

/** Pure geometry and source-density policy for zoom-out history coverage. */
internal object HistoryZoomOutCoveragePolicy {
    const val NEAR_LOWER_LIVE_SCALE_RATIO = 0.75f
    const val PRIMARY_LOWER_LIVE_SCALE_RATIO = 0.5f

    private const val VISIBLE_SOURCE_DENSITY = 0.85f
    private val displayQualityPolicy = HistoryTileDisplayQualityPolicy()

    fun buildPlan(
        stableScaleBucket: Float,
        viewport: HistoryPrefetchRect,
        documentBounds: HistoryPrefetchRect,
        bucketScale: (Float) -> Float,
    ): List<HistoryZoomOutCoverageBandPlan> {
        require(stableScaleBucket.isFinite() && stableScaleBucket > 0f) {
            "stableScaleBucket must be finite and greater than zero"
        }
        validateRect(viewport, "viewport")
        validateRect(documentBounds, "documentBounds")
        val innerViewport = clampToBounds(viewport, documentBounds)
        val nearOuter = focusIndependentEnvelope(
            viewport = innerViewport,
            documentBounds = documentBounds,
            targetLiveScaleRatio = NEAR_LOWER_LIVE_SCALE_RATIO,
        )
        val primaryOuter = focusIndependentEnvelope(
            viewport = innerViewport,
            documentBounds = documentBounds,
            targetLiveScaleRatio = PRIMARY_LOWER_LIVE_SCALE_RATIO,
        )

        return listOf(
            HistoryZoomOutCoverageBandPlan(
                band = HistoryZoomOutCoverageBand.Near,
                upperLiveScaleRatio = 1f,
                lowerLiveScaleRatio = NEAR_LOWER_LIVE_SCALE_RATIO,
                sourceScaleBucket = quantizeSourceScale(
                    liveScale = stableScaleBucket,
                    bucketScale = bucketScale,
                ),
                innerDocumentRect = innerViewport,
                outerDocumentRect = nearOuter,
            ),
            HistoryZoomOutCoverageBandPlan(
                band = HistoryZoomOutCoverageBand.Primary,
                upperLiveScaleRatio = NEAR_LOWER_LIVE_SCALE_RATIO,
                lowerLiveScaleRatio = PRIMARY_LOWER_LIVE_SCALE_RATIO,
                sourceScaleBucket = quantizeSourceScale(
                    liveScale = stableScaleBucket * NEAR_LOWER_LIVE_SCALE_RATIO,
                    bucketScale = bucketScale,
                ),
                innerDocumentRect = nearOuter,
                outerDocumentRect = primaryOuter,
            ),
        )
    }

    internal fun focusIndependentEnvelope(
        viewport: HistoryPrefetchRect,
        documentBounds: HistoryPrefetchRect,
        targetLiveScaleRatio: Float,
    ): HistoryPrefetchRect {
        require(targetLiveScaleRatio.isFinite() && targetLiveScaleRatio > 0f && targetLiveScaleRatio <= 1f) {
            "targetLiveScaleRatio must be finite and in (0, 1]"
        }
        validateRect(viewport, "viewport")
        validateRect(documentBounds, "documentBounds")

        val clippedViewport = clampToBounds(viewport, documentBounds)
        val expandX = clippedViewport.width * (1f / targetLiveScaleRatio - 1f)
        val expandY = clippedViewport.height * (1f / targetLiveScaleRatio - 1f)
        return HistoryPrefetchRect(
            left = (clippedViewport.left - expandX).coerceIn(documentBounds.left, documentBounds.right),
            top = (clippedViewport.top - expandY).coerceIn(documentBounds.top, documentBounds.bottom),
            right = (clippedViewport.right + expandX).coerceIn(documentBounds.left, documentBounds.right),
            bottom = (clippedViewport.bottom + expandY).coerceIn(documentBounds.top, documentBounds.bottom),
        )
    }

    private fun quantizeSourceScale(
        liveScale: Float,
        bucketScale: (Float) -> Float,
    ): Float {
        val result = displayQualityPolicy.quantizeVisibleScaleBucket(
            liveViewportScale = liveScale,
            targetEffectiveDensity = VISIBLE_SOURCE_DENSITY,
            bucketScale = bucketScale,
        )
        require(result != null && result.isFinite() && result > 0f) {
            "bucketScale cannot provide a visible-density-qualified source bucket"
        }
        return result
    }

    private fun clampToBounds(
        rect: HistoryPrefetchRect,
        bounds: HistoryPrefetchRect,
    ): HistoryPrefetchRect = HistoryPrefetchRect(
        left = rect.left.coerceIn(bounds.left, bounds.right),
        top = rect.top.coerceIn(bounds.top, bounds.bottom),
        right = rect.right.coerceIn(bounds.left, bounds.right),
        bottom = rect.bottom.coerceIn(bounds.top, bounds.bottom),
    )

    private fun validateRect(rect: HistoryPrefetchRect, name: String) {
        require(
            rect.left.isFinite() && rect.top.isFinite() &&
                rect.right.isFinite() && rect.bottom.isFinite() &&
                rect.right >= rect.left && rect.bottom >= rect.top,
        ) { "$name must be finite and have non-negative width and height" }
    }
}
