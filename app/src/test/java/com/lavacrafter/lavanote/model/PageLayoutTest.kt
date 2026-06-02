package com.lavacrafter.notes.model

import android.graphics.RectF
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageContentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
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

    @Test
    fun returnsOnlyPagesIntersectingViewport() {
        val layout = PageLayout.build(
            pageContents = emptyList(),
            defaultPageWidthPx = 100f,
            defaultPageHeightPx = 100f,
            pageGapPx = 10f,
            minimumPageCount = 5,
        )

        val visible = layout.visiblePageSpecs(RectF(0f, 95f, 100f, 225f)).map { it.index }

        assertEquals(listOf(0, 1, 2), visible)
    }

    @Test
    fun nearestPageSpecUsesGapNeighbors() {
        val layout = PageLayout.build(
            pageContents = emptyList(),
            defaultPageWidthPx = 100f,
            defaultPageHeightPx = 100f,
            pageGapPx = 20f,
            minimumPageCount = 2,
        )

        assertEquals(0, layout.nearestPageSpecForCanvasY(105f)?.index)
        assertEquals(1, layout.nearestPageSpecForCanvasY(115f)?.index)
    }

    @Test
    fun standardPageUsesOwnStoredSize() {
        val layout = PageLayout.build(
            pageContents = listOf(
                PageContentData(
                    pageIndex = 0,
                    type = PageContentType.STANDARD,
                    pageWidthPx = 640f,
                    pageHeightPx = 960f,
                )
            ),
            defaultPageWidthPx = 794f,
            defaultPageHeightPx = 1123f,
            pageGapPx = 18f,
        )

        val page = requireNotNull(layout.pageSpec(0))
        assertEquals(640f, page.widthPx, 0.001f)
        assertEquals(960f, page.heightPx, 0.001f)
    }

    @Test
    fun pdfPageUsesSourceSizeWhenStoredPageSizeMissing() {
        val layout = PageLayout.build(
            pageContents = listOf(
                PageContentData(
                    pageIndex = 0,
                    type = PageContentType.PDF,
                    sourcePageWidth = 595f,
                    sourcePageHeight = 842f,
                )
            ),
            defaultPageWidthPx = 794f,
            defaultPageHeightPx = 1123f,
            pageGapPx = 18f,
        )

        val page = requireNotNull(layout.pageSpec(0))
        assertEquals(595f, page.widthPx, 0.001f)
        assertEquals(842f, page.heightPx, 0.001f)
    }

    @Test
    fun canonicalPageContentsPreservesStandardStoredSize() {
        val canonical = PageLayout.canonicalPageContents(
            pageContents = listOf(
                PageContentData(
                    pageIndex = 0,
                    type = PageContentType.STANDARD,
                    sourcePath = "stale.pdf",
                    sourcePageWidth = 595f,
                    sourcePageHeight = 842f,
                    pageWidthPx = 700f,
                    pageHeightPx = 900f,
                )
            )
        )

        val page = canonical.single()
        assertEquals(700f, page.pageWidthPx, 0.001f)
        assertEquals(900f, page.pageHeightPx, 0.001f)
        assertNull(page.sourcePath)
        assertEquals(0f, page.sourcePageWidth, 0.001f)
        assertEquals(0f, page.sourcePageHeight, 0.001f)
    }

    @Test
    fun missingPagesUseFallbackDefaultSize() {
        val layout = PageLayout.build(
            pageContents = listOf(
                PageContentData(pageIndex = 2, type = PageContentType.STANDARD)
            ),
            defaultPageWidthPx = 794f,
            defaultPageHeightPx = 1123f,
            pageGapPx = 18f,
            minimumPageCount = 3,
        )

        val firstPage = requireNotNull(layout.pageSpec(0))
        val secondPage = requireNotNull(layout.pageSpec(1))
        assertEquals(794f, firstPage.widthPx, 0.001f)
        assertEquals(1123f, firstPage.heightPx, 0.001f)
        assertEquals(794f, secondPage.widthPx, 0.001f)
        assertEquals(1123f, secondPage.heightPx, 0.001f)
    }

    @Test
    fun legacyDocumentHeightDoesNotBecomeSinglePageHeight() {
        val layout = PageLayout.build(
            pageContents = emptyList(),
            defaultPageWidthPx = 794f,
            defaultPageHeightPx = 1123f,
            pageGapPx = 18f,
            legacyDocumentHeightPx = 5600f,
            legacyPageHeightPx = 1123f,
        )

        assertFalse(layout.pageSpecs.any { it.heightPx == 5600f })
        assertEquals(1123f, requireNotNull(layout.pageSpec(0)).heightPx, 0.001f)
    }
}
