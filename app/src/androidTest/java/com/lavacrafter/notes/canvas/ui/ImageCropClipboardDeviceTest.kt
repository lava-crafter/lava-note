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
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageCropClipboardDeviceTest {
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
