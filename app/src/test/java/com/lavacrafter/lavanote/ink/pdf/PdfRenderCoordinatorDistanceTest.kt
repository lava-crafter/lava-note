package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfRenderCoordinatorDistanceTest {
    @Test
    fun canvasPageDistanceUsesCanvasPageIndices() {
        assertEquals(0f, canvasPageDistance(requestCanvasPageIndex = 16190, currentCanvasPageIndex = 16190))
        assertEquals(1f, canvasPageDistance(requestCanvasPageIndex = 16189, currentCanvasPageIndex = 16190))
        assertEquals(2f, canvasPageDistance(requestCanvasPageIndex = 16192, currentCanvasPageIndex = 16190))
    }

    @Test
    fun renderRequestCanCarryCanvasPageIndexIndependentOfPdfSourcePageIndex() {
        val request = PdfRenderRequest(
            identity = PdfPageIdentity(noteId = 1L, sourcePath = "doc.pdf", pageIndex = 1018),
            sourceFile = java.io.File("/tmp/doc.pdf"),
            canvasPageIndex = 16190,
            widthPx = 100,
            heightPx = 100,
            quality = PdfRenderQuality.MEDIUM,
            scaleBucket = 1f,
            visible = true,
            nearVisible = true,
        )

        assertEquals(1018, request.identity.pageIndex)
        assertEquals(16190, request.canvasPageIndex)
    }
}
