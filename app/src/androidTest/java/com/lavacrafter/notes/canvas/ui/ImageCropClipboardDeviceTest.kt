// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.canvas.clipboard.CanvasClipboardWriter
import com.lavacrafter.notes.data.ImageCropRect
import com.lavacrafter.notes.data.ImageObjectData
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageCropClipboardDeviceTest {
    @Test fun croppedBmpExportsOnlyRetainedPixelsWithoutChangingOriginal() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("crop-bmp-", ".bmp", context.cacheDir)
        val output = File.createTempFile("crop-bmp-out-", ".png", context.cacheDir)
        try {
            val buffer = java.nio.ByteBuffer.allocate(54 + 8 * 4 * 3).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            buffer.put('B'.code.toByte()).put('M'.code.toByte()).putInt(buffer.capacity()).putInt(0).putInt(54)
            buffer.putInt(40).putInt(8).putInt(4).putShort(1).putShort(24).putInt(0).putInt(96)
                .putInt(0).putInt(0).putInt(0).putInt(0)
            repeat(4) { repeat(8) { x -> buffer.put(0).put(if (x >= 4) 255.toByte() else 0).put(if (x < 4) 255.toByte() else 0) } }
            val bytes = buffer.array()
            source.writeBytes(bytes)
            val image = ImageObjectData(1L, 0, 1L, source.path, 0f, 0f, 4f, 4f, 8, 4, crop = ImageCropRect(left = 0.5f))
            CanvasClipboardWriter(context).writeSnapshot(source, output, image)
            val copied = requireNotNull(BitmapFactory.decodeFile(output.path))
            try {
                assertEquals(4, copied.width)
                assertEquals(4, copied.height)
                for (x in 0..3) for (y in 0..3) assertEquals(Color.GREEN, copied.getPixel(x, y))
            } finally { copied.recycle() }
            org.junit.Assert.assertArrayEquals(bytes, source.readBytes())
            CanvasClipboardWriter(context).use { writer ->
                val copy = kotlinx.coroutines.runBlocking { writer.writeImage(1L, image, null).getOrThrow() }
                val original = File(copy.sourcePath)
                assertEquals("bmp", original.extension)
                org.junit.Assert.assertArrayEquals(bytes, original.readBytes())
                assertTrue(source.delete())
                assertTrue("cut must leave the internal clipboard original available", original.isFile)
                val restored = requireNotNull(BitmapFactory.decodeFile(original.path))
                try { assertEquals(8, restored.width); assertEquals(4, restored.height) }
                finally { restored.recycle() }
            }
        } finally { source.delete(); output.delete() }
    }

    @Test fun largePhotographCropUsesLessThan64MiBOfAdditionalHeap() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("large-crop-source-", ".png", context.cacheDir)
        val output = File.createTempFile("large-crop-output-", ".png", context.cacheDir)
        try {
            Bitmap.createBitmap(8000, 6000, Bitmap.Config.ARGB_8888).let { bitmap ->
                Canvas(bitmap).apply {
                    drawColor(Color.RED)
                    drawRect(4000f, 0f, 8000f, 6000f, Paint().apply { color = Color.GREEN })
                }
                source.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                bitmap.recycle()
            }
            System.gc()
            android.os.SystemClock.sleep(200)
            fun heapBytes(): Long = android.os.Debug.getNativeHeapAllocatedSize() +
                Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
            val baseline = heapBytes()
            val peak = java.util.concurrent.atomic.AtomicLong(baseline)
            val running = java.util.concurrent.atomic.AtomicBoolean(true)
            val sampler = kotlin.concurrent.thread(name = "clipboard-memory-sampler") {
                while (running.get()) {
                    peak.accumulateAndGet(heapBytes(), ::maxOf)
                    android.os.SystemClock.sleep(1)
                }
            }
            try {
                val image = ImageObjectData(1L, 0, 10L, source.path, 0f, 0f, 790f, 590f, 8000, 6000,
                    crop = ImageCropRect(left = 0.00625f, top = 0.008333333f, right = 0.99375f, bottom = 0.9916667f))
                CanvasClipboardWriter(context).writeSnapshot(source, output, image)
            } finally {
                running.set(false)
                sampler.join()
            }
            val delta = peak.get() - baseline
            android.util.Log.i("ClipboardMemory", "additionalHeapBytes=$delta")
            assertTrue("clipboard additional heap $delta must stay below 64 MiB", delta < 64L * 1024 * 1024)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(output.path, bounds)
            assertEquals(7900, bounds.outWidth)
            assertEquals(5900, bounds.outHeight)
            @Suppress("DEPRECATION")
            val decoder = android.graphics.BitmapRegionDecoder.newInstance(output.path, false)
            try {
                for ((x, color) in listOf(0 to Color.RED, 3948 to Color.RED, 3952 to Color.GREEN, 7899 to Color.GREEN)) {
                    val pixel = decoder.decodeRegion(android.graphics.Rect(x, 127, x + 1, 129), null)
                    try { assertEquals(color, pixel.getPixel(0, 0)); assertEquals(color, pixel.getPixel(0, 1)) }
                    finally { pixel.recycle() }
                }
            } finally { decoder.recycle() }
        } finally { source.delete(); output.delete() }
    }

    @Test fun fractionalCropMatchesWholeBitmapReferenceAcrossStripBoundaries() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("fractional-crop-source-", ".png", context.cacheDir)
        val output = File.createTempFile("fractional-crop-output-", ".png", context.cacheDir)
        val original = Bitmap.createBitmap(1100, 700, Bitmap.Config.ARGB_8888)
        try {
            val pixels = IntArray(original.width * original.height) { index ->
                val x = index % original.width
                val y = index / original.width
                Color.argb(128 + y % 128, x % 256, y % 256, (x + y) % 256)
            }
            original.setPixels(pixels, 0, original.width, 0, 0, original.width, original.height)
            source.outputStream().use { assertTrue(original.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val crop = ImageCropRect(0.12345f, 0.11111f, 0.92345f, 0.91111f)
            val image = ImageObjectData(1L, 0, 10L, source.path, 0f, 0f, 100f, 70f, 1100, 700, crop = crop)
            CanvasClipboardWriter(context).writeSnapshot(source, output, image)
            val copied = BitmapFactory.decodeFile(output.path)
            val expected = Bitmap.createBitmap(copied.width, copied.height, Bitmap.Config.ARGB_8888)
            try {
                val sx = copied.width / (crop.width * original.width)
                val sy = copied.height / (crop.height * original.height)
                Canvas(expected).drawBitmap(original, null, android.graphics.RectF(
                    -crop.left * original.width * sx, -crop.top * original.height * sy,
                    (original.width - crop.left * original.width) * sx,
                    (original.height - crop.top * original.height) * sy), Paint(Paint.FILTER_BITMAP_FLAG))
                for (y in 0 until copied.height) for (x in 0 until copied.width) {
                    val actualPixel = copied.getPixel(x, y)
                    val expectedPixel = expected.getPixel(x, y)
                    for (shift in intArrayOf(0, 8, 16, 24)) {
                        assertTrue("pixel ($x,$y), channel $shift differs",
                            kotlin.math.abs((actualPixel ushr shift and 255) - (expectedPixel ushr shift and 255)) <= 2)
                    }
                }
            } finally { copied.recycle(); expected.recycle() }
        } finally { original.recycle(); source.delete(); output.delete() }
    }

    @Test fun clipboardFileExcludesHiddenPixelsAndPreservesAlphaWithoutBakingRotationOrMask() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("crop-source-", ".png", context.cacheDir)
        val output = File.createTempFile("crop-output-", ".png", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(100, 60, Bitmap.Config.ARGB_8888)
            val retainedColor = Color.argb(128, 0, 255, 0)
            Canvas(bitmap).apply {
                drawColor(Color.RED)
                drawRect(50f, 0f, 100f, 60f, Paint().apply {
                    color = retainedColor
                    xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC)
                })
            }
            source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            val image = ImageObjectData(1L, 0, 10L, source.path, 0f, 0f, 25f, 30f, 100, 60,
                rotationDegrees = 45f, crop = ImageCropRect(left = 0.5f))
            CanvasClipboardWriter(context).writeSnapshot(source, output, image)
            val copied = BitmapFactory.decodeFile(output.path)
            try {
                assertEquals(50, copied.width)
                assertEquals(60, copied.height)
                assertEquals(retainedColor, copied.getPixel(0, 20))
                assertEquals(retainedColor, copied.getPixel(49, 20))
            } finally { copied.recycle() }
        } finally {
            source.delete()
            output.delete()
        }
    }
}
