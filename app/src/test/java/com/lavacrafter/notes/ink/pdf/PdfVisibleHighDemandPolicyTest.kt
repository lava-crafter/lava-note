package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfVisibleHighDemandPolicyTest {
    private val identity = PdfPageIdentity(1L, "doc.pdf", 0)
    private val revision = PdfSourceRevision("doc.pdf", 100L, 10L)
    private val requestKey = PdfBitmapCacheKey(
        identity = identity,
        sourceRevision = revision,
        widthPx = 100,
        heightPx = 100,
        quality = PdfRenderQuality.HIGH,
        scaleBucket = 1f,
        isWholePage = false,
    )

    @Test
    fun emptyPublishedDemandDoesNotBlockSpeculativeWork() {
        assertFalse(PdfVisibleHighDemandPolicy.hasOutstandingDemand(emptyList()) { completeCoverage() })
    }

    @Test
    fun incompleteVisibleHighDemandBlocksSpeculativeWork() {
        assertTrue(
            PdfVisibleHighDemandPolicy.hasOutstandingDemand(listOf(requestKey)) {
                PdfResolvedHighQualityCoverage(
                    coveredRegions = emptyList(),
                    uncoveredRegions = listOf(PdfPageTileCoverageResolver.rectFor(requestKey)),
                )
            },
        )
    }

    @Test
    fun completeHigherScaleCoverageDoesNotBlockSpeculativeWork() {
        assertFalse(
            PdfVisibleHighDemandPolicy.hasOutstandingDemand(listOf(requestKey)) { completeCoverage() },
        )
    }

    @Test
    fun settledHighPassBlocksSpeculativeWorkWhileEnqueued() {
        assertFalse(
            PdfVisibleHighQualityBarrierPolicy.allowsSpeculativeWork(
                scheduleStats = PdfTileScheduleStats(enqueued = 1),
                hasOutstandingDemand = false,
            ),
        )
    }

    @Test
    fun settledHighPassAllowsSpeculativeWorkOnlyAfterCompletePass() {
        assertTrue(
            PdfVisibleHighQualityBarrierPolicy.allowsSpeculativeWork(
                scheduleStats = PdfTileScheduleStats(cacheHits = 6),
                hasOutstandingDemand = false,
            ),
        )
        assertFalse(
            PdfVisibleHighQualityBarrierPolicy.allowsSpeculativeWork(
                scheduleStats = PdfTileScheduleStats(cacheHits = 6),
                hasOutstandingDemand = true,
            ),
        )
    }

    private fun completeCoverage() = PdfResolvedHighQualityCoverage(
        coveredRegions = emptyList(),
        uncoveredRegions = emptyList(),
    )
}
