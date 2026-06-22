package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.util.Size
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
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

        assertEquals(listOf(RectF(0f, 0f, 132f, 100f)), delegate.renderedViewportRects)
    }

    @Test
    fun appendMutationUpdatesDirtyTileWithoutFullRebuild() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        val tracker = HistoryDirtyRegionTracker()
        val canvas = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        val appendedStroke = testStroke(id = 99, bounds = RectF(10f, 10f, 20f, 20f))

        renderer.render(
            canvas = canvas,
            state = renderState(contentRevision = 0L, tracker = tracker),
        )
        assertEquals(2, delegate.renderedViewportRects.size)
        assertEquals(0, delegate.appendCallCount)

        delegate.renderedViewportRects.clear()
        tracker.recordDirtyRects(
            dirtyRects = listOf(RectF(0f, 0f, 50f, 50f)),
            contentRevision = 1L,
        )

        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = 1L,
                tracker = tracker,
                appendMutation = HistoryTileAppendMutation(
                    addedStrokes = listOf(appendedStroke),
                    contentRevision = 1L,
                ),
            ),
        )

        assertEquals(emptyList<RectF>(), delegate.renderedViewportRects)
        assertEquals(1, delegate.appendCallCount)

        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = 1L,
                tracker = tracker,
                appendMutation = HistoryTileAppendMutation(
                    addedStrokes = listOf(appendedStroke),
                    contentRevision = 1L,
                ),
            ),
        )

        assertEquals(1, delegate.appendCallCount)
    }

    @Test
    fun destructiveMutationFallsBackToFullRebuildInsteadOfAppend() {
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
        delegate.renderedViewportRects.clear()

        tracker.recordDirtyRects(
            dirtyRects = listOf(RectF(0f, 0f, 50f, 50f)),
            contentRevision = 1L,
        )

        renderer.render(
            canvas = canvas,
            state = renderState(contentRevision = 1L, tracker = tracker),
        )

        assertEquals(listOf(RectF(0f, 0f, 132f, 100f)), delegate.renderedViewportRects)
        assertEquals(0, delegate.appendCallCount)
    }

    @Test
    fun interactingCacheMissWithoutAllowFlagDoesNotSynchronouslyRender() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        val canvas = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))

        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                isInteracting = true,
            ),
        )

        assertEquals(emptyList<RectF>(), delegate.renderedViewportRects)
    }

    @Test
    fun interactingCacheMissWithAllowFlagRendersTiles() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        val canvas = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))

        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                isInteracting = true,
                allowInteractiveTileMissRenders = true,
            ),
        )

        assertEquals(2, delegate.renderedViewportRects.size)
    }

    @Test
    fun deferCacheMissesStillDoesNotRenderWithAllowFlag() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        val canvas = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))

        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                isInteracting = true,
                allowInteractiveTileMissRenders = true,
                deferCacheMisses = true,
            ),
        )

        assertEquals(emptyList<RectF>(), delegate.renderedViewportRects)
    }

    @Test
    fun fastScrollingStillDoesNotRenderWithAllowFlag() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        val canvas = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))

        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                allowInteractiveTileMissRenders = true,
                isFastScrolling = true,
            ),
        )

        assertEquals(emptyList<RectF>(), delegate.renderedViewportRects)
    }

    @Test
    fun zoomingOutStillDoesNotRenderWithAllowFlag() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        val canvas = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))

        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                allowInteractiveTileMissRenders = true,
                pdfZoomingOutActive = true,
            ),
        )

        assertEquals(emptyList<RectF>(), delegate.renderedViewportRects)
    }

    @Test
    fun viewportScaleUnsettledStillDoesNotRenderWithAllowFlag() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        val canvas = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))

        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                allowInteractiveTileMissRenders = true,
                viewportScaleUnsettled = true,
            ),
        )

        assertEquals(emptyList<RectF>(), delegate.renderedViewportRects)
    }

    private fun renderState(
        contentRevision: Long,
        tracker: HistoryDirtyRegionTracker,
        appendMutation: HistoryTileAppendMutation? = null,
        allowInteractiveTileMissRenders: Boolean = false,
        isInteracting: Boolean = false,
        isFastScrolling: Boolean = false,
        deferCacheMisses: Boolean = false,
        pdfZoomingOutActive: Boolean = false,
        viewportScaleUnsettled: Boolean = false,
    ): InkHistoryRenderState {
        return InkHistoryRenderState(
            drawingData = null,
            hiddenStrokeIds = emptySet(),
            allowInteractiveTileMissRenders = allowInteractiveTileMissRenders,
            canvasConfig = CanvasConfig(),
            canvasDimensions = Size(200, 100),
            pageLayout = null,
            pageGapPx = 0f,
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
            renderScaleBucket = 1f,
            viewportRect = RectF(0f, 0f, 200f, 100f),
            isInteracting = isInteracting,
            isFastScrolling = isFastScrolling,
            contentRevision = contentRevision,
            pageBackgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication()),
            pdfZoomingOutActive = pdfZoomingOutActive,
            viewportScaleUnsettled = viewportScaleUnsettled,
            deferCacheMisses = deferCacheMisses,
            historyTileInvalidation = tracker,
            historyTileAppendMutation = appendMutation,
        )
    }

    private fun testStroke(id: Int, bounds: RectF): Stroke {
        return Stroke(
            id = id,
            points = listOf(
                StrokePoint(bounds.left, bounds.top, 1f, 0L),
                StrokePoint(bounds.right, bounds.bottom, 1f, 8L),
            ),
            inkStroke = allocateWithoutConstructor(androidx.ink.strokes.Stroke::class.java),
            brush = Brush(ToolType.PEN, android.graphics.Color.BLACK, 4f, 1f),
            pageIndex = 0,
            bounds = bounds,
            coordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null) as sun.misc.Unsafe
        return unsafe.allocateInstance(clazz) as T
    }

    private class CountingHistoryRenderer : InkHistoryRenderer, TileLocalStrokeAppender {
        val renderedViewportRects = ArrayList<RectF>()
        var appendCallCount = 0

        override fun render(
            canvas: Canvas,
            state: InkHistoryRenderState,
            strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        ) {
            state.viewportRect?.let { renderedViewportRects += RectF(it) }
        }

        override fun appendTileLocalStrokes(
            canvas: Canvas,
            state: InkHistoryRenderState,
            renderDocumentRect: RectF,
            tileOriginDocumentX: Double,
            tileOriginDocumentY: Double,
            scaleBucket: Float,
            strokes: Collection<Stroke>,
        ): Set<Int> {
            appendCallCount += 1
            return strokes.mapTo(linkedSetOf()) { it.id }
        }
    }
}
