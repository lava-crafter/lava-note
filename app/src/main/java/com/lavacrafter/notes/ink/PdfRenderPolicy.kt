package com.lavacrafter.notes.ink

import com.lavacrafter.notes.ink.pdf.PdfViewportMotionState

internal data class PdfRenderPolicy(
    val preferWholePageFallback: Boolean,
    val mayRequestLowQualityWholePageFallback: Boolean,
    val mayRequestMediumQualityWholePageFallback: Boolean,
    val mayRequestHighQualityViewportTiles: Boolean,
    val mayRequestNearHighQualityTiles: Boolean,
    val shouldOnlyPeekHighQualityCache: Boolean,
    val shouldDeferCacheMisses: Boolean,
    val shouldSchedulePostSettleCatchUp: Boolean,
    val highQualitySkipReason: String?,
    val maxHighQualityRequestsPerDraw: Int,
) {
    fun followUpCatchUpReason(
        missingHighQualityTiles: Int,
        requestedHighQualityTiles: Int,
        maxHighQualityRequestsPerDraw: Int,
        hasOutstandingVisibleHighQualityWork: Boolean = false,
    ): String? {
        if (needsPostSettleCatchUpEvenWhenCovered()) {
            return highQualitySkipReason
        }
        if (missingHighQualityTiles <= 0) {
            return null
        }
        // A settled viewport must keep advancing through bounded HIGH batches until the
        // current target scale is fully covered.  Presentation may already be complete through
        // retained/NEAR_HIGH coverage, but that is not a reason to stop final HIGH refinement.
        if (mayRequestHighQualityViewportTiles) {
            return "visible_high_quality_incomplete".takeUnless {
                hasOutstandingVisibleHighQualityWork
            }
        }
        if (shouldSchedulePostSettleCatchUp) {
            return highQualitySkipReason ?: "deferred"
        }
        return null
    }

    fun needsPostSettleCatchUpEvenWhenCovered(): Boolean {
        return highQualitySkipReason == "scale_unsettled" || highQualitySkipReason == "zooming_out"
    }

    companion object {
        fun resolve(
            isInteracting: Boolean,
            isFastScrolling: Boolean,
            preferLowQualityPdf: Boolean,
            pdfZoomingOutActive: Boolean,
            viewportScaleUnsettled: Boolean,
            allowHighQualityRequests: Boolean,
            deferCacheMisses: Boolean,
            motionState: PdfViewportMotionState = if (isInteracting || isFastScrolling) {
                if (isFastScrolling) PdfViewportMotionState.FAR_OR_FAST_MOVE else PdfViewportMotionState.SMALL_MOVE
            } else {
                PdfViewportMotionState.SETTLED
            },
        ): PdfRenderPolicy {
            val preferWholePageFallback =
                isInteracting || isFastScrolling || preferLowQualityPdf || pdfZoomingOutActive || viewportScaleUnsettled
            val settled = motionState == PdfViewportMotionState.SETTLED
            val mayRequestHighQualityViewportTiles =
                settled && allowHighQualityRequests && !deferCacheMisses && !pdfZoomingOutActive &&
                    !viewportScaleUnsettled && !preferLowQualityPdf
            val mayRequestNearHighQualityTiles =
                !deferCacheMisses && !pdfZoomingOutActive && !viewportScaleUnsettled &&
                    motionState in setOf(PdfViewportMotionState.SMALL_MOVE, PdfViewportMotionState.MEDIUM_MOVE)
            val highQualitySkipReason = when {
                deferCacheMisses -> "realtime_defer"
                pdfZoomingOutActive -> "zooming_out"
                viewportScaleUnsettled -> "scale_unsettled"
                preferLowQualityPdf -> "prefer_low_quality"
                !allowHighQualityRequests -> "page_not_allowed"
                isFastScrolling -> "fast_scroll_limited"
                isInteracting -> "interacting_limited"
                else -> null
            }
            val mayRequestWholePageFallback = !deferCacheMisses
            return PdfRenderPolicy(
                preferWholePageFallback = preferWholePageFallback,
                mayRequestLowQualityWholePageFallback = mayRequestWholePageFallback,
                mayRequestMediumQualityWholePageFallback = mayRequestWholePageFallback,
                mayRequestHighQualityViewportTiles = mayRequestHighQualityViewportTiles,
                mayRequestNearHighQualityTiles = mayRequestNearHighQualityTiles,
                shouldOnlyPeekHighQualityCache = !mayRequestHighQualityViewportTiles,
                shouldDeferCacheMisses = deferCacheMisses,
                shouldSchedulePostSettleCatchUp = !mayRequestHighQualityViewportTiles,
                highQualitySkipReason = highQualitySkipReason,
                maxHighQualityRequestsPerDraw = if (isInteracting || isFastScrolling) 1 else 4,
            )
        }
    }
}
