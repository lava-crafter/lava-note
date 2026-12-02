// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.ink.image.ImageBitmapDecoder
import com.lavacrafter.notes.ink.image.ImageDecodeResult
import com.lavacrafter.notes.ink.image.ImageRasterRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FileImageObjectRendererTest {
    @Test fun cropKeepsSourcePixelsAtTheirOriginalPositionAndRequestsFullSourceDensity() {
        var requestedDimension = 0
        val decoder = ImageBitmapDecoder { request ->
            requestedDimension = request.key.bucket.maxDimensionPx
            val bitmap = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
            Canvas(bitmap).apply {
                drawColor(Color.RED)
                drawRect(200f, 0f, 400f, 200f, android.graphics.Paint().apply { color = Color.GREEN })
            }
            ImageDecodeResult.Success(bitmap, 400, 200, isFullSource = true)
        }
        val target = Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888)
        val image = ImageObjectData(
            1L, 0, 10L, "images/crop.png", 300f, 100f, 200f, 200f, 400, 200,
            crop = com.lavacrafter.notes.data.ImageCropRect(left = 0.5f),
        )
        FileImageObjectRenderer(decoder).renderImage(Canvas(target), image, 7L, null, 0f, scale = 1f)
        assertEquals(Color.TRANSPARENT, target.getPixel(200, 200))
        assertEquals(Color.GREEN, target.getPixel(400, 200))
        assertEquals(Color.TRANSPARENT, target.getPixel(510, 200))
        assertTrue(requestedDimension >= 400)
    }

    @Test fun rotatedCropClipsInImageCoordinates() {
        val decoder = ImageBitmapDecoder {
            val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
            ImageDecodeResult.Success(bitmap, 100, 100, isFullSource = true)
        }
        val target = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        val image = ImageObjectData(1L, 0, 10L, "a.png", 75f, 100f, 50f, 100f, 100, 100,
            rotationDegrees = 90f, crop = com.lavacrafter.notes.data.ImageCropRect(left = 0.5f))
        FileImageObjectRenderer(decoder).renderImage(Canvas(target), image, 7L, null, 0f, scale = 1f)
        assertEquals(Color.BLUE, target.getPixel(100, 150))
        assertEquals(Color.TRANSPARENT, target.getPixel(100, 110))
    }

    @Test
    fun decodedBitmapIsRecycledAfterSynchronousOffscreenDraw() {
        lateinit var decoded: Bitmap
        val decoder = ImageBitmapDecoder { request: ImageRasterRequest ->
            decoded = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.MAGENTA)
            }
            ImageDecodeResult.Success(decoded, 32, 32, isFullSource = true)
        }
        val target = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)

        FileImageObjectRenderer(decoder).renderImage(
            canvas = Canvas(target),
            imageObject = ImageObjectData(
                id = 1L,
                pageIndex = 0,
                sourcePath = "images/export.png",
                xOnPage = 0f,
                yOnPage = 0f,
                width = 32f,
                height = 32f,
            ),
            noteId = 7L,
            fileStore = null,
            pageTopPx = 0f,
            scale = 1f,
        )

        assertEquals(Color.MAGENTA, target.getPixel(16, 16))
        assertTrue(decoded.isRecycled)
    }
}
