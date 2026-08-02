package com.lavacrafter.notes.ink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil

class HistoryTilePrefetchPlannerTest {
    private val viewport = HistoryPrefetchRect(100f, 100f, 200f, 200f)
    private val bounds = HistoryPrefetchRect(0f, 0f, 400f, 400f)

    @Test
    fun downwardMotionRanksForwardTileBeforeBackwardTile() {
        val ranked = HistoryTilePrefetchPlanner.filterAndRankDirectional(
            candidates = listOf(candidate("behind", 150f, 50f), candidate("ahead", 150f, 300f)),
            viewport = viewport,
            motion = HistoryViewportMotion(0f, 1000f, 10L),
            targetLimit = 2,
        )

        assertEquals(listOf("ahead", "behind"), ranked.map { it.value })
    }

    @Test
    fun horizontalAndDiagonalMotionUseTwoDimensionalProjection() {
        val horizontal = HistoryTilePrefetchPlanner.filterAndRankDirectional(
            listOf(candidate("left", 20f, 150f), candidate("right", 300f, 150f)),
            viewport,
            HistoryViewportMotion(1000f, 0f, 10L),
            2,
        )
        val diagonal = HistoryTilePrefetchPlanner.filterAndRankDirectional(
            listOf(candidate("up-left", 40f, 40f), candidate("down-right", 300f, 300f)),
            viewport,
            HistoryViewportMotion(1000f, 1000f, 10L),
            2,
        )

        assertEquals("right", horizontal.first().value)
        assertEquals("down-right", diagonal.first().value)
    }

    @Test
    fun unreliableMotionUsesSymmetricHalfViewportOverscan() {
        val rect = HistoryTilePrefetchPlanner.directionalPrefetchRect(
            viewport,
            bounds,
            HistoryViewportMotion.Unreliable,
        )

        assertEquals(HistoryPrefetchRect(50f, 50f, 250f, 250f), rect)
    }

    @Test
    fun exactAndEmptyCandidatesAreFilteredBeforeTargetLimit() {
        val candidates = listOf(
            candidate("exact", 0f, 0f, exact = true),
            candidate("empty", 0f, 0f, hasInk = false),
            candidate("missing-1", 0f, 0f),
            candidate("missing-2", 0f, 0f),
        )

        val selected = HistoryTilePrefetchPlanner.filterMissingBeforeLimit(candidates, targetLimit = 2)

        assertEquals(listOf("missing-1", "missing-2"), selected.map { it.value })
    }

    @Test
    fun currentPageUsesOverlapAreaThenCenterDistance() {
        val selected = HistoryTilePrefetchPlanner.selectCurrentPage(
            pages = listOf(
                HistoryPrefetchPage(1L, HistoryPrefetchRect(0f, 100f, 100f, 200f)),
                HistoryPrefetchPage(2L, HistoryPrefetchRect(100f, 100f, 200f, 200f)),
                HistoryPrefetchPage(3L, HistoryPrefetchRect(200f, 100f, 300f, 200f)),
            ),
            viewport = HistoryPrefetchRect(75f, 100f, 225f, 200f),
        )

        assertEquals(2L, selected)
    }

    @Test
    fun ringMembershipKeepsBoundaryCrossingRectangles() {
        val inner = HistoryPrefetchRect(100f, 100f, 200f, 200f)

        assertTrue(HistoryPrefetchRect(50f, 120f, 120f, 180f).hasAreaOutside(inner))
        assertFalse(HistoryPrefetchRect(110f, 110f, 190f, 190f).hasAreaOutside(inner))
    }

    @Test
    fun sessionCursorDoesNotVisitSameTileTwice() {
        val session = session(listOf("a", "b"))

        assertEquals("a", session.nextCandidate(HistoryPrefetchPriority.DirectionalHigh) { true })
        assertEquals("b", session.nextCandidate(HistoryPrefetchPriority.DirectionalHigh) { true })
        assertNull(session.nextCandidate(HistoryPrefetchPriority.DirectionalHigh) { true })
        assertEquals(2, session.visitedCount())
    }

