package com.lavacrafter.notes.ink.pdf

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfLowOverviewCachePolicyTest {
    private val identity = PdfPageIdentity(noteId = 7L, sourcePath = "source.pdf", pageIndex = 2)
    private val revision = PdfSourceRevision("/tmp/source.pdf", 42L, 99L)

    @Test
    fun lowWholePageReusesSameRevisionSnapshotDespiteRequestedDimensions() {
        val request = request(PdfRenderQuality.LOW, width = 800, height = 1_000, scale = 0.75f)
        val cached = key(PdfRenderQuality.LOW, width = 512, height = 640, scale = 0.4f)

        assertTrue(PdfLowOverviewCachePolicy.hasReusableFallback(request, listOf(cached)))
    }

    @Test
    fun lowWholePageDoesNotReuseTooSmallOrDifferentRevisionAndNeverBlocksMediumUpgrade() {
        val low = request(PdfRenderQuality.LOW, width = 800, height = 1_000, scale = 0.75f)
        val medium = request(PdfRenderQuality.MEDIUM, width = 800, height = 1_000, scale = 1f)
        val tooSmall = key(PdfRenderQuality.LOW, width = 400, height = 500, scale = 0.29f)
        val threshold = key(PdfRenderQuality.LOW, width = 400, height = 500, scale = 0.3f)
        val stale = key(PdfRenderQuality.LOW, width = 512, height = 640, scale = 0.6f).copy(
            sourceRevision = revision.copy(lastModified = 100L),
        )
        val reusable = key(PdfRenderQuality.LOW, width = 512, height = 640, scale = 0.6f)

        assertTrue(PdfLowOverviewCachePolicy.hasReusableFallback(low, listOf(threshold)))
        assertFalse(PdfLowOverviewCachePolicy.hasReusableFallback(low, listOf(tooSmall, stale)))
        assertFalse(PdfLowOverviewCachePolicy.hasReusableFallback(medium, listOf(reusable)))
    }

    private fun request(quality: PdfRenderQuality, width: Int, height: Int, scale: Float): PdfRenderRequest {
        return PdfRenderRequest(
            identity = identity,
            sourceFile = File("/tmp/source.pdf"),
            sourceRevision = revision,
            widthPx = width,
            heightPx = height,
            quality = quality,
            scaleBucket = scale,
            visible = false,
            nearVisible = true,
            isWholePage = true,
        )
    }

    private fun key(quality: PdfRenderQuality, width: Int, height: Int, scale: Float): PdfBitmapCacheKey {
        return PdfBitmapCacheKey(
            identity = identity,
            sourceRevision = revision,
            widthPx = width,
            heightPx = height,
            quality = quality,
            scaleBucket = scale,
            isWholePage = true,
        )
    }
}
