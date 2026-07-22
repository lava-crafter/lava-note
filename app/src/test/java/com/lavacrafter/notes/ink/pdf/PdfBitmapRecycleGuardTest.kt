package com.lavacrafter.notes.ink.pdf

import android.graphics.Bitmap
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfBitmapRecycleGuardTest {
    @Test
    fun retiredBitmapIsKeptAliveUntilDrawPassCloses() {
        val guard = PdfBitmapRecycleGuard()
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val drawPass = guard.acquireDrawPass()

        guard.retire(bitmap)

        assertFalse(bitmap.isRecycled)
        drawPass.close()
        assertTrue(bitmap.isRecycled)
    }

    @Test
    fun nestedDrawPassesDelayRecycleUntilLastPassCloses() {
        val guard = PdfBitmapRecycleGuard()
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val first = guard.acquireDrawPass()
        val second = guard.acquireDrawPass()

        guard.retire(bitmap)
        first.close()

        assertFalse(bitmap.isRecycled)
        second.close()
        assertTrue(bitmap.isRecycled)
    }

    @Test
    fun closingDrawPassTwiceIsSafe() {
        val guard = PdfBitmapRecycleGuard()
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val drawPass = guard.acquireDrawPass()

        guard.retire(bitmap)
        drawPass.close()
        drawPass.close()

        assertTrue(bitmap.isRecycled)
    }
}