    @Test
    fun generationChangeProducesDifferentSessionKey() {
        val first = sessionKey(viewportGeneration = 1L)
        val second = sessionKey(viewportGeneration = 2L)

        assertNotEquals(first, second)
    }

    @Test
    fun minimumReachableScaleChangeProducesDifferentSessionKey() {
        val halfScale = sessionKey(viewportGeneration = 1L).copy(
            minimumReachableScaleBits = 0.5f.toBits(),
        )
        val quarterScale = halfScale.copy(minimumReachableScaleBits = 0.25f.toBits())

        assertTrue(halfScale != quarterScale)
    }

    @Test
    fun threeNoProgressSlicesStopOnlyCurrentPriority() {
        val session = HistoryTilePrefetchSession(
            key = sessionKey(1L),
            candidatesByPriority = mapOf(
                HistoryPrefetchPriority.DirectionalHigh to listOf("a", "b", "c"),
                HistoryPrefetchPriority.ZoomSafetyVisible to listOf("zoom"),
            ),
            idOf = { value -> HistoryPrefetchTileId(0L, 1, value.hashCode(), 0) },
            startedUptimeMs = 0L,
        )
        repeat(3) {
            session.nextCandidate(HistoryPrefetchPriority.DirectionalHigh) { true }
            session.recordSlice(
                HistoryPrefetchPriority.DirectionalHigh,
                HistoryPrefetchSliceResult(1, 0, 0, 0, 1, 1, false, false, true),
            )
        }

        assertFalse(session.stopped)
        assertTrue(session.isPriorityStopped(HistoryPrefetchPriority.DirectionalHigh))
        assertTrue(session.hasRemaining(HistoryPrefetchPriority.ZoomSafetyVisible))
        assertEquals(3, session.consecutiveNoProgressBatchCount(HistoryPrefetchPriority.DirectionalHigh))
        assertEquals(0, session.consecutiveNoProgressBatchCount(HistoryPrefetchPriority.ZoomSafetyVisible))
    }

    @Test
    fun dynamicCoreRequiredSetIsNotTruncatedByLegacyZoomSafetyLimit() {
        val values = (0 until 200).map { "tile-$it" }
        val session = HistoryTilePrefetchSession(
            key = sessionKey(1L),
            candidatesByPriority = mapOf(HistoryPrefetchPriority.ZoomOutProgressiveCoverage to values),
            idOf = { value -> HistoryPrefetchTileId(0L, 1, value.hashCode(), 0) },
            startedUptimeMs = 0L,
        )

        while (session.nextCandidate(HistoryPrefetchPriority.ZoomOutProgressiveCoverage) { true } != null) {
            // Dynamic coverage retains the complete required set rather than the legacy 24-tile
            // ZoomSafety candidate cap.
        }

        assertEquals(200, session.visitedCount())
    }

    @Test
    fun progressiveDoesNotRunWhileCorePending() {
        val session = HistoryTilePrefetchSession(
            key = sessionKey(1L),
            candidatesByPriority = mapOf(
                HistoryPrefetchPriority.ZoomOutNearCoverage to listOf("near"),
                HistoryPrefetchPriority.ZoomOutMinimumOverview to listOf("overview"),
                HistoryPrefetchPriority.ZoomOutProgressiveCoverage to listOf("progressive"),
                HistoryPrefetchPriority.ZoomSafetyVisible to listOf("optional"),
            ),
            idOf = { value -> HistoryPrefetchTileId(0L, 1, value.hashCode(), 0) },
            startedUptimeMs = 0L,
        )

        assertEquals(
            listOf(
                HistoryPrefetchPriority.ZoomOutNearCoverage,
                HistoryPrefetchPriority.ZoomOutMinimumOverview,
                HistoryPrefetchPriority.ZoomOutProgressiveCoverage,
            ),
            session.orderedNonVisiblePriorities(HistoryPrefetchPriority.ZoomSafetyVisible).take(3),
        )
        session.stopPriority(HistoryPrefetchPriority.ZoomOutNearCoverage)
        session.stopPriority(HistoryPrefetchPriority.ZoomOutMinimumOverview)
        session.stopPriority(HistoryPrefetchPriority.ZoomOutProgressiveCoverage)
        assertEquals(
            HistoryPrefetchPriority.ZoomSafetyVisible,
            session.orderedNonVisiblePriorities(HistoryPrefetchPriority.ZoomSafetyVisible).first(),
        )
    }

