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
        if (mayRequestHighQualityViewportTiles && requestedHighQualityTiles >= maxHighQualityRequestsPerDraw) {
            return "throttle"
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
                allowHighQualityRequests && !deferCacheMisses && !preferWholePageFallback
            val highQualitySkipReason = when {
                deferCacheMisses -> "realtime_defer"
                isInteracting -> "interacting"
                isFastScrolling -> "fast_scroll"
                pdfZoomingOutActive -> "zooming_out"
                viewportScaleUnsettled -> "scale_unsettled"
                preferLowQualityPdf -> "prefer_low_quality"
                !allowHighQualityRequests -> "page_not_allowed"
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
            )
        }
    }
}
