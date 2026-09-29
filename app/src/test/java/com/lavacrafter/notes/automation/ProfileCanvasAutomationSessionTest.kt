package com.lavacrafter.notes.automation

import android.graphics.RectF
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProfileCanvasAutomationSessionTest {
    private val layout = PageLayout(
        pageSpecs = listOf(
            PageSpec(0, 1L, 0f, 1_000f, 800f, 1_000f, PageContentData(pageIndex = 0)),
            PageSpec(1, 2L, 1_100f, 2_100f, 800f, 1_000f, PageContentData(pageIndex = 1)),
        ),
        pageGapPx = 100f,
    )

    @Test
    fun pageBoundsFollowPanZoomAndRootOffsetRatherThanFullCanvasBounds() {
        val surface = RectF(140f, 80f, 1_740f, 980f)
        val viewport = CanvasViewportTransform(
            scale = 1.25f,
            offsetX = 0f,
            offsetY = 0f,
            screenOriginDocumentX = -80.0,
            screenOriginDocumentY = 200.0,
        )

        val writable = requireNotNull(visibleWritablePageBoundsInRoot(layout, viewport, surface))

        assertEquals(272f, writable.left, 0.001f)
        assertEquals(112f, writable.top, 0.001f)
        assertEquals(1_208f, writable.right, 0.001f)
        assertEquals(948f, writable.bottom, 0.001f)
        assertTrue(writable.right < surface.right)
    }

    @Test
    fun prefersVisiblePageOverGapAndReturnsNullWhenAllPagesAreOffscreen() {
        val surface = RectF(0f, 0f, 900f, 700f)
        val secondPage = visibleWritablePageBoundsInRoot(
            layout,
            CanvasViewportTransform(1f, 0f, 0f, screenOriginDocumentX = 0.0, screenOriginDocumentY = 1_050.0),
            surface,
        )
        assertEquals(82f, requireNotNull(secondPage).top, 0.001f)

        assertNull(
            visibleWritablePageBoundsInRoot(
                layout,
                CanvasViewportTransform(1f, 0f, 0f, screenOriginDocumentX = 0.0, screenOriginDocumentY = 2_200.0),
                surface,
            ),
        )
    }
}
