package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TiledInkHistoryRendererTest {
    @Test
    fun oversizedTileDrawsUseTranslatedBitmapPlacementAndTileClip() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        val canvas = RecordingBitmapCanvas(Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888))

        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                canvasDimensions = Size(155, 40),
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -75f, offsetY = 0f),
                renderScaleBucket = 1f,
                viewportRect = RectF(75f, 0f, 115f, 40f),
            ),
        )

        assertEquals(
            listOf(
                BitmapPlacementCall(
                    destinationRect = RectF(-75f, 0f, 29f, 40f),
                    bitmapWidth = 104,
                    bitmapHeight = 40,
                    filtered = false,
                ),
                BitmapPlacementCall(
                    destinationRect = RectF(21f, 0f, 80f, 40f),
                    bitmapWidth = 59,
                    bitmapHeight = 40,
                    filtered = false,
                ),
            ),
            canvas.bitmapPlacementCalls,
        )
        assertEquals(
            listOf(
                RectF(0f, 0f, 29f, 40f),
                RectF(21f, 0f, 40f, 40f),
            ),
            canvas.clipRectCalls,
        )
        assertEquals(emptyList<DrawBitmapCall>(), canvas.srcDstDrawBitmapCalls)
    }

    @Test
    fun fullyVisibleTileDrawUsesTranslatedBitmapPlacementWithFilteringEnabled() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        val canvas = RecordingBitmapCanvas(Bitmap.createBitmap(100, 40, Bitmap.Config.ARGB_8888))

        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                canvasDimensions = Size(100, 40),
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 1f,
                viewportRect = RectF(0f, 0f, 100f, 40f),
            ),
        )

        assertEquals(
            listOf(
                BitmapPlacementCall(
                    destinationRect = RectF(0f, 0f, 100f, 40f),
                    bitmapWidth = 100,
                    bitmapHeight = 40,
                    filtered = true,
                ),
            ),
            canvas.bitmapPlacementCalls,
        )
        assertEquals(listOf(RectF(0f, 0f, 100f, 40f)), canvas.clipRectCalls)
        assertEquals(emptyList<DrawBitmapCall>(), canvas.srcDstDrawBitmapCalls)
    }

    @Test
    fun scaledTileDrawUsesCoreBitmapWithoutPaddingOffset() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        val canvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 80, Bitmap.Config.ARGB_8888))

        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                canvasDimensions = Size(100, 40),
                viewportTransform = CanvasViewportTransform(scale = 2f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 1f,
                viewportRect = RectF(0f, 0f, 100f, 40f),
            ),
        )

        assertEquals(
            listOf(
                BitmapPlacementCall(
                    destinationRect = RectF(0f, 0f, 100f, 40f),
                    bitmapWidth = 100,
                    bitmapHeight = 40,
                    filtered = true,
                ),
            ),
            canvas.bitmapPlacementCalls,
        )
        assertEquals(listOf(RectF(0f, 0f, 200f, 80f)), canvas.clipRectCalls)
        assertEquals(emptyList<DrawBitmapCall>(), canvas.srcDstDrawBitmapCalls)
    }

    @Test
    fun visibleTileDrawParamsKeepsRightEdgeTilesUncroppedAndUnfiltered() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )

        val params = renderer.visibleTileDrawParams(
            destinationRect = RectF(250f, 0f, 800f, 400f),
            visibleBounds = RectF(0f, 0f, 400f, 400f),
        )

        assertEquals(
            TiledInkHistoryRenderer.VisibleTileDrawParams(
                destinationRect = RectF(250f, 0f, 800f, 400f),
                filtered = false,
            ),
            params,
        )
    }

    @Test
    fun visibleTileDrawParamsKeepsLeftEdgeTilesUncroppedAndUnfiltered() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )

        val params = renderer.visibleTileDrawParams(
            destinationRect = RectF(-750f, 0f, 250f, 400f),
            visibleBounds = RectF(0f, 0f, 400f, 400f),
        )

        assertEquals(
            TiledInkHistoryRenderer.VisibleTileDrawParams(
                destinationRect = RectF(-750f, 0f, 250f, 400f),
                filtered = false,
            ),
            params,
        )
    }

    @Test
    fun visibleTileDrawParamsKeepsFullyVisibleTileUnchanged() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )

        val params = renderer.visibleTileDrawParams(
            destinationRect = RectF(10.25f, 20.5f, 50.25f, 70.5f),
            visibleBounds = RectF(0f, 0f, 100f, 100f),
        )

        assertEquals(
            TiledInkHistoryRenderer.VisibleTileDrawParams(
                destinationRect = RectF(10.25f, 20.5f, 50.25f, 70.5f),
                filtered = true,
            ),
            params,
        )
    }

    @Test
    fun visibleTileDrawParamsKeepsFractionalHorizontalEdgesUncroppedAndUnfiltered() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )

        val params = renderer.visibleTileDrawParams(
            destinationRect = RectF(-0.6f, 5f, 9.4f, 15f),
            visibleBounds = RectF(0f, 0f, 8.4f, 20f),
        )

        assertEquals(
            TiledInkHistoryRenderer.VisibleTileDrawParams(
                destinationRect = RectF(-0.6f, 5f, 9.4f, 15f),
                filtered = false,
            ),
            params,
        )
    }

    @Test
    fun visibleTileDrawParamsKeepsFractionalRightEdgeUncroppedAndUnfiltered() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )

        val params = renderer.visibleTileDrawParams(
            destinationRect = RectF(2f, 5f, 12f, 15f),
            visibleBounds = RectF(0f, 0f, 10.6f, 20f),
        )

        assertEquals(
            TiledInkHistoryRenderer.VisibleTileDrawParams(
                destinationRect = RectF(2f, 5f, 12f, 15f),
                filtered = false,
            ),
            params,
        )
    }

    @Test
    fun visibleTileDrawParamsKeepsTinyClippedSliceUncroppedAndUnfiltered() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )

        val params = renderer.visibleTileDrawParams(
            destinationRect = RectF(-100f, 5f, 100f, 15f),
            visibleBounds = RectF(0f, 0f, 1f, 20f),
        )

        assertEquals(
            TiledInkHistoryRenderer.VisibleTileDrawParams(
                destinationRect = RectF(-100f, 5f, 100f, 15f),
                filtered = false,
            ),
            params,
        )
    }

    @Test
    fun visibleTileDrawParamsKeepsVerticalEdgesUncroppedAndUnfiltered() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )

        val params = renderer.visibleTileDrawParams(
            destinationRect = RectF(2f, -0.6f, 12f, 9.4f),
            visibleBounds = RectF(0f, 0f, 20f, 8.4f),
        )

        assertEquals(
            TiledInkHistoryRenderer.VisibleTileDrawParams(
                destinationRect = RectF(2f, -0.6f, 12f, 9.4f),
                filtered = false,
            ),
            params,
        )
    }

    @Test
    fun visibleTileDrawParamsSkipsNonIntersectingTiles() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )

        val params = renderer.visibleTileDrawParams(
            destinationRect = RectF(20f, 5f, 30f, 15f),
            visibleBounds = RectF(0f, 0f, 10f, 20f),
        )

        assertNull(params)
    }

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

    @Test
    fun renderPublishesFrameDiagnostics() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        val canvas = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                historyFrameId = 42L,
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertNotNull(diagnostics)
        assertEquals(42L, diagnostics?.frameId)
        assertEquals(2, diagnostics?.visibleTileCount)
        assertEquals(2, diagnostics?.renderedCurrentCount)
        assertEquals(0, diagnostics?.cacheMissSkipCount)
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
        canvasDimensions: Size = Size(200, 100),
        viewportTransform: CanvasViewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
        renderScaleBucket: Float = 1f,
        viewportRect: RectF = RectF(0f, 0f, 200f, 100f),
        historyFrameId: Long = 0L,
        onHistoryTileFrameDiagnostics: ((HistoryTileFrameDiagnostics) -> Unit)? = null,
    ): InkHistoryRenderState {
        return InkHistoryRenderState(
            drawingData = null,
            hiddenStrokeIds = emptySet(),
            allowInteractiveTileMissRenders = allowInteractiveTileMissRenders,
            canvasConfig = CanvasConfig(),
            canvasDimensions = canvasDimensions,
            pageLayout = null,
            pageGapPx = 0f,
            viewportTransform = viewportTransform,
            renderScaleBucket = renderScaleBucket,
            viewportRect = RectF(viewportRect),
            isInteracting = isInteracting,
            isFastScrolling = isFastScrolling,
            contentRevision = contentRevision,
            pageBackgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication()),
            pdfZoomingOutActive = pdfZoomingOutActive,
            viewportScaleUnsettled = viewportScaleUnsettled,
            deferCacheMisses = deferCacheMisses,
            historyFrameId = historyFrameId,
            onHistoryTileFrameDiagnostics = onHistoryTileFrameDiagnostics,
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

    private data class DrawBitmapCall(
        val src: Rect,
        val dst: RectF,
        val filtered: Boolean,
    )

    private data class BitmapPlacementCall(
        val destinationRect: RectF,
        val bitmapWidth: Int,
        val bitmapHeight: Int,
        val filtered: Boolean,
    )

    private class RecordingBitmapCanvas(
        bitmap: Bitmap,
    ) : Canvas(bitmap) {
        val srcDstDrawBitmapCalls = ArrayList<DrawBitmapCall>()
        val bitmapPlacementCalls = ArrayList<BitmapPlacementCall>()
        val clipRectCalls = ArrayList<RectF>()

        override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) {
            if (src != null) {
                srcDstDrawBitmapCalls += DrawBitmapCall(
                    src = Rect(src),
                    dst = RectF(dst),
                    filtered = paint?.isFilterBitmap == true,
                )
            }
            super.drawBitmap(bitmap, src, dst, paint)
        }

        override fun drawBitmap(bitmap: Bitmap, left: Float, top: Float, paint: Paint?) {
            bitmapPlacementCalls += BitmapPlacementCall(
                destinationRect = RectF(left, top, left + bitmap.width, top + bitmap.height),
                bitmapWidth = bitmap.width,
                bitmapHeight = bitmap.height,
                filtered = paint?.isFilterBitmap == true,
            )
            super.drawBitmap(bitmap, left, top, paint)
        }

        override fun clipRect(rect: RectF): Boolean {
            clipRectCalls += RectF(rect)
            return super.clipRect(rect)
        }
    }
}
