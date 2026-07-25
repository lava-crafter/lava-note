package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class PdfSourceRevisionTest {
    @Test
    fun bitmapCacheKeyCarriesCurrentRasterSchemaVersion() {
        val key = PdfBitmapCacheKey(
            identity = PdfPageIdentity(1L, "doc.pdf", 0),
            widthPx = 100,
            heightPx = 100,
            quality = PdfRenderQuality.LOW,
            scaleBucket = 0.5f,
            isWholePage = true,
        )

        assertEquals(PDF_BITMAP_CACHE_VERSION, key.cacheVersion)
        assertEquals(2, key.cacheVersion)
    }

    @Test
    fun cacheKeyChangesWhenSamePathSourceRevisionChanges() {
        val identity = PdfPageIdentity(1L, "doc.pdf", 0)
        val first = PdfBitmapCacheKey(
            identity = identity,
            sourceRevision = PdfSourceRevision("/tmp/doc.pdf", 10L, 100L),
            widthPx = 100,
            heightPx = 100,
            quality = PdfRenderQuality.HIGH,
            scaleBucket = 1f,
            isWholePage = false,
        )
        val second = first.copy(sourceRevision = PdfSourceRevision("/tmp/doc.pdf", 20L, 200L))

        assertNotEquals(first, second)
    }

    @Test
    fun renderRequestCarriesFileRevisionIntoCacheKey() {
        val file = File.createTempFile("pdf-revision", ".pdf")
        try {
            file.writeBytes(byteArrayOf(1, 2, 3))
            val request = PdfRenderRequest(
                identity = PdfPageIdentity(1L, file.absolutePath, 0),
                sourceFile = file,
                widthPx = 10,
                heightPx = 10,
                quality = PdfRenderQuality.HIGH,
                scaleBucket = 1f,
                visible = true,
                nearVisible = true,
            )

            assertNotEquals(PdfSourceRevision.unversioned(file.absolutePath), request.cacheKey().sourceRevision)
        } finally {
            file.delete()
        }
    }
}
