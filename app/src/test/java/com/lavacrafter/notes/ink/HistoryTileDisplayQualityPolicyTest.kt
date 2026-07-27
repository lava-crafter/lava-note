package com.lavacrafter.notes.ink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil

class HistoryTileDisplayQualityPolicyTest {
    private val policy = HistoryTileDisplayQualityPolicy()

    @Test
    fun densityImmediatelyBelowFloorIsRejected() {
        assertNull(policy.selectCandidate(listOf(current("low", 0.849f)), 1f, 1f))
    }

    @Test
    fun densityAtFloorIsAccepted() {
        assertEquals("floor", policy.selectCandidate(listOf(current("floor", 0.85f)), 1f, 1f)?.value)
    }

    @Test
    fun zoomRejectsHalfAndThreeQuarterDensityCandidates() {
        val ranked = policy.rankCandidates(
            candidates = listOf(current("half", 0.5f), current("three-quarter", 0.75f)),
            targetScaleBucket = 1f,
            liveViewportScale = 1f,
        )

        assertTrue(ranked.isEmpty())
    }

    @Test
    fun upwardBucketQuantizationPreservesVisibleDensityFloor() {
        val quantized = policy.quantizeVisibleScaleBucket(liveViewportScale = 1f) { requested ->
            ceil(requested / 0.125f) * 0.125f
        }

        assertEquals(0.875f, quantized ?: 0f, 0.0001f)
        assertTrue(policy.effectiveDensity(quantized ?: 0f, 1f) >= 0.85f)
    }

    @Test
    fun downwardBucketQuantizationIsRejectedAfterQuantization() {
        assertNull(policy.quantizeVisibleScaleBucket(liveViewportScale = 1f) { 0.75f })
    }

    @Test
    fun requestedBitmapQualityAcceptsEqualTargetBucket() {
        assertTrue(policy.meetsRequestedBitmapQuality(candidateScaleBucket = 1f, requestedScaleBucket = 1f))
    }

    @Test
    fun requestedBitmapQualityAcceptsHigherTargetBucket() {
        assertTrue(policy.meetsRequestedBitmapQuality(candidateScaleBucket = 1.25f, requestedScaleBucket = 1f))
    }

    @Test
    fun requestedBitmapQualityRejectsVisibleButLowerTargetBucket() {
        assertTrue(policy.isVisibleDensityQualified(snapshotScaleBucket = 0.875f, liveViewportScale = 1f))
        assertFalse(policy.meetsRequestedBitmapQuality(candidateScaleBucket = 0.875f, requestedScaleBucket = 1f))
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
            candidates = listOf(current("interactive-exact", 0.85f), current("stable-high", 1f)),
            targetScaleBucket = 0.85f,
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
            candidates = listOf(current("soft", 0.85f), current("denser", 0.875f)),
            targetScaleBucket = 0.85f,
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
                    scaleBucket = 0.85f,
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
