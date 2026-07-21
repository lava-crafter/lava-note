package com.lavacrafter.notes.ink.pdf

import com.lavacrafter.notes.ink.ScrollDirection
import kotlin.math.max
import kotlin.math.min

internal object PdfDirectionalHighPrefetchPolicy {
    private const val BAND_VIEWPORT_MULTIPLIER = 0.5f

    fun resolveBand(
        visiblePageLocal: PdfPageTileRect,
        pageBounds: PdfPageTileRect,
        scrollDirection: ScrollDirection,
    ): PdfPageTileRect? {
        val bandHeight = visiblePageLocal.height.coerceAtLeast(1f) * BAND_VIEWPORT_MULTIPLIER
        val candidate = when (scrollDirection) {
            ScrollDirection.Down -> PdfPageTileRect(
                left = visiblePageLocal.left,
                top = visiblePageLocal.bottom,
                right = visiblePageLocal.right,
                bottom = visiblePageLocal.bottom + bandHeight,
            )
            ScrollDirection.Up -> PdfPageTileRect(
                left = visiblePageLocal.left,
                top = visiblePageLocal.top - bandHeight,
                right = visiblePageLocal.right,
                bottom = visiblePageLocal.top,
            )
            ScrollDirection.None -> return null
        }
        return PdfPageTileRect(
            left = max(candidate.left, pageBounds.left),
            top = max(candidate.top, pageBounds.top),
            right = min(candidate.right, pageBounds.right),
            bottom = min(candidate.bottom, pageBounds.bottom),
        ).takeIf { it.width > 0f && it.height > 0f }
    }
}
