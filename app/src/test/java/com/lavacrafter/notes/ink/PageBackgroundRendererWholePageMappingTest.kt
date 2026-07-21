package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import android.graphics.RectF
import com.lavacrafter.notes.ink.pdf.PdfBitmapSnapshot
import com.lavacrafter.notes.ink.pdf.PdfPageIdentity
import com.lavacrafter.notes.ink.pdf.PdfRenderQuality
import com.lavacrafter.notes.ink.pdf.PdfRenderScalePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PageBackgroundRendererWholePageMappingTest {
    @Test
    fun wholePageMappingUsesStableFloorCeilCoverage() {
        val snapshot = wholePageSnapshot(scale = 1f, width = 100, height = 100)
        val pageRect = RectF(0f, 0f, 100f, 100f)

        val first = resolveWholePageBitmapDrawMapping(snapshot, pageRect, RectF(10.2f, 20.4f, 30.2f, 40.4f))
        val second = resolveWholePageBitmapDrawMapping(snapshot, pageRect, RectF(10.8f, 20.9f, 30.8f, 40.9f))

        assertNotNull(first)
        assertNotNull(second)
        assertEquals(10, first!!.srcRect.left)
        assertEquals(10, second!!.srcRect.left)
        assertEquals(31, first.srcRect.right)
        assertEquals(31, second.srcRect.right)
        assertEquals(10.2f, first.destinationRect.left, 0.0001f)
        assertEquals(10.8f, second.destinationRect.left, 0.0001f)
    }

    @Test
    fun wholePageMappingClampsOutsidePageWithoutBlankGap() {
        val snapshot = wholePageSnapshot(scale = 2f, width = 200, height = 200)
        val pageRect = RectF(50f, 60f, 150f, 160f)

        val mapping = resolveWholePageBitmapDrawMapping(
            snapshot = snapshot,
            pageRect = pageRect,
            destinationRect = RectF(45f, 55f, 80f, 90f),
        )

        assertNotNull(mapping)
        assertEquals(0, mapping!!.srcRect.left)
        assertEquals(0, mapping.srcRect.top)
        assertEquals(50f, mapping.destinationRect.left, 0.0001f)
        assertEquals(60f, mapping.destinationRect.top, 0.0001f)
    }

    @Test
    fun nonWholePageSnapshotDoesNotUseWholePageMapping() {
        val snapshot = PdfBitmapSnapshot(
            cacheKey = com.lavacrafter.notes.ink.pdf.PdfBitmapCacheKey(
                identity = PdfPageIdentity(noteId = 1L, sourcePath = "doc.pdf", pageIndex = 0),
                widthPx = 50,
                heightPx = 50,
                quality = PdfRenderQuality.HIGH,
                scaleBucket = 2f,
                isWholePage = false,
            ),
            bitmap = Bitmap.createBitmap(50, 50, Bitmap.Config.ARGB_8888),
            renderWidthPx = 50,
            renderHeightPx = 50,
            createdAtUptimeMs = 0L,
        )

        assertNull(resolveWholePageBitmapDrawMapping(snapshot, RectF(0f, 0f, 100f, 100f), RectF(0f, 0f, 20f, 20f)))
    }

    @Test
    fun oversizedWholePageMappingUsesEffectiveScaleForFullPageCoverage() {
        val renderSize = PdfRenderScalePolicy.fitWholePage(12_000f, 6_000f, requestedScale = 1f)
        val snapshot = wholePageSnapshot(
            scale = renderSize.scale,
            width = renderSize.widthPx,
            height = renderSize.heightPx,
        )
        val pageRect = RectF(0f, 0f, 12_000f, 6_000f)

        val mapping = resolveWholePageBitmapDrawMapping(snapshot, pageRect, pageRect)

        assertNotNull(mapping)
        assertEquals(8192, mapping!!.srcRect.width())
        assertEquals(4096, mapping.srcRect.height())
        assertEquals(pageRect, mapping.destinationRect)
    }

    private fun wholePageSnapshot(scale: Float, width: Int, height: Int): PdfBitmapSnapshot {
        return PdfBitmapSnapshot(
            cacheKey = com.lavacrafter.notes.ink.pdf.PdfBitmapCacheKey(
                identity = PdfPageIdentity(noteId = 1L, sourcePath = "doc.pdf", pageIndex = 0),
                widthPx = width,
                heightPx = height,
                quality = PdfRenderQuality.MEDIUM,
                scaleBucket = scale,
                isWholePage = true,
            ),
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888),
            renderWidthPx = width,
            renderHeightPx = height,
            createdAtUptimeMs = 0L,
        )
    }
}
