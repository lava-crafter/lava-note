package com.lavacrafter.notes.ink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryTilePrefetchSessionTest {
    @Test
    fun directionalNoProgressStopsOnlyDirectionalAndLeavesZoomPending() {
        val session = session(
            directional = listOf("d1", "d2", "d3"),
            zoom = listOf("z1"),
        )

        repeat(3) {
            session.nextCandidate(HistoryPrefetchPriority.DirectionalHigh) { true }
            session.recordSlice(HistoryPrefetchPriority.DirectionalHigh, noProgressResult())
        }

        assertTrue(session.isPriorityStopped(HistoryPrefetchPriority.DirectionalHigh))
        assertFalse(session.isPriorityStopped(HistoryPrefetchPriority.ZoomSafetyVisible))
        assertFalse(session.stopped)
        assertTrue(session.hasPendingWork(allPriorities))
        assertEquals(
            HistoryPrefetchPriority.ZoomSafetyVisible,
            session.orderedNonVisiblePriorities(HistoryPrefetchPriority.DirectionalHigh).first(),
        )
        assertEquals("z1", session.nextCandidate(HistoryPrefetchPriority.ZoomSafetyVisible) { true })
    }

    @Test
    fun zoomNoProgressStopsOnlyZoomAndLeavesOtherPriorityPending() {
        val session = session(
            directional = listOf("d1"),
            zoom = listOf("z1", "z2", "z3"),
            far = listOf("f1"),
        )

        repeat(3) {
            session.nextCandidate(HistoryPrefetchPriority.ZoomSafetyVisible) { true }
            session.recordSlice(HistoryPrefetchPriority.ZoomSafetyVisible, noProgressResult())
        }

        assertTrue(session.isPriorityStopped(HistoryPrefetchPriority.ZoomSafetyVisible))
        assertTrue(session.hasRemaining(HistoryPrefetchPriority.DirectionalHigh))
        assertTrue(session.hasRemaining(HistoryPrefetchPriority.FarLow))
        assertTrue(session.hasPendingWork(allPriorities))
        assertEquals(
            HistoryPrefetchPriority.DirectionalHigh,
            session.orderedNonVisiblePriorities(HistoryPrefetchPriority.ZoomSafetyVisible).first(),
        )
    }

    @Test
    fun blockedPriorityDoesNotClearOtherPendingWork() {
        val session = session(directional = listOf("d1"), zoom = listOf("z1"))

        session.stopPriority(HistoryPrefetchPriority.DirectionalHigh)

        assertTrue(session.hasPendingWork(allPriorities))
        assertEquals("z1", session.nextCandidate(HistoryPrefetchPriority.ZoomSafetyVisible) { true })
    }

    @Test
    fun timeExpiredSliceKeepsCurrentAndOtherWorkPending() {
        val session = session(directional = listOf("d1"), zoom = listOf("z1"))

        session.recordSlice(
            HistoryPrefetchPriority.DirectionalHigh,
            noProgressResult(selectedCount = 0, timeExpired = true),
        )

        assertFalse(session.isPriorityStopped(HistoryPrefetchPriority.DirectionalHigh))
        assertTrue(session.hasPendingWork(allPriorities))
        assertEquals(0, session.consecutiveNoProgressBatchCount(HistoryPrefetchPriority.DirectionalHigh))
    }

    @Test
    fun cacheAdmissionRejectionReturnsCandidateForRetryWithoutStoppingPriority() {
        val session = session(directional = listOf("d1"))
        val candidate = session.nextCandidate(HistoryPrefetchPriority.DirectionalHigh) { true }

        assertEquals("d1", candidate)
        session.retryCandidate(HistoryPrefetchPriority.DirectionalHigh, checkNotNull(candidate))
        session.recordSlice(
            HistoryPrefetchPriority.DirectionalHigh,
            noProgressResult().copy(blockedByCacheProtection = true),
        )

        assertTrue(session.hasRemaining(HistoryPrefetchPriority.DirectionalHigh))
        assertEquals(0, session.visitedCount())
        assertEquals(0, session.consecutiveNoProgressBatchCount(HistoryPrefetchPriority.DirectionalHigh))
        assertEquals("d1", session.nextCandidate(HistoryPrefetchPriority.DirectionalHigh) { true })
    }

    @Test
    fun idleDelayEquivalentKeepsPendingUntilCandidatesAreConsumed() {
        val session = session(far = listOf("f1"))

        assertTrue(session.hasPendingWork(setOf(HistoryPrefetchPriority.FarLow)))
        assertFalse(session.stopped)
    }

    @Test
    fun allAllowedPrioritiesCompletedStopsSessionAndClearsPending() {
        val allowed = setOf(
            HistoryPrefetchPriority.DirectionalHigh,
            HistoryPrefetchPriority.ZoomSafetyVisible,
        )
        val session = session(directional = listOf("d1"), zoom = listOf("z1"))

        assertEquals("d1", session.nextCandidate(HistoryPrefetchPriority.DirectionalHigh) { true })
        assertEquals("z1", session.nextCandidate(HistoryPrefetchPriority.ZoomSafetyVisible) { true })
        session.stopIfNoPendingWork(allowed)

        assertTrue(session.stopped)
        assertFalse(session.hasPendingWork(allowed))
    }

    @Test
    fun totalWorkLimitStopsSessionWithoutConsumingMoreCandidates() {
        val session = session(directional = listOf("d1", "d2"), totalWorkLimit = 1)

        assertEquals("d1", session.nextCandidate(HistoryPrefetchPriority.DirectionalHigh) { true })
        session.recordSlice(
            HistoryPrefetchPriority.DirectionalHigh,
            progressResult(),
        )

        assertTrue(session.stopped)
        assertFalse(session.hasPendingWork(allPriorities))
        assertNull(session.nextCandidate(HistoryPrefetchPriority.DirectionalHigh) { true })
        assertEquals(1, session.visitedCount())
    }

    @Test
    fun preferredP1AlternatesSoBothPrioritiesReceiveSlices() {
        val session = session(directional = listOf("d1", "d2"), zoom = listOf("z1", "z2"))

        assertEquals(
            HistoryPrefetchPriority.DirectionalHigh,
            session.orderedNonVisiblePriorities(HistoryPrefetchPriority.DirectionalHigh).first(),
        )
        session.recordSlice(HistoryPrefetchPriority.DirectionalHigh, progressResult())
        assertEquals(
            HistoryPrefetchPriority.ZoomSafetyVisible,
            session.orderedNonVisiblePriorities(HistoryPrefetchPriority.DirectionalHigh).first(),
        )
        session.recordSlice(HistoryPrefetchPriority.ZoomSafetyVisible, progressResult())
        assertEquals(
            HistoryPrefetchPriority.DirectionalHigh,
            session.orderedNonVisiblePriorities(HistoryPrefetchPriority.DirectionalHigh).first(),
        )
    }

    @Test
    fun noProgressCountersAreIndependentAndProgressResetsOnlyItsPriority() {
        val session = session(directional = listOf("d1"), zoom = listOf("z1"))
        session.recordSlice(HistoryPrefetchPriority.DirectionalHigh, noProgressResult())
        session.recordSlice(HistoryPrefetchPriority.ZoomSafetyVisible, noProgressResult())

        session.recordSlice(HistoryPrefetchPriority.DirectionalHigh, progressResult())

        assertEquals(0, session.consecutiveNoProgressBatchCount(HistoryPrefetchPriority.DirectionalHigh))
        assertEquals(1, session.consecutiveNoProgressBatchCount(HistoryPrefetchPriority.ZoomSafetyVisible))
    }

    private fun session(
        directional: List<String> = emptyList(),
        zoom: List<String> = emptyList(),
        far: List<String> = emptyList(),
        totalWorkLimit: Int = 128,
    ) = HistoryTilePrefetchSession(
        key = HistoryPrefetchSessionKey(
            viewportGeneration = 1L,
            contentRevision = 1L,
            settledScaleBucketBits = 1f.toBits(),
            minimumReachableScaleBits = 0.5f.toBits(),
            currentPageId = 1L,
        ),
        candidatesByPriority = mapOf(
            HistoryPrefetchPriority.DirectionalHigh to directional,
            HistoryPrefetchPriority.ZoomSafetyVisible to zoom,
            HistoryPrefetchPriority.FarLow to far,
        ),
        idOf = { value -> HistoryPrefetchTileId(0L, value.hashCode(), 0, 0) },
        startedUptimeMs = 0L,
        totalWorkLimit = totalWorkLimit,
    )

    private fun noProgressResult(
        selectedCount: Int = 1,
        timeExpired: Boolean = false,
    ) = HistoryPrefetchSliceResult(
        selectedCount = selectedCount,
        renderedCount = 0,
        exactCoverageAdded = 0,
        sameOrHigherTierEvictedCount = 0,
        missingBefore = 1,
        missingAfter = 1,
        timeExpired = timeExpired,
        blockedByCacheProtection = false,
        hasMoreCandidates = true,
    )

    private fun progressResult() = HistoryPrefetchSliceResult(
        selectedCount = 1,
        renderedCount = 1,
        exactCoverageAdded = 1,
        sameOrHigherTierEvictedCount = 0,
        missingBefore = 1,
        missingAfter = 0,
        timeExpired = false,
        blockedByCacheProtection = false,
        hasMoreCandidates = true,
    )

    private companion object {
        val allPriorities = HistoryPrefetchPriority.entries.toSet()
    }
}
