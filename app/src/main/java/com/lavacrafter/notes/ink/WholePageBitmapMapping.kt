package com.lavacrafter.notes.ink

import android.graphics.Rect
import android.graphics.RectF
import com.lavacrafter.notes.ink.pdf.PdfBitmapSnapshot
import kotlin.math.ceil
import kotlin.math.floor

internal data class WholePageBitmapDrawMapping(val srcRect: Rect, val destinationRect: RectF)

internal fun resolveWholePageBitmapDrawMapping(
    snapshot: PdfBitmapSnapshot,
    pageRect: RectF,
    destinationRect: RectF,
): WholePageBitmapDrawMapping? {
    if (!snapshot.cacheKey.isWholePage || destinationRect.width() <= 0f || destinationRect.height() <= 0f) return null
    val scale = snapshot.cacheKey.scaleBucket.coerceAtLeast(0.001f)
    val pageLocalLeft = destinationRect.left - pageRect.left
    val pageLocalTop = destinationRect.top - pageRect.top
    val rawSrcRect = Rect(
        floor(pageLocalLeft * scale).toInt(), floor(pageLocalTop * scale).toInt(),
        ceil((pageLocalLeft + destinationRect.width()) * scale).toInt(),
        ceil((pageLocalTop + destinationRect.height()) * scale).toInt(),
    )
    val srcRect = Rect(
        rawSrcRect.left.coerceIn(0, snapshot.bitmap.width), rawSrcRect.top.coerceIn(0, snapshot.bitmap.height),
        rawSrcRect.right.coerceIn(0, snapshot.bitmap.width), rawSrcRect.bottom.coerceIn(0, snapshot.bitmap.height),
    )
    if (srcRect.width() <= 0 || srcRect.height() <= 0) return null
    val adjustedDestinationRect = RectF(destinationRect).apply {
        left += (srcRect.left - rawSrcRect.left) / scale
        top += (srcRect.top - rawSrcRect.top) / scale
        right -= (rawSrcRect.right - srcRect.right) / scale
        bottom -= (rawSrcRect.bottom - srcRect.bottom) / scale
    }
    if (adjustedDestinationRect.width() <= 0f || adjustedDestinationRect.height() <= 0f) return null
    return WholePageBitmapDrawMapping(srcRect, adjustedDestinationRect)
}
