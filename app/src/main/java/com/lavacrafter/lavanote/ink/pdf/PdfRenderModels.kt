package com.lavacrafter.notes.ink.pdf

import android.graphics.Bitmap
import java.io.File

internal enum class PdfRenderQuality {
    LOW,
    HIGH,
}

internal data class PdfPageIdentity(
    val noteId: Long,
    val sourcePath: String,
    val pageIndex: Int,
)

internal data class PdfBitmapCacheKey(
    val identity: PdfPageIdentity,
    val widthPx: Int,
    val heightPx: Int,
    val quality: PdfRenderQuality,
)

internal data class PdfRenderRequest(
    val identity: PdfPageIdentity,
    val sourceFile: File,
    val widthPx: Int,
    val heightPx: Int,
    val quality: PdfRenderQuality,
    val visible: Boolean,
    val nearVisible: Boolean,
) {
    fun cacheKey(): PdfBitmapCacheKey {
        return PdfBitmapCacheKey(
            identity = identity,
            widthPx = widthPx,
            heightPx = heightPx,
            quality = quality,
        )
    }
}

internal data class PdfBitmapSnapshot(
    val cacheKey: PdfBitmapCacheKey,
    val bitmap: Bitmap,
    val renderWidthPx: Int,
    val renderHeightPx: Int,
    val createdAtUptimeMs: Long,
)