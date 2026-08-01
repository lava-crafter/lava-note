package com.lavacrafter.notes.ink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfRenderPolicyTest {
    @Test
    fun stableViewportAllowsVisibleHighQualityRequests() {
        val policy = PdfRenderPolicy.resolve(
            isInteracting = false,
            isFastScrolling = false,
            preferLowQualityPdf = false,
            pdfZoomingOutActive = false,
            viewportScaleUnsettled = false,
            allowHighQualityRequests = true,
            deferCacheMisses = false,
        )

        assertFalse(policy.preferWholePageFallback)
        assertTrue(policy.mayRequestHighQualityViewportTiles)
        assertFalse(policy.shouldOnlyPeekHighQualityCache)
        assertEquals("visible_high_quality_incomplete", policy.followUpCatchUpReason(1, 0, 2))
        assertEquals(
            null,
            policy.followUpCatchUpReason(
                missingHighQualityTiles = 1,
                requestedHighQualityTiles = 8,
                maxHighQualityRequestsPerDraw = 2,
                hasOutstandingVisibleHighQualityWork = true,
            ),
        )
    }

    @Test
    fun interactingViewportDisablesHighAndAllowsNearHighRefinement() {
        val policy = PdfRenderPolicy.resolve(
            isInteracting = true,
            isFastScrolling = false,
            preferLowQualityPdf = false,
            pdfZoomingOutActive = false,
            viewportScaleUnsettled = false,
            allowHighQualityRequests = true,
            deferCacheMisses = false,
        )

        assertTrue(policy.preferWholePageFallback)
        assertFalse(policy.mayRequestHighQualityViewportTiles)
        assertTrue(policy.mayRequestNearHighQualityTiles)
        assertTrue(policy.shouldOnlyPeekHighQualityCache)
        assertEquals(1, policy.maxHighQualityRequestsPerDraw)
        assertEquals("interacting_limited", policy.highQualitySkipReason)
    }

    @Test
    fun scaleUnsettledViewportPrefersFallbackAndSchedulesCatchUp() {
        val policy = PdfRenderPolicy.resolve(
            isInteracting = false,
            isFastScrolling = false,
            preferLowQualityPdf = false,
            pdfZoomingOutActive = false,
            viewportScaleUnsettled = true,
            allowHighQualityRequests = true,
            deferCacheMisses = false,
        )

        assertTrue(policy.preferWholePageFallback)
        assertFalse(policy.mayRequestHighQualityViewportTiles)
        assertTrue(policy.needsPostSettleCatchUpEvenWhenCovered())
        assertEquals("scale_unsettled", policy.followUpCatchUpReason(0, 0, 2))
        assertEquals("scale_unsettled", policy.followUpCatchUpReason(1, 0, 2))
    }

    @Test
    fun zoomingOutViewportSchedulesCatchUpEvenWhenCovered() {
        val policy = PdfRenderPolicy.resolve(
            isInteracting = false,
            isFastScrolling = false,
            preferLowQualityPdf = false,
            pdfZoomingOutActive = true,
            viewportScaleUnsettled = false,
            allowHighQualityRequests = true,
            deferCacheMisses = false,
        )

        assertTrue(policy.needsPostSettleCatchUpEvenWhenCovered())
        assertEquals("zooming_out", policy.followUpCatchUpReason(0, 0, 2))
    }

    @Test
    fun realtimeInputDefersCacheMissCatchUp() {
        val policy = PdfRenderPolicy.resolve(
            isInteracting = false,
            isFastScrolling = false,
            preferLowQualityPdf = false,
            pdfZoomingOutActive = false,
            viewportScaleUnsettled = false,
            allowHighQualityRequests = true,
            deferCacheMisses = true,
        )

        assertTrue(policy.shouldDeferCacheMisses)
        assertFalse(policy.mayRequestHighQualityViewportTiles)
        assertEquals("realtime_defer", policy.followUpCatchUpReason(1, 0, 2))
    }

    @Test
    fun incompleteHighQualityRequestsKeepSettledRefinementAlive() {
        val policy = PdfRenderPolicy.resolve(
            isInteracting = false,
            isFastScrolling = false,
            preferLowQualityPdf = false,
            pdfZoomingOutActive = false,
            viewportScaleUnsettled = false,
            allowHighQualityRequests = true,
            deferCacheMisses = false,
        )

        assertEquals("visible_high_quality_incomplete", policy.followUpCatchUpReason(2, 2, 2))
    }
}
