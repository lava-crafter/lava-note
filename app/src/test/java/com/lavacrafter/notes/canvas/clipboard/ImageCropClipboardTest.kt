// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.clipboard

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.lavacrafter.notes.data.ImageCropRect
import com.lavacrafter.notes.data.ImageObjectData
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageCropClipboardTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun systemClipboardSnapshotUsesCropDimensionsAndLeavesSourceUnchanged() {
        val source = temporary.newFile("source.png")
        val original = Bitmap.createBitmap(100, 60, Bitmap.Config.ARGB_8888)
        Canvas(original).apply {
            drawColor(Color.RED)
            drawRect(50f, 0f, 100f, 60f, Paint().apply { color = Color.GREEN })
        }
        source.outputStream().use { original.compress(Bitmap.CompressFormat.PNG, 100, it) }
        original.recycle()
        val output = temporary.newFile("clipboard.png")
        val image = ImageObjectData(1L, 0, 10L, source.path, 0f, 0f, 25f, 30f, 100, 60,
            rotationDegrees = 45f, crop = ImageCropRect(left = 0.5f))
        CanvasClipboardWriter(RuntimeEnvironment.getApplication()).writeSnapshot(source, output, image)
        val bitmap = BitmapFactory.decodeFile(output.path)
        assertEquals(50, bitmap.width)
        assertEquals(60, bitmap.height)
        bitmap.recycle()
        assertEquals(100, BitmapFactory.Options().also {
            it.inJustDecodeBounds = true
            BitmapFactory.decodeFile(source.path, it)
        }.outWidth)
    }
}
