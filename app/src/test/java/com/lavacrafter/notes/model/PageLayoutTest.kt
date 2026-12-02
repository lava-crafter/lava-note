// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.model

import android.graphics.RectF
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageContentType
import com.lavacrafter.notes.data.PageSizeData
import org.junit.Assert.assertEquals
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
    fun preservesStableIdsWhileDerivingIndexesFromListOrder() {
        val layout = PageLayout.build(
            pageContents = listOf(
                PageContentData(pageId = 42L, pageIndex = 9),
                PageContentData(pageId = 7L, pageIndex = 1),
            ),
            defaultPageWidthPx = 794f,
            defaultPageHeightPx = 1123f,
            pageGapPx = 18f,
        )

        assertEquals(0, layout.pageIndexForId(42L))
        assertEquals(1, layout.pageIndexForId(7L))
        assertEquals(42L, layout.pageIdForIndex(0))
        assertSame(layout.pageSpec(1), layout.pageSpecById(7L))
    }

    @Test
    fun usesIndependentPerPageSizes() {
        val layout = PageLayout.build(
            pageContents = listOf(
                PageContentData(pageId = 1L, pageSize = PageSizeData(400f, 600f)),
                PageContentData(pageId = 2L, pageSize = PageSizeData(800f, 300f)),
            ),
            defaultPageWidthPx = 794f,
            defaultPageHeightPx = 1123f,
            pageGapPx = 20f,
        )

        assertEquals(400f, requireNotNull(layout.pageSpec(0)).widthPx, 0.001f)
        assertEquals(600f, requireNotNull(layout.pageSpec(0)).heightPx, 0.001f)
        assertEquals(620f, requireNotNull(layout.pageSpec(1)).topPx, 0.001f)
        assertEquals(800f, layout.documentWidthPx, 0.001f)
    }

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
}
