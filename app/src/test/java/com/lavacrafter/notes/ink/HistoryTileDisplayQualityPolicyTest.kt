package com.lavacrafter.notes.ink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryTileDisplayQualityPolicyTest {
    private val policy = HistoryTileDisplayQualityPolicy()

    @Test
    fun densityImmediatelyBelowFloorIsRejected() {
        assertNull(policy.selectCandidate(listOf(current("low", 0.749f)), 1f, 1f))
    }

    @Test
    fun densityAtFloorIsAccepted() {
        assertEquals("floor", policy.selectCandidate(listOf(current("floor", 0.75f)), 1f, 1f)?.value)
    }

    @Test
    fun zoomContinuityAcceptsHalfDensityWhenPreferredCandidateIsUnavailable() {
        val selected = policy.rankZoomContinuityCandidates(
            candidates = listOf(current("continuity", 0.5f)),
            targetScaleBucket = 1f,
            liveViewportScale = 1f,
        ).single()

        assertEquals("continuity", selected.value)
        assertTrue(policy.isZoomContinuityCandidate(selected.scaleBucket, 1f))
    }

    @Test
    fun zoomContinuityRejectsDensityBelowHalf() {
        assertTrue(
            policy.rankZoomContinuityCandidates(
                candidates = listOf(current("too-soft", 0.499f)),
                targetScaleBucket = 1f,
                liveViewportScale = 1f,
            ).isEmpty()
        )
    }

    @Test
    fun preferredCandidateWinsOverZoomContinuityCandidate() {
        val selected = policy.rankZoomContinuityCandidates(
            candidates = listOf(current("continuity", 0.5f), current("preferred", 0.75f)),
            targetScaleBucket = 1f,
            liveViewportScale = 1f,
        ).first()

        assertEquals("preferred", selected.value)
    }

    @Test
    fun exactCurrentWinsOverHigherScaleCurrent() {
        val selected = policy.selectCandidate(
            candidates = listOf(current("higher", 2f), current("exact", 1f)),
            targetScaleBucket = 1f,
            liveViewportScale = 1f,
        )

        assertEquals("exact", selected?.value)
    }

    @Test
    fun highQualityCurrentWinsOverExactAcceptableCurrent() {
        val selected = policy.selectCandidate(
            candidates = listOf(current("interactive-exact", 0.75f), current("stable-high", 1f)),
            targetScaleBucket = 0.75f,
            liveViewportScale = 1f,
        )

        assertEquals("stable-high", selected?.value)
    }

    @Test
    fun highQualityCurrentWinsOverCloserAcceptableCurrent() {
        val selected = policy.selectCandidate(
            candidates = listOf(current("closer-soft", 0.875f), current("high", 1.25f)),
            targetScaleBucket = 1f,
            liveViewportScale = 1f,
        )

        assertEquals("high", selected?.value)
    }

    @Test
    fun denserAcceptableCurrentWinsWithinAcceptableBand() {
        val selected = policy.selectCandidate(
            candidates = listOf(current("soft", 0.75f), current("denser", 0.875f)),
            targetScaleBucket = 0.75f,
            liveViewportScale = 1f,
        )

        assertEquals("denser", selected?.value)
    }

    @Test
    fun currentQualifiedCandidateWinsOverAppendSafeCandidate() {
        val selected = policy.selectCandidate(
            candidates = listOf(
                HistoryTileDisplayQualityPolicy.Candidate(
                    value = "append",
                    scaleBucket = 1f,
                    currentForTile = false,
                    appendSafeForComposite = true,
                ),
                current("current", 1.25f),
            ),
            targetScaleBucket = 1f,
            liveViewportScale = 1f,
        )

        assertEquals("current", selected?.value)
    }

    @Test
    fun destructiveStaleCandidateIsNeverSelected() {
        assertNull(
            policy.selectCandidate(
                candidates = listOf(
                    HistoryTileDisplayQualityPolicy.Candidate(
                        value = "stale",
                        scaleBucket = 4f,
                        currentForTile = false,
                    )
                ),
                targetScaleBucket = 1f,
                liveViewportScale = 1f,
            )
        )
    }

    @Test
    fun explicitlyProvenAppendSafeCandidateCanBeSelected() {
        val selected = policy.selectCandidate(
            candidates = listOf(
                HistoryTileDisplayQualityPolicy.Candidate(
                    value = "append-safe",
                    scaleBucket = 0.75f,
                    currentForTile = false,
                    appendSafeForComposite = true,
                )
            ),
            targetScaleBucket = 1f,
            liveViewportScale = 1f,
        )

        assertEquals("append-safe", selected?.value)
    }

    @Test
    fun tinyLiveScaleDoesNotDivideByZero() {
        val density = policy.effectiveDensity(snapshotScaleBucket = 1f, liveViewportScale = 0f)

        assertTrue(density.isFinite())
        assertEquals(1_000f, density, 0.001f)
    }

    private fun current(value: String, scaleBucket: Float) =
        HistoryTileDisplayQualityPolicy.Candidate(
            value = value,
            scaleBucket = scaleBucket,
            currentForTile = true,
        )
}
