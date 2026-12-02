// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BitmapCanvasLifetimeDeviceTest {
    @Test fun nativePixelReferenceSurvivesBitmapRecycleUntilCanvasDetachWithoutGc() {
        val canvases = ArrayList<Canvas>()
        val bitmaps = ArrayList<Bitmap>()
        val bytes = 4L * 2048 * 2048 * 4
        try {
            repeat(4) {
                val bitmap = Bitmap.createBitmap(2048, 2048, Bitmap.Config.ARGB_8888)
                bitmaps += bitmap
                canvases += Canvas(bitmap).apply { drawColor(Color.RED) }
            }
            bitmaps.forEach { it.recycle() }
            val stillAttached = Debug.getNativeHeapAllocatedSize()
            canvases.forEach { it.setBitmap(null) }
            val detached = Debug.getNativeHeapAllocatedSize()
            assertTrue("live native Canvas must release its retained pixels on detach: attached=$stillAttached detached=$detached bytes=$bytes",
                stillAttached - detached >= bytes * 3 / 4)
        } finally {
            canvases.forEach { it.setBitmap(null) }
            bitmaps.forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    @Test fun productionScopeDetachesAfterSuccessAndExceptionWithoutRecyclingOutput() {
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        lateinit var captured: Canvas
        try {
            val value = withBitmapCanvas(bitmap) { canvas ->
                captured = canvas
                canvas.drawColor(Color.RED)
                19
            }
            assertEquals(19, value)
            assertEquals(0, captured.width)
            assertFalse(bitmap.isRecycled)
            assertEquals(Color.RED, bitmap.getPixel(16, 16))
            try {
                withBitmapCanvas(bitmap) { canvas ->
                    captured = canvas
                    canvas.drawColor(Color.BLUE)
                    throw IllegalArgumentException("cancelled draw")
                }
                throw AssertionError("draw exception must propagate")
            } catch (_: IllegalArgumentException) { }
            assertEquals(0, captured.width)
            assertFalse(bitmap.isRecycled)
            assertEquals(Color.BLUE, bitmap.getPixel(16, 16))
        } finally { bitmap.recycle() }
    }
}
