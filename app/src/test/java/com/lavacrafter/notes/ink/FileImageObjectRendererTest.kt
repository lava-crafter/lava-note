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
