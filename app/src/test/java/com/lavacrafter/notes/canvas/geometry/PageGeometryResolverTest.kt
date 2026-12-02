// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.geometry

import android.graphics.Color
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageContentType
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PageGeometryResolverTest {
    @Test
    fun resolvePageGeometryUsesCenteredPdfPageRect() {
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
        val pageSpec = requireNotNull(layout.pageSpec(1))

        val geometry = testResolver(pageLayout = layout).resolvePageGeometry(pageSpec)

        assertEquals(1, geometry.pageIndex)
        assertEquals(99.5f, geometry.visualPageRect.left, 0.001f)
        assertEquals(694.5f, geometry.visualPageRect.right, 0.001f)
        assertEquals(pageSpec.topPx, geometry.visualPageRect.top, 0.001f)
        assertEquals(pageSpec.bottomPx, geometry.visualPageRect.bottom, 0.001f)
    }

    @Test
    fun resolvePageGeometryFallsBackToLegacyRectWithoutLayout() {
        val pageSpec = PageSpec(
            index = 2,
            topPx = 600f,
            bottomPx = 1200f,
            widthPx = 400f,
            heightPx = 600f,
            content = PageContentData(pageIndex = 2),
        )

        val geometry = testResolver(pageLayout = null).resolvePageGeometry(pageSpec)

        assertEquals(0f, geometry.visualPageRect.left, 0.001f)
        assertEquals(600f, geometry.visualPageRect.top, 0.001f)
        assertEquals(400f, geometry.visualPageRect.right, 0.001f)
        assertEquals(1200f, geometry.visualPageRect.bottom, 0.001f)
    }

    @Test
    fun resolvePageGeometryExpandsInputRectByBrushMargin() {
        val pageSpec = PageSpec(
            index = 0,
            topPx = 200f,
            bottomPx = 800f,
            widthPx = 400f,
            heightPx = 600f,
            content = PageContentData(pageIndex = 0),
        )

        val geometry = testResolver(
            pageLayout = null,
            brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 10f),
            scale = 2f,
        ).resolvePageGeometry(pageSpec)

        assertEquals(-20f, geometry.inputAcceptRect.left, 0.001f)
        assertEquals(180f, geometry.inputAcceptRect.top, 0.001f)
        assertEquals(420f, geometry.inputAcceptRect.right, 0.001f)
        assertEquals(820f, geometry.inputAcceptRect.bottom, 0.001f)
    }

    @Test
    fun resolveInputAcceptRectUsesScaleAwareMinimumMargin() {
        val resolver = testResolver(scale = 0.5f)

        val inputRect = resolver.resolveInputAcceptRect(android.graphics.RectF(10f, 20f, 110f, 220f))

        assertEquals(-38f, inputRect.left, 0.001f)
        assertEquals(-28f, inputRect.top, 0.001f)
        assertEquals(158f, inputRect.right, 0.001f)
        assertEquals(268f, inputRect.bottom, 0.001f)
    }

    @Test
    fun resolvePageSpecForDocumentPointReturnsNullOutsideFallbackBounds() {
        val resolver = testResolver(
            pageLayout = null,
            canvasConfig = CanvasConfig(),
        )

        val pageSpec = resolver.resolvePageSpecForDocumentPoint(androidx.compose.ui.geometry.Offset(10f, 10f))

        assertNull(pageSpec)
    }

    private fun testResolver(
        pageLayout: PageLayout? = null,
        brush: Brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
        scale: Float = 1f,
        canvasConfig: CanvasConfig = CanvasConfig(),
    ): PageGeometryResolver {
        return PageGeometryResolver(
            pageLayoutProvider = { pageLayout },
            currentDocumentHeightPxProvider = { pageLayout?.documentHeightPx },
            canvasConfigProvider = { canvasConfig },
            currentScaleProvider = { scale },
            currentBrushProvider = { brush },
        )
    }
}
