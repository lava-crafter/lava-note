package com.lavacrafter.notes.ink

import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryZoomGapPolicyTest {
    @Test
    fun scaleComparisonSeparatesZoomDirections() {
        assertEquals(HistoryZoomDirection.ZoomOut, HistoryZoomGapPolicy.direction(0.5f, 1f))
        assertEquals(HistoryZoomDirection.ZoomIn, HistoryZoomGapPolicy.direction(2f, 1f))
        assertEquals(HistoryZoomDirection.NotZooming, HistoryZoomGapPolicy.direction(1f, 1f))
    }

    @Test
    fun displayCandidateOrderStopsBeforeGapRecovery() {
        assertEquals(
            HistoryTileDisplayCandidate.ExactCurrent,
            HistoryZoomGapPolicy.selectCandidate(
                hasExactCurrentSnapshot = true,
                hasReusableCoverage = true,
                hasFallback = true,
                allowZoomGapRecovery = true,
            ),
        )
        assertEquals(
            HistoryTileDisplayCandidate.ReusableCoverage,
            HistoryZoomGapPolicy.selectCandidate(false, true, true, true),
        )
        assertEquals(
            HistoryTileDisplayCandidate.Fallback,
            HistoryZoomGapPolicy.selectCandidate(false, false, true, true),
        )
        assertEquals(
            HistoryTileDisplayCandidate.ZoomGapRecovery,
            HistoryZoomGapPolicy.selectCandidate(false, false, false, true),
        )
        assertEquals(
            HistoryTileDisplayCandidate.None,
            HistoryZoomGapPolicy.selectCandidate(false, false, false, false),
        )
    }
}
