package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.util.Size
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TiledInkHistoryRendererTest {
    @Test
    fun rerenderRebuildsOnlyVisibleDirtyTile() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        val tracker = HistoryDirtyRegionTracker()
        val canvas = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))

        renderer.render(
            canvas = canvas,
            state = renderState(contentRevision = 0L, tracker = tracker),
        )
        assertEquals(2, delegate.renderedViewportRects.size)

        delegate.renderedViewportRects.clear()
        tracker.recordDirtyRects(
            dirtyRects = listOf(RectF(0f, 0f, 50f, 50f)),
            contentRevision = 1L,
        )

        renderer.render(
            canvas = canvas,
            state = renderState(contentRevision = 1L, tracker = tracker),
        )

        assertEquals(listOf(RectF(0f, 0f, 100f, 100f)), delegate.renderedViewportRects)
    }

    private fun renderState(
        contentRevision: Long,
        tracker: HistoryDirtyRegionTracker,
    ): InkHistoryRenderState {
        return InkHistoryRenderState(
            drawingData = null,
            hiddenStrokeIds = emptySet(),
            canvasConfig = CanvasConfig(),
            canvasDimensions = Size(200, 100),
            pageLayout = null,
            pageGapPx = 0f,
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
            renderScaleBucket = 1f,
            viewportRect = RectF(0f, 0f, 200f, 100f),
            contentRevision = contentRevision,
            pageBackgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication()),
            historyTileInvalidation = tracker,
        )
    }

    private class CountingHistoryRenderer : InkHistoryRenderer {
        val renderedViewportRects = ArrayList<RectF>()

        override fun render(
            canvas: Canvas,
            state: InkHistoryRenderState,
            strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        ) {
            state.viewportRect?.let { renderedViewportRects += RectF(it) }
        }
    }
}
