// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import android.graphics.Bitmap

/**
 * Bound for fresh, tightly packed software ARGB_8888 pixel storage on the supported Android/Skia
 * path. No reuse pool, hardware bitmap, mipmap, intermediate copy or separate scratch allocation.
 * Pdfium internals, Ink meshes, bitmap object overhead and GPU storage are NOT covered by this cap.
 */
internal object RenderBitmapAllocation {
    fun upperBoundBytes(width: Int, height: Int): Long {
        require(width > 0 && height > 0)
        val rowBytes = width.toLong() * 4L
        require(rowBytes <= Int.MAX_VALUE && height <= Int.MAX_VALUE / rowBytes) {
            "Software bitmap pixel storage exceeds Android's byte-count limit"
        }
        return rowBytes * height
    }

    fun create(width: Int, height: Int): Bitmap {
        val bound = upperBoundBytes(width, height)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        if (bitmap.allocationByteCount.toLong() > bound || bitmap.byteCount.toLong() > bound) {
            bitmap.recycle()
            error("Software bitmap allocation exceeded its pre-reserved bound")
        }
        return bitmap
    }
}
