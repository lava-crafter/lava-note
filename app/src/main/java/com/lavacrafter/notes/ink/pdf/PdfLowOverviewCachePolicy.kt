package com.lavacrafter.notes.ink.pdf

/** Matches reusable LOW whole-page fallbacks independently of their requested bitmap dimensions. */
internal object PdfLowOverviewCachePolicy {
    private const val MIN_FALLBACK_RATIO: Float = 0.4f

    fun hasReusableFallback(
        request: PdfRenderRequest,
        candidates: Iterable<PdfBitmapCacheKey>,
    ): Boolean {
        if (request.quality != PdfRenderQuality.LOW || !request.isWholePage) return false
        return candidates.any { key ->
            key.quality == PdfRenderQuality.LOW &&
                key.isWholePage &&
                key.identity == request.identity &&
                key.sourceRevision == request.sourceRevision &&
                key.scaleBucket >= request.scaleBucket * MIN_FALLBACK_RATIO
        }
    }
}
