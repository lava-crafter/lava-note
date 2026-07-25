package com.lavacrafter.notes.ink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class HistoryTileDisplayQualityPolicyTest {
    private val policy = HistoryTileDisplayQualityPolicy()

    @Test
    fun currentHighestDensityFallbackWinsOverLowerDensitySnapshot() {
        val lower = Any()
        val higher = Any()

        val selected = policy.selectPrimaryCandidate(
            candidates = listOf(
                candidate(lower, scale = 0.75f, current = true),
                candidate(higher, scale = 1.25f, current = true),
            ),
            targetScaleBucket = 1.5f,
            liveViewportScale = 1.5f,
        )

        assertSame(higher, selected?.value)
    }

    @Test
    fun snapshotBelowDensityFloorIsNotPrimaryContent() {
        val selected = policy.selectPrimaryCandidate(
            candidates = listOf(candidate(Any(), scale = 0.5f, current = true)),
            targetScaleBucket = 1f,
            liveViewportScale = 1f,
        )

        assertNull(selected)
        assertEquals(0.5f, policy.effectiveDensity(0.5f, 1f), 0.0001f)
    }

    @Test
    fun previousSettledSnapshotIsUsedOnlyAfterCurrentCandidates() {
        val previousSettled = Any()
        val current = Any()

        val selected = policy.selectPrimaryCandidate(
            candidates = listOf(
                candidate(previousSettled, scale = 1.25f, current = false, previousSettled = true),
                candidate(current, scale = 1f, current = true),
            ),
            targetScaleBucket = 1.5f,
            liveViewportScale = 1.25f,
        )

        assertSame(current, selected?.value)
    }

    private fun candidate(
        value: Any,
        scale: Float,
        current: Boolean,
        previousSettled: Boolean = false,
    ) = HistoryTileDisplayQualityPolicy.Candidate(
        value = value,
        scaleBucket = scale,
        isCurrent = current,
        isPreviousSettled = previousSettled,
    )
}
