package com.lavacrafter.notes.canvas.input

import android.graphics.Color
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageContentType
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasInputEnvironmentTest {
    @Test
    fun resolvePageRectUsesCenteredPageLayoutGeometry() {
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

        val pageRect = testEnvironment(pageLayout = layout).resolvePageRect(pageSpec)

        assertEquals(99.5f, pageRect.left, 0.001f)
        assertEquals(694.5f, pageRect.right, 0.001f)
        assertEquals(pageSpec.topPx, pageRect.top, 0.001f)
        assertEquals(pageSpec.bottomPx, pageRect.bottom, 0.001f)
    }

    @Test
    fun resolvePageRectFallsBackToPageSpecBoundsWithoutLayout() {
        val pageSpec = PageSpec(
            index = 0,
            topPx = 0f,
            bottomPx = 600f,
            widthPx = 400f,
            heightPx = 600f,
            content = PageContentData(pageIndex = 0),
        )

        val pageRect = testEnvironment(pageLayout = null).resolvePageRect(pageSpec)

        assertEquals(0f, pageRect.left, 0.001f)
        assertEquals(0f, pageRect.top, 0.001f)
        assertEquals(400f, pageRect.right, 0.001f)
        assertEquals(600f, pageRect.bottom, 0.001f)
    }

    @Test
    fun resolveInputAcceptRectAddsBrushAwareMargin() {
        val pageRect = android.graphics.RectF(100f, 200f, 500f, 800f)

        val inputRect = testEnvironment(
            brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 10f),
            scale = 2f,
        ).resolveInputAcceptRect(pageRect)

        assertEquals(80f, inputRect.left, 0.001f)
        assertEquals(180f, inputRect.top, 0.001f)
        assertEquals(520f, inputRect.right, 0.001f)
        assertEquals(820f, inputRect.bottom, 0.001f)
    }

    private fun testEnvironment(
        pageLayout: PageLayout? = null,
        brush: Brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
        scale: Float = 1f,
    ): CanvasInputEnvironment {
        return CanvasInputEnvironment(
            viewportTransformProvider = { CanvasViewportTransform(scale = scale, offsetX = 0f, offsetY = 0f) },
            currentCanvasScale = { scale },
            currentPageLayout = { pageLayout },
            currentDocumentHeightPx = { pageLayout?.documentHeightPx },
            currentViewportWidthPx = { 1080f },
            currentViewportHeightPx = { 1920f },
            canvasConfig = { CanvasConfig() },
            resolvePageSpecForPoint = { null },
            displayRefreshRate = { 120f },
            currentBrush = { brush },
            currentStrokeUnitLengthCm = { 0.1f },
            selectedToolType = { ToolType.PEN },
            palmRejectionEnabled = { false },
        )
    }
}
