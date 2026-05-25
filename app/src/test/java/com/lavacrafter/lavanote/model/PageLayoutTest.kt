package com.lavacrafter.notes.model

import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageContentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class PageLayoutTest {
    @Test
    fun centersNarrowPdfPagesWithinDocumentWidth() {
        val layout = PageLayout.build(
            pageContents = listOf(
                PageContentData(pageIndex = 0, type = PageContentType.STANDARD),
                PageContentData(
                    pageIndex = 1,
                    type = PageContentType.PDF,
                    sourcePageWidth = 595f,
                    sourcePageHeight = 842f,
                ),
            ),
            defaultPageWidthPx = 794f,
            defaultPageHeightPx = 1123f,
            pageGapPx = 18f,
        )

        val pdfPage = requireNotNull(layout.pageSpec(1))
        val pageRect = layout.pageRect(pdfPage)

        assertEquals(794f, layout.documentWidthPx, 0.001f)
        assertEquals(99.5f, layout.pageLeft(pdfPage), 0.001f)
        assertEquals(99.5f, pageRect.left, 0.001f)
        assertEquals(694.5f, pageRect.right, 0.001f)
    }

    @Test
    fun ignoresCenteredPageLeftMarginDuringHitTest() {
        val layout = PageLayout.build(
            pageContents = listOf(
                PageContentData(pageIndex = 0, type = PageContentType.STANDARD),
                PageContentData(
                    pageIndex = 1,
                    type = PageContentType.PDF,
                    sourcePageWidth = 595f,
                    sourcePageHeight = 842f,
                ),
            ),
            defaultPageWidthPx = 794f,
            defaultPageHeightPx = 1123f,
            pageGapPx = 18f,
        )

        val pdfPage = requireNotNull(layout.pageSpec(1))
        val pageY = pdfPage.topPx + 24f

        assertNull(layout.pageSpecForCanvasPoint(50f, pageY))
        assertSame(pdfPage, layout.pageSpecForCanvasPoint(layout.pageLeft(pdfPage) + 24f, pageY))
    }
}
