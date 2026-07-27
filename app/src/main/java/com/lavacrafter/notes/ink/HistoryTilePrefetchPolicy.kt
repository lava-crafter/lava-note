package com.lavacrafter.notes.ink

/** Pure scale-selection policy used by idle history-tile prefetch. */
internal object HistoryTilePrefetchPolicy {
    private const val ZOOM_SAFETY_LIVE_SCALE_MULTIPLIER = 2f
    private val displayQualityPolicy = HistoryTileDisplayQualityPolicy()

    fun upperZoomSafetyScaleBuckets(
        stableScaleBucket: Float,
        bucketScale: (Float) -> Float,
    ): List<Float> {
        val stable = bucketScale(stableScaleBucket.coerceAtLeast(0.001f))
        val predictedLiveScale = stable * ZOOM_SAFETY_LIVE_SCALE_MULTIPLIER
        return listOfNotNull(
            displayQualityPolicy.quantizeVisibleScaleBucket(
                liveViewportScale = predictedLiveScale,
                bucketScale = bucketScale,
            )
        )
            .filter { it > stable + 0.0001f }
            .distinct()
    }

    fun lowerFallbackScaleBuckets(
        requestedScaleBucket: Float,
        bucketScale: (Float) -> Float,
    ): List<Float> {
        val requested = requestedScaleBucket.coerceAtLeast(0.001f)
        return listOfNotNull(
            displayQualityPolicy.quantizeVisibleScaleBucket(
                liveViewportScale = requested,
                bucketScale = bucketScale,
            )
        )
            .filter { it < requested - 0.0001f }
            .distinct()
            .sortedDescending()
    }

    fun zoomOutFallbackScaleBuckets(
        stableScaleBucket: Float,
        scaleBucketStep: Float,
        bucketScale: (Float) -> Float,
    ): List<Float> {
        val stable = bucketScale(stableScaleBucket.coerceAtLeast(scaleBucketStep))
        val predictedLiveBuckets = listOf(0.75f, 0.625f, 0.5f, 0.375f, 0.325f, 0.25f)
            .map { bucketScale(stable * it) }
            .filter { it < stable - 0.0001f }
            .distinct()
        return predictedLiveBuckets
            .flatMap { lowerFallbackScaleBuckets(it, bucketScale) }
            .filter { it < stable - 0.0001f }
            .distinct()
            .sortedDescending()
            .take(10)
    }
}
