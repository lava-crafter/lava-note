package com.lavacrafter.notes.ink

import kotlin.math.abs

/** Selects only content-safe history snapshots that meet the visible density floor. */
internal class HistoryTileDisplayQualityPolicy(
    val minimumEffectiveDensity: Float = 0.75f,
    val zoomContinuityMinimumEffectiveDensity: Float = 0.5f,
) {
    data class Candidate<T>(
        val value: T,
        val scaleBucket: Float,
        val currentForTile: Boolean,
        val appendSafeForComposite: Boolean = false,
    )

    fun effectiveDensity(
        snapshotScaleBucket: Float,
        liveViewportScale: Float,
    ): Float {
        return snapshotScaleBucket.coerceAtLeast(0f) / liveViewportScale.coerceAtLeast(MIN_SCALE)
    }

    fun isHighQuality(snapshotScaleBucket: Float, liveViewportScale: Float): Boolean =
        effectiveDensity(snapshotScaleBucket, liveViewportScale) + EPSILON >= HIGH_QUALITY_DENSITY

    fun <T> selectCandidate(
        candidates: Collection<Candidate<T>>,
        targetScaleBucket: Float,
        liveViewportScale: Float,
    ): Candidate<T>? = rankCandidates(candidates, targetScaleBucket, liveViewportScale).firstOrNull()

    fun <T> rankCandidates(
        candidates: Collection<Candidate<T>>,
        targetScaleBucket: Float,
        liveViewportScale: Float,
    ): List<Candidate<T>> {
        return rankCandidatesAtDensityFloor(
            candidates = candidates,
            targetScaleBucket = targetScaleBucket,
            liveViewportScale = liveViewportScale,
            densityFloor = minimumEffectiveDensity,
        )
    }

    /**
     * Zoom never creates a new bitmap. If preferred 75% coverage is unavailable, a current-safe
     * 50% snapshot is preferable to a transparent hole and is replaced after settle.
     */
    fun <T> rankZoomContinuityCandidates(
        candidates: Collection<Candidate<T>>,
        targetScaleBucket: Float,
        liveViewportScale: Float,
    ): List<Candidate<T>> = rankCandidatesAtDensityFloor(
        candidates = candidates,
        targetScaleBucket = targetScaleBucket,
        liveViewportScale = liveViewportScale,
        densityFloor = zoomContinuityMinimumEffectiveDensity,
    )

    fun isZoomContinuityCandidate(snapshotScaleBucket: Float, liveViewportScale: Float): Boolean {
        val density = effectiveDensity(snapshotScaleBucket, liveViewportScale)
        return density + EPSILON >= zoomContinuityMinimumEffectiveDensity &&
            density + EPSILON < minimumEffectiveDensity
    }

    private fun <T> rankCandidatesAtDensityFloor(
        candidates: Collection<Candidate<T>>,
        targetScaleBucket: Float,
        liveViewportScale: Float,
        densityFloor: Float,
    ): List<Candidate<T>> {
        return candidates.filter { candidate ->
            (candidate.currentForTile || candidate.appendSafeForComposite) &&
                effectiveDensity(candidate.scaleBucket, liveViewportScale) + EPSILON >= densityFloor
        }.sortedWith { left, right ->
            compareValues(contentSafetyRank(left), contentSafetyRank(right))
                .takeIf { it != 0 }
                ?: compareValues(
                    displayQualityRank(left, liveViewportScale),
                    displayQualityRank(right, liveViewportScale),
                ).takeIf { it != 0 }
                ?: compareWithinDisplayQuality(
                    left = left,
                    right = right,
                    targetScaleBucket = targetScaleBucket,
                    liveViewportScale = liveViewportScale,
                )
        }
    }

    private fun <T> contentSafetyRank(candidate: Candidate<T>): Int =
        if (candidate.currentForTile) 0 else 1

    private fun <T> displayQualityRank(candidate: Candidate<T>, liveViewportScale: Float): Int =
        if (isHighQuality(candidate.scaleBucket, liveViewportScale)) 0 else 1

    private fun <T> compareWithinDisplayQuality(
        left: Candidate<T>,
        right: Candidate<T>,
        targetScaleBucket: Float,
        liveViewportScale: Float,
    ): Int {
        val leftDensity = effectiveDensity(left.scaleBucket, liveViewportScale)
        val rightDensity = effectiveDensity(right.scaleBucket, liveViewportScale)
        val highQuality = minOf(leftDensity, rightDensity) + EPSILON >= HIGH_QUALITY_DENSITY
        if (highQuality) {
            // Once both candidates fully resolve the live display, exact target geometry is the
            // most efficient choice. A larger bitmap no longer improves effective screen quality.
            compareValues(
                if (isExact(left.scaleBucket, targetScaleBucket)) 0 else 1,
                if (isExact(right.scaleBucket, targetScaleBucket)) 0 else 1,
            ).takeIf { it != 0 }?.let { return it }
            compareValues(
                abs(left.scaleBucket - targetScaleBucket),
                abs(right.scaleBucket - targetScaleBucket),
            ).takeIf { it != 0 }?.let { return it }
        } else {
            // For acceptable upscaled snapshots, more source pixels are visibly better. Never let
            // an exact-but-softer interactive bucket displace a denser available snapshot.
            compareValues(rightDensity, leftDensity).takeIf { it != 0 }?.let { return it }
            compareValues(
                abs(left.scaleBucket - targetScaleBucket),
                abs(right.scaleBucket - targetScaleBucket),
            ).takeIf { it != 0 }?.let { return it }
        }
        return compareValues(right.scaleBucket, left.scaleBucket)
    }

    private fun isExact(left: Float, right: Float): Boolean = abs(left - right) <= EPSILON

    private companion object {
        private const val MIN_SCALE = 0.001f
        private const val EPSILON = 0.0001f
        private const val HIGH_QUALITY_DENSITY = 1f
    }
}
