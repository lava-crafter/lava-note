// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import android.graphics.Canvas

/** A software Canvas owns a separate native reference to its bitmap's pixel storage. */
internal inline fun <T> withBitmapCanvas(bitmap: Bitmap, draw: (Canvas) -> T): T {
    val canvas = Canvas(bitmap)
    try {
        return draw(canvas)
    } finally {
        // recycle() on Bitmap alone cannot drop the SkCanvas device's pixel reference.
        // Detach after drawing, before publishing/recycling; never touch a View's HW canvas.
        canvas.setBitmap(null)
    }
}
