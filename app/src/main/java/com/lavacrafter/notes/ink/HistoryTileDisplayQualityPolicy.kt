package com.lavacrafter.notes.ink

import kotlin.math.abs

/** Selects only content-safe history snapshots that meet the visible density floor. */
internal class HistoryTileDisplayQualityPolicy(
    val minimumEffectiveDensity: Float = 0.75f,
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
        return candidates.filter { candidate ->
            (candidate.currentForTile || candidate.appendSafeForComposite) &&
                effectiveDensity(candidate.scaleBucket, liveViewportScale) + EPSILON >= minimumEffectiveDensity
        }.sortedWith(
            compareBy<Candidate<T>> { candidate ->
                when {
                    candidate.currentForTile && isExact(candidate.scaleBucket, targetScaleBucket) -> 0
                    candidate.currentForTile -> 1
                    else -> 2
                }
            }.thenBy { candidate -> abs(candidate.scaleBucket - targetScaleBucket) }
                .thenByDescending(Candidate<T>::scaleBucket)
        )
    }

    private fun isExact(left: Float, right: Float): Boolean = abs(left - right) <= EPSILON

    private companion object {
        private const val MIN_SCALE = 0.001f
        private const val EPSILON = 0.0001f
    }
}
