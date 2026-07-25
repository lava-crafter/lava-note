package com.lavacrafter.notes.ink

import kotlin.math.abs

/** Central display-quality rules for choosing a cached history snapshot. */
class HistoryTileDisplayQualityPolicy(
    val minimumEffectiveDensity: Float = DEFAULT_MINIMUM_EFFECTIVE_DENSITY,
) {
    init {
        require(minimumEffectiveDensity > 0f)
    }

    data class Candidate<T>(
        val value: T,
        val scaleBucket: Float,
        val isCurrent: Boolean,
        val isPreviousSettled: Boolean,
    )

    fun effectiveDensity(snapshotScaleBucket: Float, liveViewportScale: Float): Float =
        snapshotScaleBucket.coerceAtLeast(0f) / liveViewportScale.coerceAtLeast(0.001f)

    fun isPrimaryQualityAcceptable(snapshotScaleBucket: Float, liveViewportScale: Float): Boolean =
        effectiveDensity(snapshotScaleBucket, liveViewportScale) + SCALE_EPSILON >= minimumEffectiveDensity

    /**
     * Exact current candidates win first. Otherwise current content uses the highest available
     * density, followed by the previous settled snapshot. Candidates below the quality floor are
     * left to the presentation-surface fallback instead of being enlarged as primary ink.
     */
    fun <T> selectPrimaryCandidate(
        candidates: Collection<Candidate<T>>,
        targetScaleBucket: Float,
        liveViewportScale: Float,
    ): Candidate<T>? {
        val acceptable = candidates.asSequence()
            .filter { isPrimaryQualityAcceptable(it.scaleBucket, liveViewportScale) }

        return acceptable
            .sortedWith(
                compareByDescending<Candidate<T>> {
                    it.isCurrent && abs(it.scaleBucket - targetScaleBucket) <= SCALE_EPSILON
                }
                    .thenByDescending { it.isCurrent }
                    .thenByDescending { it.isPreviousSettled }
                    .thenByDescending { it.scaleBucket }
            )
            .firstOrNull()
    }

    companion object {
        /** Initial calibration floor from one test device; keep centralized for device A/B tuning. */
        const val DEFAULT_MINIMUM_EFFECTIVE_DENSITY = 0.75f
        private const val SCALE_EPSILON = 0.0001f
    }
}
