package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import android.graphics.Color

/** Allocation-free-at-call-site bitmap diagnostics behind the existing experiment logging gate. */
internal object HistoryTileDiagnostics {
    fun bitmapSummary(bitmap: Bitmap): String {
        val allocationBytes = runCatching { bitmap.allocationByteCount }.getOrDefault(-1)
        return "bmp#${System.identityHashCode(bitmap)} ${bitmap.width}x${bitmap.height}/${bitmap.config ?: "null"} alloc=$allocationBytes"
    }

    fun bitmapFingerprint(bitmap: Bitmap): String {
        val generationId = runCatching { bitmap.generationId }.getOrDefault(-1)
        if (bitmap.isRecycled) return "g=$generationId/s=recycled/a=?"
        if (bitmap.width <= 0 || bitmap.height <= 0) return "g=$generationId/s=empty/a=0/0"
        val sampleXs = listOf(0, bitmap.width / 3, (bitmap.width * 2) / 3, bitmap.width - 1).map { it.coerceIn(0, bitmap.width - 1) }.distinct()
        val sampleYs = listOf(0, bitmap.height / 3, (bitmap.height * 2) / 3, bitmap.height - 1).map { it.coerceIn(0, bitmap.height - 1) }.distinct()
        var hash = 0x811C9DC5.toInt()
        var transparentCount = 0
        var sampleCount = 0
        for (sampleY in sampleYs) for (sampleX in sampleXs) {
            val pixel = runCatching { bitmap.getPixel(sampleX, sampleY) }.getOrElse { return "g=$generationId/s=err/a=?" }
            hash = (hash xor pixel) * 16777619
            if (Color.alpha(pixel) == 0) transparentCount += 1
            sampleCount += 1
        }
        return "g=$generationId/s=${unsignedHex(hash)}/a=$transparentCount/$sampleCount"
    }

    private fun unsignedHex(value: Int): String =
        java.lang.Long.toHexString(value.toLong() and 0xffffffffL).padStart(8, '0')
}
