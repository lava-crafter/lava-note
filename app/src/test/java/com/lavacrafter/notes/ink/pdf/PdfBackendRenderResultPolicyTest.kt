package com.lavacrafter.notes.ink.pdf

import android.graphics.Bitmap
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfBackendRenderResultPolicyTest {
    @Test
    fun staleNativeSuccessIsDiscardedAndRecycled() {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)

        val result = PdfBackendRenderResultPolicy.discardIfStale(
            PdfBackendRenderResult.Success(bitmap),
            isCurrent = false,
        )

        assertSame(PdfBackendRenderResult.StaleOrCanceled, result)
        assertTrue(bitmap.isRecycled)
    }
}
