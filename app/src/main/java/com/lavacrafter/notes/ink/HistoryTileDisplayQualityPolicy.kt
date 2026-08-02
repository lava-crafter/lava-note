package com.lavacrafter.notes.ink

import kotlin.math.abs

/** Selects only content-safe history snapshots that meet the shared visible density floor. */
internal class HistoryTileDisplayQualityPolicy {
    val minimumEffectiveDensity: Float
        get() = HistoryTileQualityContract.MIN_VISIBLE_EFFECTIVE_DENSITY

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
        effectiveDensity(snapshotScaleBucket, liveViewportScale) + HistoryTileQualityContract.DENSITY_EPSILON >=
            HistoryTileQualityContract.EXACT_EFFECTIVE_DENSITY

    fun isVisibleDensityQualified(snapshotScaleBucket: Float, liveViewportScale: Float): Boolean =
        effectiveDensity(snapshotScaleBucket, liveViewportScale) + HistoryTileQualityContract.DENSITY_EPSILON >=
            minimumEffectiveDensity

    /** True when a cached bitmap has at least the requested raster bucket's source resolution. */
    fun meetsRequestedBitmapQuality(
        candidateScaleBucket: Float,
        requestedScaleBucket: Float,
    ): Boolean = candidateScaleBucket + HistoryTileQualityContract.DENSITY_EPSILON >= requestedScaleBucket

    /** Quantizes a requested density and then verifies the resulting bucket against the floor. */
    fun quantizeVisibleScaleBucket(
        liveViewportScale: Float,
        targetEffectiveDensity: Float = minimumEffectiveDensity,
        bucketScale: (Float) -> Float,
    ): Float? {
        val requestedScale = liveViewportScale.coerceAtLeast(MIN_SCALE) * targetEffectiveDensity
        val quantizedScale = bucketScale(requestedScale)
        return quantizedScale.takeIf { isVisibleDensityQualified(it, liveViewportScale) }
    }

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

    private fun <T> rankCandidatesAtDensityFloor(
        candidates: Collection<Candidate<T>>,
        targetScaleBucket: Float,
        liveViewportScale: Float,
        densityFloor: Float,
    ): List<Candidate<T>> {
        return candidates.filter { candidate ->
            (candidate.currentForTile || candidate.appendSafeForComposite) &&
                effectiveDensity(candidate.scaleBucket, liveViewportScale) +
                HistoryTileQualityContract.DENSITY_EPSILON >= densityFloor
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
        val highQuality = minOf(leftDensity, rightDensity) + HistoryTileQualityContract.DENSITY_EPSILON >=
            HistoryTileQualityContract.EXACT_EFFECTIVE_DENSITY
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

    private fun isExact(left: Float, right: Float): Boolean =
        abs(left - right) <= HistoryTileQualityContract.DENSITY_EPSILON

    private companion object {
        private const val MIN_SCALE = 0.001f
    }
}
