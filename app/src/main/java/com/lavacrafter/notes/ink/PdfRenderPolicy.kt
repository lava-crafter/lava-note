package com.lavacrafter.notes.ink

internal data class PdfRenderPolicy(
    val preferWholePageFallback: Boolean,
    val mayRequestLowQualityWholePageFallback: Boolean,
    val mayRequestMediumQualityWholePageFallback: Boolean,
    val mayRequestHighQualityViewportTiles: Boolean,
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
    ): String? {
        if (needsPostSettleCatchUpEvenWhenCovered()) {
            return highQualitySkipReason
        }
        if (missingHighQualityTiles <= 0) {
            return null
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
        ): PdfRenderPolicy {
            val preferWholePageFallback =
                isInteracting || isFastScrolling || preferLowQualityPdf || pdfZoomingOutActive || viewportScaleUnsettled
            val mayRequestHighQualityViewportTiles =
                allowHighQualityRequests && !deferCacheMisses && !pdfZoomingOutActive &&
                    !viewportScaleUnsettled && !preferLowQualityPdf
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
                shouldOnlyPeekHighQualityCache = !mayRequestHighQualityViewportTiles,
                shouldDeferCacheMisses = deferCacheMisses,
                shouldSchedulePostSettleCatchUp = !mayRequestHighQualityViewportTiles,
                highQualitySkipReason = highQualitySkipReason,
                maxHighQualityRequestsPerDraw = if (isInteracting || isFastScrolling) 1 else 4,
            )
        }
    }
}