    @Test
    fun explicitlyStoppedPriorityDoesNotConsumeOrRetryItsCandidates() {
        val session = session(listOf("a", "b"))

        session.stopPriority(HistoryPrefetchPriority.DirectionalHigh)

        assertFalse(session.hasRemaining(HistoryPrefetchPriority.DirectionalHigh))
        assertNull(session.nextCandidate(HistoryPrefetchPriority.DirectionalHigh) { true })
        assertEquals(0, session.visitedCount())
    }

    @Test
    fun powerAndThermalPolicyDisableLowerTiers() {
        val normal = HistoryPrefetchExecutionPolicy.allowedPriorities(HistoryPrefetchEnvironment())
        val powerSave = HistoryPrefetchExecutionPolicy.allowedPriorities(
            HistoryPrefetchEnvironment(powerSaveMode = true)
        )
        val moderate = HistoryPrefetchExecutionPolicy.allowedPriorities(
            HistoryPrefetchEnvironment(thermalLevel = HistoryPrefetchThermalLevel.Moderate)
        )
        val severe = HistoryPrefetchExecutionPolicy.allowedPriorities(
            HistoryPrefetchEnvironment(thermalLevel = HistoryPrefetchThermalLevel.Severe)
        )
        val inactive = HistoryPrefetchExecutionPolicy.allowedPriorities(
            HistoryPrefetchEnvironment(runtimeActive = false)
        )

        assertEquals(HistoryPrefetchPriority.entries.toSet(), normal)
        assertEquals(setOf(HistoryPrefetchPriority.VisibleExact, HistoryPrefetchPriority.DirectionalHigh), powerSave)
        assertEquals(powerSave, moderate)
        assertEquals(setOf(HistoryPrefetchPriority.VisibleExact), severe)
        assertTrue(inactive.isEmpty())
        assertFalse(HistoryPrefetchPriority.FarLow in powerSave)
        assertFalse(HistoryPrefetchPriority.ZoomSafetyVisible in powerSave)
    }

    @Test
    fun upperZoomSafetyScaleCoversTwoTimesZoomAtVisibleDensityFloor() {
        val scales = HistoryTilePrefetchPolicy.upperZoomSafetyScaleBuckets(2f, ::bucketScale)

        assertEquals(listOf(3.5f), scales)
        assertEquals(0.875f, scales.single() / 4f, 0.0001f)
    }

    @Test
    fun lowerFallbackPlanningUsesOnlyQualifiedVisibleDensity() {
        val scales = HistoryTilePrefetchPolicy.lowerFallbackScaleBuckets(1f, ::bucketScale)

        assertEquals(listOf(0.875f), scales)
        assertTrue(scales.all { it / 1f >= HistoryTileQualityContract.MIN_VISIBLE_EFFECTIVE_DENSITY })
    }

    private fun candidate(
        value: String,
        centerX: Float,
        centerY: Float,
        hasInk: Boolean = true,
        exact: Boolean = false,
    ) = HistoryPrefetchCandidate(
        value = value,
        id = HistoryPrefetchTileId(0L, 1, value.hashCode(), 0),
        centerX = centerX,
        centerY = centerY,
        hasInk = hasInk,
        exactCurrent = exact,
    )

    private fun session(values: List<String>) = HistoryTilePrefetchSession(
        key = sessionKey(1L),
        candidatesByPriority = mapOf(HistoryPrefetchPriority.DirectionalHigh to values),
        idOf = { value -> HistoryPrefetchTileId(0L, 1, value.hashCode(), 0) },
        startedUptimeMs = 0L,
    )

    private fun sessionKey(viewportGeneration: Long) = HistoryPrefetchSessionKey(
        viewportGeneration = viewportGeneration,
        contentRevision = 1L,
        settledScaleBucketBits = 1f.toBits(),
        minimumReachableScaleBits = 0.5f.toBits(),
        currentPageId = 1L,
    )

    private fun bucketScale(scale: Float): Float = ceil(scale / 0.125f) * 0.125f
}
