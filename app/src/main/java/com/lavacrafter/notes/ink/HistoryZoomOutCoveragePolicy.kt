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

internal data class HistoryZoomOutCoverageLevelPlan(
    val levelIndex: Int,
    val upperLiveScaleRatio: Float,
    val lowerLiveScaleRatio: Float,
    val sourceScaleBucket: Float,
    val innerDocumentRect: HistoryPrefetchRect,
    val outerDocumentRect: HistoryPrefetchRect,
)

internal data class HistoryZoomOutMinimumOverviewPlan(
    val minimumLiveScaleRatio: Float,
    val sourceScaleBucket: Float,
    val documentRect: HistoryPrefetchRect,
)

internal data class HistoryZoomOutCoveragePlanGeometry(
    val stableViewportScale: Float,
    val minimumReachableViewportScale: Float,
    val minimumLiveScaleRatio: Float,
    val levels: List<HistoryZoomOutCoverageLevelPlan>,
    val minimumOverview: HistoryZoomOutMinimumOverviewPlan?,
)

internal data class HistoryZoomOutCoverageLevelReadiness(
    val levelIndex: Int,
    val lowerLiveScaleRatio: Float,
    val requiredCount: Int,
    val readyCount: Int,
)

internal data class HistoryZoomOutCoverageReadiness(
    val currentVisibleExactReady: Boolean,
    val nearRequiredCount: Int,
    val nearReadyCount: Int,
    val primaryRequiredCount: Int,
    val primaryReadyCount: Int,
    val blockedByCacheAdmission: Boolean,
    val minimumLiveScaleRatio: Float = HistoryZoomOutCoveragePolicy.PRIMARY_LOWER_LIVE_SCALE_RATIO,
    val minimumOverviewRequiredCount: Int = 0,
    val minimumOverviewReadyCount: Int = 0,
    val levels: List<HistoryZoomOutCoverageLevelReadiness> = emptyList(),
    val suppressedByEnvironment: Boolean = false,
) {
    val nearReady: Boolean
        get() = currentVisibleExactReady && nearReadyCount == nearRequiredCount

    val primaryReady: Boolean
        get() = nearReady && primaryReadyCount == primaryRequiredCount

    val guaranteedMinimumLiveScaleRatio: Float
        get() = if (levels.isNotEmpty()) {
            if (currentVisibleExactReady) continuousGuaranteedMinimumLiveScaleRatio else 1f
        } else {
            when {
                primaryReady -> minimumLiveScaleRatio
                nearReady -> HistoryZoomOutCoveragePolicy.NEAR_LOWER_LIVE_SCALE_RATIO
                else -> 1f
            }
        }

    val minimumOverviewReady: Boolean
        get() = minimumOverviewReadyCount == minimumOverviewRequiredCount

    val continuousGuaranteedMinimumLiveScaleRatio: Float
        get() = if (!currentVisibleExactReady) {
            1f
        } else {
            levels.takeWhile { it.readyCount == it.requiredCount }
                .lastOrNull()?.lowerLiveScaleRatio ?: 1f
        }

    val allProgressiveLevelsReady: Boolean
        get() = levels.drop(1).all { it.readyCount == it.requiredCount }

    val coreReady: Boolean
        get() = currentVisibleExactReady && nearReady && minimumOverviewReady
}

/** Pure geometry and source-density policy for zoom-out history coverage. */
internal object HistoryZoomOutCoveragePolicy {
    const val NEAR_LOWER_LIVE_SCALE_RATIO = 0.75f
    const val PRIMARY_LOWER_LIVE_SCALE_RATIO = 0.5f

    private const val EXTENDED_LEVEL_RATIO = 2f / 3f
    private const val MAX_LEVEL_COUNT = 16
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

    /** Builds scale-continuous geometry from the settled scale to the reachable minimum. */
    fun buildDynamicPlan(
        stableViewportScale: Float,
        minimumReachableViewportScale: Float,
        viewport: HistoryPrefetchRect,
        documentBounds: HistoryPrefetchRect,
        bucketScale: (Float) -> Float,
    ): HistoryZoomOutCoveragePlanGeometry {
        require(stableViewportScale.isFinite() && stableViewportScale > 0f) {
            "stableViewportScale must be finite and greater than zero"
        }
        validateRect(viewport, "viewport")
        validateRect(documentBounds, "documentBounds")
        val minimumRatio = (minimumReachableViewportScale / stableViewportScale)
            .takeIf { it.isFinite() && it > 0f }
            ?.coerceAtMost(1f)
            ?: 1f
        if (minimumRatio >= 0.9999f) {
            return HistoryZoomOutCoveragePlanGeometry(
                stableViewportScale, minimumReachableViewportScale, minimumRatio, emptyList(), null,
            )
        }

        val innerViewport = clampToBounds(viewport, documentBounds)
        val boundaries = mutableListOf(1f)
        while (boundaries.last() > minimumRatio) {
            if (boundaries.size >= MAX_LEVEL_COUNT) {
                boundaries += minimumRatio
                break
            }
            val next = when (boundaries.last()) {
                1f -> NEAR_LOWER_LIVE_SCALE_RATIO
                NEAR_LOWER_LIVE_SCALE_RATIO -> PRIMARY_LOWER_LIVE_SCALE_RATIO
                else -> boundaries.last() * EXTENDED_LEVEL_RATIO
            }
            boundaries += next.coerceAtLeast(minimumRatio)
        }
        val levels = mutableListOf<HistoryZoomOutCoverageLevelPlan>()
        var inner = innerViewport
        boundaries.zipWithNext().forEach { (upper, lower) ->
            if (upper <= minimumRatio || lower >= upper) return@forEach
            val outer = focusIndependentEnvelope(innerViewport, documentBounds, lower)
            val candidate = HistoryZoomOutCoverageLevelPlan(
                levelIndex = levels.size,
                upperLiveScaleRatio = upper,
                lowerLiveScaleRatio = lower,
                sourceScaleBucket = quantizeSourceScale(stableViewportScale * upper, bucketScale),
                innerDocumentRect = inner,
                outerDocumentRect = outer,
            )
            val previous = levels.lastOrNull()
            if (previous != null && previous.sourceScaleBucket == candidate.sourceScaleBucket) {
                levels[levels.lastIndex] = previous.copy(
                    lowerLiveScaleRatio = candidate.lowerLiveScaleRatio,
                    outerDocumentRect = candidate.outerDocumentRect,
                )
            } else {
                levels += candidate
            }
            inner = outer
        }
        return HistoryZoomOutCoveragePlanGeometry(
            stableViewportScale = stableViewportScale,
            minimumReachableViewportScale = minimumReachableViewportScale,
            minimumLiveScaleRatio = minimumRatio,
            levels = levels,
            minimumOverview = HistoryZoomOutMinimumOverviewPlan(
                minimumLiveScaleRatio = minimumRatio,
                sourceScaleBucket = quantizeSourceScale(stableViewportScale * minimumRatio, bucketScale),
                documentRect = focusIndependentEnvelope(innerViewport, documentBounds, minimumRatio),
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
