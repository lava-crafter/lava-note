// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import java.io.File

/**
 * Older versions drew every preview into a square of this size, the page centred between
 * transparent margins. Today's previews are [PREVIEW_LONG_EDGE_PX] long, so the size tells them apart.
 */
internal const val LEGACY_PREVIEW_SIZE_PX = 512

/**
 * Reads a preview; one of an older version is returned without its margins. Null when it cannot be read,
 * also for want of memory. Before Android 8 the pixels of every preview on screen are on the Java heap,
 * so today's are read at [halfSize], as large as the older ones.
 */
internal fun decodeNotePreview(
    path: String,
    halfSize: Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.O,
    decodeFile: (String, BitmapFactory.Options) -> Bitmap? = BitmapFactory::decodeFile,
): Bitmap? = try {
    val legacy = isLegacyNotePreview(File(path))
    val options = BitmapFactory.Options().apply { if (halfSize && !legacy) inSampleSize = 2 }
    decodeFile(path, options)?.let { if (legacy) withoutLegacyMargins(it) else it }
} catch (_: OutOfMemoryError) {
    null
}

/** Whether an older version drew this preview: smaller, with margins and without the page's images. */
internal fun isLegacyNotePreview(file: File): Boolean {
    if (!file.exists()) return false
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    return bounds.outWidth == LEGACY_PREVIEW_SIZE_PX && bounds.outHeight == LEGACY_PREVIEW_SIZE_PX
}

/** The margins are on two opposite sides, so the middle row and column show where the page starts and ends. */
private fun withoutLegacyMargins(bitmap: Bitmap): Bitmap {
    val size = LEGACY_PREVIEW_SIZE_PX
    val line = IntArray(size)
    bitmap.getPixels(line, 0, size, 0, size / 2, size, 1)
    val columns = opaqueRange(line) ?: return bitmap
    bitmap.getPixels(line, 0, 1, size / 2, 0, 1, size)
    val rows = opaqueRange(line) ?: return bitmap
    if (columns.first == 0 && columns.last == size - 1 && rows.first == 0 && rows.last == size - 1) return bitmap
    val page = Bitmap.createBitmap(
        bitmap,
        columns.first,
        rows.first,
        columns.last - columns.first + 1,
        rows.last - rows.first + 1,
    )
    if (page !== bitmap) bitmap.recycle()
    return page
}

/** Half-transparent pixels where the page's edge fell inside a pixel are left out. */
private fun opaqueRange(line: IntArray): IntRange? {
    val first = line.indexOfFirst { Color.alpha(it) == 255 }
    return if (first < 0) null else first..line.indexOfLast { Color.alpha(it) == 255 }
}
