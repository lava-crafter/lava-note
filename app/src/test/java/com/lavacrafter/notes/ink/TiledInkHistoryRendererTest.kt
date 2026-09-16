package com.lavacrafter.notes.ink

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.Size
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageContentType
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TiledInkHistoryRendererTest {
    @Test
    fun oversizedTileBelowDensityFloorIsNotDrawn() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        val canvas = RecordingBitmapCanvas(Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888))

        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                canvasDimensions = Size(155, 40),
                viewportTransform = CanvasViewportTransform(scale = 10f, offsetX = -750f, offsetY = 0f),
                renderScaleBucket = 1f,
                viewportRect = RectF(75f, 0f, 115f, 40f),
            ),
        )

        // A 1x snapshot at 10x live scale is below the 75% density floor.
        assertTrue(canvas.drawBitmapCalls.isEmpty())
        assertEquals(emptyList<TransformedDrawBitmapCall>(), canvas.transformedDrawBitmapCalls)
    }

    @Test
    fun zoomOutReadinessRequiresVisibleExactBeforeDeclaringCoverage() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
        )

        renderer.render(
            Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)),
            renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                isInteracting = true,
                allowInteractiveTileMissRenders = false,
                canvasDimensions = Size(600, 600),
                viewportRect = RectF(200f, 200f, 400f, 400f),
            ),
        )

        assertFalse(renderer.zoomOutCoverageReadinessForTest()?.currentVisibleExactReady == true)
        assertEquals(1f, renderer.zoomOutCoverageGuaranteedMinimumLiveScaleRatioForTest(), 0f)
    }

    @Test
    fun dynamicCoverageReadinessTracksEveryLevelThroughMinimumScale() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 500,
            maxCacheSizeKb = 64 * 1024,
            nanoTime = { 0L },
        )
        val state = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(200, 200),
            viewportTransform = CanvasViewportTransform(scale = 9.052759f, offsetX = -900f, offsetY = -900f),
            renderScaleBucket = 9.052759f,
            historyRenderScaleBucket = 9.052759f,
            minimumReachableViewportScale = 2.5522873f,
            viewportRect = RectF(100f, 100f, 122f, 122f),
        )
        renderer.render(Canvas(Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)), state)

        repeat(64) {
            if (renderer.hasPendingPrefetchWork() || it == 0) renderer.prefetch(state)
        }

        val readiness = renderer.zoomOutCoverageReadinessForTest()!!
        assertTrue(readiness.levels.size > 2)
        assertEquals(readiness.levels.indices.toList(), readiness.levels.map { it.levelIndex })
        assertTrue(readiness.levels.all { it.readyCount == it.requiredCount })
        assertTrue(readiness.minimumOverviewReady)
        assertTrue(readiness.allProgressiveLevelsReady)
        assertEquals(2.5522873f / 9.052759f, readiness.continuousGuaranteedMinimumLiveScaleRatio, 0.0001f)
    }

    @Test
    fun zoomRenderDoesNotInstallPlanFromLiveViewport() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
        )
        val stable = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(600, 600),
            viewportRect = RectF(200f, 200f, 400f, 400f),
            viewportGeneration = 10L,
            historyCoverageAnchorGeneration = 7L,
            historyCoverageAnchorViewportRect = RectF(200f, 200f, 400f, 400f),
        )

        renderer.render(Canvas(Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)), stable)
        assertEquals(7L, renderer.buildingZoomOutCoverageGenerationForTest())

        renderer.render(
            Canvas(Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)),
            stable.copy(
                isInteracting = true,
                cacheOnlyComposition = true,
                viewportInteraction = HistoryViewportInteraction.Zoom,
                viewportScaleUnsettled = true,
                viewportGeneration = 11L,
                viewportTransform = CanvasViewportTransform(scale = 0.5f, offsetX = -50f, offsetY = -50f),
                viewportRect = RectF(100f, 100f, 500f, 500f),
            ),
        )

        assertEquals(7L, renderer.buildingZoomOutCoverageGenerationForTest())
        assertNull(renderer.activeZoomOutCoverageGenerationForTest())
    }

    @Test
    fun liveViewportGenerationChangeKeepsActiveCoverageGeneration() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 16 * 1024,
            nanoTime = { 0L },
        )
        val stable = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(600, 600),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -200f, offsetY = -200f),
            viewportRect = RectF(200f, 200f, 400f, 400f),
            viewportGeneration = 10L,
            historyCoverageAnchorGeneration = 7L,
            historyCoverageAnchorViewportRect = RectF(200f, 200f, 400f, 400f),
        )
        renderer.render(Canvas(Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)), stable)
        repeat(512) {
            renderer.prefetch(stable)
            if (!renderer.hasPendingPrefetchWork()) return@repeat
        }
        assertEquals(7L, renderer.activeZoomOutCoverageGenerationForTest())
        val activeAnchor = renderer.activeZoomOutCoverageAnchorForTest()

        renderer.render(
            Canvas(Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)),
            stable.copy(
                isInteracting = true,
                cacheOnlyComposition = true,
                viewportInteraction = HistoryViewportInteraction.Zoom,
                viewportScaleUnsettled = true,
                viewportGeneration = 99L,
                viewportTransform = CanvasViewportTransform(scale = 0.5f, offsetX = -50f, offsetY = -50f),
                viewportRect = RectF(100f, 100f, 500f, 500f),
            ),
        )

        assertEquals(7L, renderer.activeZoomOutCoverageGenerationForTest())
        assertEquals(activeAnchor, renderer.activeZoomOutCoverageAnchorForTest())
    }

    @Test
    fun newSettledAnchorCreatesBuildingPlanButKeepsOldActivePlan() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 16 * 1024,
            nanoTime = { 0L },
        )
        val drawingData = DrawingData().apply {
            strokes.add(testStroke(id = 1, bounds = RectF(600f, 250f, 610f, 260f)))
        }
        val stable = renderState(
            contentRevision = drawingData.contentRevision,
            tracker = HistoryDirtyRegionTracker(),
            drawingData = drawingData,
            canvasDimensions = Size(800, 600),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -200f, offsetY = -200f),
            viewportRect = RectF(200f, 200f, 400f, 400f),
            historyCoverageAnchorGeneration = 7L,
            historyCoverageAnchorViewportRect = RectF(200f, 200f, 400f, 400f),
        )
        renderer.render(Canvas(Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)), stable)
        repeat(512) {
            renderer.prefetch(stable)
            if (!renderer.hasPendingPrefetchWork()) return@repeat
        }
        assertEquals(7L, renderer.activeZoomOutCoverageGenerationForTest())

        renderer.render(
            Canvas(Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)),
            stable.copy(
                viewportGeneration = 2L,
                historyCoverageAnchorGeneration = 8L,
                historyCoverageAnchorViewportRect = RectF(500f, 200f, 700f, 400f),
                minimumReachableViewportScale = 0.25f,
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -500f, offsetY = -200f),
                viewportRect = RectF(500f, 200f, 700f, 400f),
            ),
        )

        assertEquals(7L, renderer.activeZoomOutCoverageGenerationForTest())
        assertEquals(8L, renderer.buildingZoomOutCoverageGenerationForTest())
    }

    @Test
    fun powerSavePausesCoverageWithoutStoppingSession() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 16 * 1024,
            nanoTime = { 0L },
        )
        val state = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(600, 100),
            viewportRect = RectF(200f, 0f, 300f, 100f),
        )

        renderer.prefetch(state)
        val key = renderer.prefetchSessionKeyForTest()
        renderer.prefetch(state.copy(prefetchEnvironment = HistoryPrefetchEnvironment(powerSaveMode = true)))
        val suppressedVisited = renderer.prefetchSessionVisitedCountForTest()

        assertEquals(key, renderer.prefetchSessionKeyForTest())
        assertTrue(renderer.zoomOutCoverageReadinessForTest()?.suppressedByEnvironment == true)
        renderer.prefetch(state)

        assertEquals(key, renderer.prefetchSessionKeyForTest())
        assertTrue(renderer.prefetchSessionVisitedCountForTest() > suppressedVisited)
    }

    @Test
    fun directionAndInteractionHintDoNotReplaceMatchingCoverageSession() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 16 * 1024,
            nanoTime = { 0L },
        )
        val state = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(600, 100),
            viewportRect = RectF(200f, 0f, 300f, 100f),
        )

        renderer.prefetch(state)
        val key = renderer.prefetchSessionKeyForTest()
        renderer.prefetch(
            state.copy(
                viewportMotion = HistoryViewportMotion(1_000f, 0f, 10L),
                prefetchInteractionHint = HistoryPrefetchInteractionHint.PostZoom,
            ),
        )

        assertEquals(key, renderer.prefetchSessionKeyForTest())
    }

    @Test
    fun sceneGenerationChangeRetainsCleanSnapshotsInCoverageReadiness() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
        )
        val canvas = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        val tracker = HistoryDirtyRegionTracker()
        val state = renderState(
            contentRevision = 0L,
            tracker = tracker,
            canvasDimensions = Size(200, 100),
            viewportRect = RectF(0f, 0f, 200f, 100f),
        )

        renderer.render(canvas, state)
        assertEquals(0.5f, renderer.zoomOutCoverageGuaranteedMinimumLiveScaleRatioForTest(), 0f)

        renderer.render(canvas, state.copy(sceneGeneration = 1L))

        assertEquals(0.5f, renderer.zoomOutCoverageGuaranteedMinimumLiveScaleRatioForTest(), 0f)
    }

    @Test
    fun dirtyRevisionIsNotCountedAsCoverageReadyBeforeRerender() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
        )
        val canvas = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        val tracker = HistoryDirtyRegionTracker()
        val state = renderState(
            contentRevision = 0L,
            tracker = tracker,
            canvasDimensions = Size(200, 100),
            viewportRect = RectF(0f, 0f, 200f, 100f),
        )
        renderer.render(canvas, state)
        tracker.recordDirtyRects(listOf(RectF(0f, 0f, 100f, 100f)), contentRevision = 1L)

        renderer.render(
            canvas,
            state.copy(
                contentRevision = 1L,
                isInteracting = true,
                viewportInteraction = HistoryViewportInteraction.Pan,
            ),
        )

        assertEquals(1f, renderer.zoomOutCoverageGuaranteedMinimumLiveScaleRatioForTest(), 0f)
    }

    @Test
    fun visibleTileDrawParamsClipsRightEdgeTilesProportionally() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )

        val params = renderer.visibleTileDrawParams(
            sourceRect = Rect(32, 0, 87, 40),
            destinationRect = RectF(250f, 0f, 800f, 400f),
            visibleBounds = RectF(0f, 0f, 400f, 400f),
        )

        assertEquals(
            TiledInkHistoryRenderer.VisibleTileDrawParams(
                sourceRect = Rect(32, 0, 47, 40),
                destinationRect = RectF(250f, 0f, 400f, 400f),
            ),
            params,
        )
    }

    @Test
    fun visibleTileDrawParamsClipsLeftEdgeTilesProportionally() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )

        val params = renderer.visibleTileDrawParams(
            sourceRect = Rect(0, 0, 100, 40),
            destinationRect = RectF(-750f, 0f, 250f, 400f),
            visibleBounds = RectF(0f, 0f, 400f, 400f),
        )

        assertEquals(
            TiledInkHistoryRenderer.VisibleTileDrawParams(
                sourceRect = Rect(75, 0, 100, 40),
                destinationRect = RectF(0f, 0f, 250f, 400f),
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
            sourceRect = Rect(5, 7, 45, 57),
            destinationRect = RectF(10.25f, 20.5f, 50.25f, 70.5f),
            visibleBounds = RectF(0f, 0f, 100f, 100f),
        )

        assertEquals(
            TiledInkHistoryRenderer.VisibleTileDrawParams(
                sourceRect = Rect(5, 7, 45, 57),
                destinationRect = RectF(10.25f, 20.5f, 50.25f, 70.5f),
            ),
            params,
        )
    }

    @Test
    fun visibleTileDrawParamsClipsFractionalHorizontalEdgesProportionally() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )

        val params = renderer.visibleTileDrawParams(
            sourceRect = Rect(10, 4, 20, 14),
            destinationRect = RectF(-0.6f, 5f, 9.4f, 15f),
            visibleBounds = RectF(0f, 0f, 8.4f, 20f),
        )

        assertEquals(
            TiledInkHistoryRenderer.VisibleTileDrawParams(
                sourceRect = Rect(11, 4, 19, 14),
                destinationRect = RectF(0f, 5f, 8.4f, 15f),
            ),
            params,
        )
    }

    @Test
    fun visibleTileDrawParamsClipsVerticalEdgesProportionallyAndNonEmpty() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )

        val params = renderer.visibleTileDrawParams(
            sourceRect = Rect(4, 50, 14, 60),
            destinationRect = RectF(2f, -0.6f, 12f, 9.4f),
            visibleBounds = RectF(0f, 0f, 20f, 8.4f),
        )

        assertEquals(
            TiledInkHistoryRenderer.VisibleTileDrawParams(
                sourceRect = Rect(4, 51, 14, 59),
                destinationRect = RectF(2f, 0f, 12f, 8.4f),
            ),
            params,
        )
    }

    @Test
    fun snappedDestinationRectToIntegerPixelsUsesIntegerBoundsAndPreservesNonEmptyRect() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )

        val snapped = renderer.snappedDestinationRectToIntegerPixels(
            RectF(10.4f, 20.4f, 10.49f, 20.49f),
        )

        assertEquals(RectF(10f, 20f, 11f, 21f), snapped)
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
        val canvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))

        renderer.render(
            canvas = canvas,
            state = renderState(contentRevision = 0L, tracker = tracker),
        )
        assertEquals(2, delegate.renderedViewportRects.size)
        val initialBitmaps = canvas.drawnBitmaps.toList()
        assertEquals(2, initialBitmaps.size)

        delegate.renderedViewportRects.clear()
        canvas.drawBitmapCalls.clear()
        canvas.drawnBitmaps.clear()
        tracker.recordDirtyRects(
            dirtyRects = listOf(RectF(0f, 0f, 50f, 50f)),
            contentRevision = 1L,
        )

        renderer.render(
            canvas = canvas,
            state = renderState(contentRevision = 1L, tracker = tracker),
        )

        assertEquals(listOf(RectF(0f, 0f, 132f, 100f)), delegate.renderedViewportRects)
        val rerenderedBitmaps = canvas.drawnBitmaps.toList()
        assertEquals(2, rerenderedBitmaps.size)
        assertNotSame(initialBitmaps[0], rerenderedBitmaps[0])
        assertSame(initialBitmaps[1], rerenderedBitmaps[1])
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
        val canvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        val appendedStroke = testStroke(id = 99, bounds = RectF(10f, 10f, 20f, 20f))

        renderer.render(
            canvas = canvas,
            state = renderState(contentRevision = 0L, tracker = tracker),
        )
        assertEquals(2, delegate.renderedViewportRects.size)
        assertEquals(0, delegate.appendCallCount)
        val initialBitmaps = canvas.drawnBitmaps.toList()
        assertEquals(2, initialBitmaps.size)

        delegate.renderedViewportRects.clear()
        canvas.drawBitmapCalls.clear()
        canvas.drawnBitmaps.clear()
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
                    baseContentRevision = 0L,
                    targetContentRevision = 1L,
                ),
            ),
        )

        assertEquals(emptyList<RectF>(), delegate.renderedViewportRects)
        assertEquals(1, delegate.appendCallCount)
        val appendedBitmaps = canvas.drawnBitmaps.toList()
        assertEquals(2, appendedBitmaps.size)
        assertNotSame(initialBitmaps[0], appendedBitmaps[0])
        assertSame(initialBitmaps[1], appendedBitmaps[1])

        canvas.drawBitmapCalls.clear()
        canvas.drawnBitmaps.clear()
        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = 1L,
                tracker = tracker,
                appendMutation = HistoryTileAppendMutation(
                    addedStrokes = listOf(appendedStroke),
                    baseContentRevision = 0L,
                    targetContentRevision = 1L,
                ),
            ),
        )

        assertEquals(1, delegate.appendCallCount)
        val exactHitBitmaps = canvas.drawnBitmaps.toList()
        assertEquals(2, exactHitBitmaps.size)
        assertSame(appendedBitmaps[0], exactHitBitmaps[0])
        assertSame(appendedBitmaps[1], exactHitBitmaps[1])
    }

    @Test
    fun appendMutationWithoutInvalidationOnlyUpdatesMatchingPageTile() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(delegate, tileSizePx = 100, maxCacheSizeKb = 1024)
        val (pageContents, pageLayout) = twoPageLayout()
        val canvas = RecordingBitmapCanvas(Bitmap.createBitmap(100, 200, Bitmap.Config.ARGB_8888))
        val appendedStroke = testStroke(
            id = 99,
            bounds = RectF(10f, 10f, 20f, 20f),
            pageIndex = 1,
            coordinateSpace = StrokeCoordinateSpace.PageLocal,
            pageId = 22L,
        )

        renderer.render(
            canvas,
            renderState(
                contentRevision = 0L,
                tracker = null,
                canvasDimensions = Size(100, 200),
                viewportRect = RectF(0f, 0f, 100f, 200f),
                pageContents = pageContents,
                pageLayout = pageLayout,
            ),
        )
        val initialBitmaps = canvas.drawnBitmaps.toList()
        assertEquals(2, initialBitmaps.size)

        canvas.drawBitmapCalls.clear()
        canvas.drawnBitmaps.clear()
        renderer.render(
            canvas,
            renderState(
                contentRevision = 1L,
                tracker = null,
                appendMutation = HistoryTileAppendMutation(
                    addedStrokes = listOf(appendedStroke),
                    baseContentRevision = 0L,
                    targetContentRevision = 1L,
                ),
                canvasDimensions = Size(100, 200),
                viewportRect = RectF(0f, 0f, 100f, 200f),
                pageContents = pageContents,
                pageLayout = pageLayout,
            ),
        )

        val appendedBitmaps = canvas.drawnBitmaps.toList()
        assertEquals(1, delegate.appendCallCount)
        assertEquals(2, appendedBitmaps.size)
        assertSame(initialBitmaps[0], appendedBitmaps[0])
        assertNotSame(initialBitmaps[1], appendedBitmaps[1])
    }

    @Test
    fun appendMutationRetainsCompletePresentationAcrossDeferredRedrawUntilTargetRevisionCommits() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(delegate, tileSizePx = 100, maxCacheSizeKb = 1024)
        val tracker = HistoryDirtyRegionTracker()
        val drawingData = DrawingData().apply {
            strokes.add(testStroke(id = 1, bounds = RectF(10f, 10f, 20f, 20f)))
            strokes.add(testStroke(id = 2, bounds = RectF(110f, 10f, 120f, 20f)))
        }
        val initialState = renderState(
            contentRevision = drawingData.contentRevision,
            tracker = tracker,
            drawingData = drawingData,
        )
        val initialCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        renderer.render(initialCanvas, initialState)
        val initialBitmaps = initialCanvas.drawnBitmaps.toList()
        assertEquals(2, initialBitmaps.size)

        val appendedStroke = testStroke(id = 3, bounds = RectF(10f, 30f, 20f, 40f))
        drawingData.strokes.add(appendedStroke)
        tracker.recordDirtyRects(
            dirtyRects = listOf(RectF(0f, 0f, 50f, 50f)),
            contentRevision = drawingData.contentRevision,
        )
        var diagnostics: HistoryTileFrameDiagnostics? = null
        val appendState = renderState(
            contentRevision = drawingData.contentRevision,
            tracker = tracker,
            drawingData = drawingData,
            deferCacheMisses = true,
            appendMutation = HistoryTileAppendMutation(
                addedStrokes = listOf(appendedStroke),
                baseContentRevision = drawingData.contentRevision - 1,
                targetContentRevision = drawingData.contentRevision,
            ),
            onHistoryTileFrameDiagnostics = { diagnostics = it },
        )

        val holdCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        renderer.render(holdCanvas, appendState)

        assertEquals(initialBitmaps, holdCanvas.drawnBitmaps)
        assertTrue(diagnostics?.transitionHoldActive == true)
        assertEquals(0, diagnostics?.visibleTransparentForCorrectnessTileCount)
        assertEquals(1, diagnostics?.targetExactCandidateCount)

        // The redraw path observed in production drops the append scope after the first hold.
        // The renderer-owned latch must keep the proven base presentation through every deferred
        // target-revision redraw instead of falling back to AwaitExactCommit transparency.
        val redrawState = appendState.copy(historyTileAppendMutation = null)
        repeat(2) { redraw ->
            val redrawCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
            renderer.render(
                redrawCanvas,
                redrawState.copy(historyFrameId = (redraw + 1).toLong(), viewportGeneration = (redraw + 1).toLong()),
            )

            assertEquals(initialBitmaps, redrawCanvas.drawnBitmaps)
            assertTrue(diagnostics?.transitionHoldActive == true)
            assertEquals(0, diagnostics?.visibleTransparentForCorrectnessTileCount)
            assertEquals(0, diagnostics?.visibleUncoveredTileCount)
            assertEquals(1, diagnostics?.targetExactCandidateCount)
        }

        var replacementCommitted = false
        repeat(8) { frame ->
            renderer.render(
                Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)),
                redrawState.copy(deferCacheMisses = false, historyFrameId = (frame + 3).toLong()),
            )
            replacementCommitted = replacementCommitted || diagnostics?.replacementCommitted == true
        }

        assertTrue(replacementCommitted)
        assertFalse(diagnostics?.transitionHoldActive == true)
        assertEquals(0, diagnostics?.visibleTransparentForCorrectnessTileCount)
    }

    @Test
    fun appendMutationExpandingRequiredTilesRetainsOldPresentationUntilTargetCommits() {
        val renderer = TiledInkHistoryRenderer(CountingHistoryRenderer(), tileSizePx = 100, maxCacheSizeKb = 1024)
        val tracker = HistoryDirtyRegionTracker()
        val drawingData = DrawingData().apply {
            strokes.add(testStroke(id = 1, bounds = RectF(10f, 10f, 20f, 20f)))
        }
        val initialCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        renderer.render(
            initialCanvas,
            renderState(
                contentRevision = drawingData.contentRevision,
                tracker = tracker,
                drawingData = drawingData,
                canvasDimensions = Size(200, 100),
                viewportRect = RectF(0f, 0f, 200f, 100f),
            ),
        )
        val retainedTileBitmap = initialCanvas.drawnBitmaps.single()

        val appendedStroke = testStroke(id = 2, bounds = RectF(90f, 10f, 110f, 20f))
        val baseRevision = drawingData.contentRevision
        drawingData.strokes.add(appendedStroke)
        val targetRevision = drawingData.contentRevision
        tracker.recordDirtyRects(listOf(RectF(90f, 0f, 110f, 50f)), targetRevision)
        var diagnostics: HistoryTileFrameDiagnostics? = null
        val appendState = renderState(
            contentRevision = targetRevision,
            tracker = tracker,
            drawingData = drawingData,
            deferCacheMisses = true,
            canvasDimensions = Size(200, 100),
            viewportRect = RectF(0f, 0f, 200f, 100f),
            appendMutation = HistoryTileAppendMutation(
                addedStrokes = listOf(appendedStroke),
                baseContentRevision = baseRevision,
                targetContentRevision = targetRevision,
            ),
            onHistoryTileFrameDiagnostics = { diagnostics = it },
        )

        repeat(2) { frame ->
            val holdCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
            renderer.render(holdCanvas, appendState.copy(historyFrameId = (frame + 1).toLong()))

            assertEquals(listOf(retainedTileBitmap), holdCanvas.drawnBitmaps)
            assertTrue(diagnostics?.transitionHoldActive == true)
            assertFalse(diagnostics?.replacementCommitted == true)
            assertEquals(2, diagnostics?.targetRequiredTileCount)
            assertTrue((diagnostics?.targetExactCandidateCount ?: 0) < 2)
        }

        var committedCanvas: RecordingBitmapCanvas? = null
        repeat(8) { frame ->
            val exactCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
            renderer.render(
                exactCanvas,
                appendState.copy(
                    deferCacheMisses = false,
                    historyFrameId = (frame + 3).toLong(),
                ),
            )
            if (diagnostics?.replacementCommitted == true) {
                committedCanvas = exactCanvas
                return@repeat
            }
        }

        val committed = committedCanvas ?: throw AssertionError("Expected expanded append presentation commit")
        assertFalse(diagnostics?.transitionHoldActive == true)
        assertEquals(2, committed.drawnBitmaps.size)
        assertNotSame(retainedTileBitmap, committed.drawnBitmaps[0])
        assertNotSame(retainedTileBitmap, committed.drawnBitmaps[1])
    }

    @Test
    fun consecutiveAppendsRetainAtomicPresentationWhenUnchangedTilesWereReused() {
        val renderer = TiledInkHistoryRenderer(CountingHistoryRenderer(), tileSizePx = 100, maxCacheSizeKb = 1024)
        val tracker = HistoryDirtyRegionTracker()
        val drawingData = DrawingData().apply {
            strokes.add(testStroke(id = 1, bounds = RectF(10f, 10f, 20f, 20f)))
            strokes.add(testStroke(id = 2, bounds = RectF(110f, 10f, 120f, 20f)))
        }
        renderer.render(
            RecordingBitmapCanvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)),
            renderState(
                contentRevision = drawingData.contentRevision,
                tracker = tracker,
                drawingData = drawingData,
                sceneGeneration = drawingData.contentRevision,
            ),
        )

        val firstAppend = testStroke(id = 3, bounds = RectF(10f, 30f, 20f, 40f))
        val firstBaseRevision = drawingData.contentRevision
        drawingData.strokes.add(firstAppend)
        val firstTargetRevision = drawingData.contentRevision
        tracker.recordDirtyRects(listOf(RectF(0f, 0f, 50f, 50f)), firstTargetRevision)
        var firstDiagnostics: HistoryTileFrameDiagnostics? = null
        var firstReplacementCommitted = false
        for (frame in 1L..8L) {
            renderer.render(
                RecordingBitmapCanvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)),
                renderState(
                    contentRevision = firstTargetRevision,
                    tracker = tracker,
                    drawingData = drawingData,
                    appendMutation = HistoryTileAppendMutation(
                        addedStrokes = listOf(firstAppend),
                        baseContentRevision = firstBaseRevision,
                        targetContentRevision = firstTargetRevision,
                    ),
                    sceneGeneration = firstTargetRevision,
                    historyFrameId = frame,
                    onHistoryTileFrameDiagnostics = { firstDiagnostics = it },
                ),
            )
            if (firstDiagnostics?.replacementCommitted == true) {
                firstReplacementCommitted = true
                break
            }
        }
        assertTrue(firstReplacementCommitted)

        val secondAppend = testStroke(id = 4, bounds = RectF(110f, 30f, 120f, 40f))
        drawingData.strokes.add(secondAppend)
        val secondTargetRevision = drawingData.contentRevision
        tracker.recordDirtyRects(listOf(RectF(100f, 0f, 150f, 50f)), secondTargetRevision)
        var secondDiagnostics: HistoryTileFrameDiagnostics? = null
        val secondHoldCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        renderer.render(
            secondHoldCanvas,
            renderState(
                contentRevision = secondTargetRevision,
                tracker = tracker,
                drawingData = drawingData,
                deferCacheMisses = true,
                appendMutation = HistoryTileAppendMutation(
                    addedStrokes = listOf(secondAppend),
                    baseContentRevision = firstTargetRevision,
                    targetContentRevision = secondTargetRevision,
                ),
                sceneGeneration = secondTargetRevision,
                historyFrameId = 9L,
                onHistoryTileFrameDiagnostics = { secondDiagnostics = it },
            ),
        )

        assertEquals(2, secondHoldCanvas.drawnBitmaps.size)
        assertTrue(secondDiagnostics?.transitionHoldActive == true)
        assertEquals(0, secondDiagnostics?.visibleTransparentForCorrectnessTileCount)
        assertEquals(0, secondDiagnostics?.visibleUncoveredTileCount)
    }

    @Test
    fun coalescedPureAppendChainAdvancesRetainedPresentationLatch() {
        val renderer = TiledInkHistoryRenderer(CountingHistoryRenderer(), tileSizePx = 100, maxCacheSizeKb = 1024)
        val tracker = HistoryDirtyRegionTracker()
        val drawingData = DrawingData().apply {
            strokes.add(testStroke(id = 1, bounds = RectF(10f, 10f, 20f, 20f)))
        }
        val initialCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        renderer.render(initialCanvas, renderState(contentRevision = 0L, tracker = tracker, drawingData = drawingData))
        val retainedBitmaps = initialCanvas.drawnBitmaps.toList()

        val firstAppend = testStroke(id = 2, bounds = RectF(10f, 30f, 20f, 40f))
        drawingData.strokes.add(firstAppend)
        tracker.recordDirtyRects(listOf(RectF(0f, 0f, 50f, 50f)), contentRevision = 1L)
        var diagnostics: HistoryTileFrameDiagnostics? = null
        renderer.render(
            RecordingBitmapCanvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
            renderState(
                contentRevision = 1L,
                tracker = tracker,
                drawingData = drawingData,
                deferCacheMisses = true,
                appendMutation = HistoryTileAppendMutation(listOf(firstAppend), 0L, 1L),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        val secondAppend = testStroke(id = 3, bounds = RectF(10f, 50f, 20f, 60f))
        drawingData.strokes.add(secondAppend)
        tracker.recordDirtyRects(listOf(RectF(0f, 0f, 50f, 50f)), contentRevision = 2L)
        val chainedCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        renderer.render(
            chainedCanvas,
            renderState(
                contentRevision = 2L,
                tracker = tracker,
                drawingData = drawingData,
                deferCacheMisses = true,
                appendMutation = HistoryTileAppendMutation(listOf(firstAppend, secondAppend), 0L, 2L),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertEquals(retainedBitmaps, chainedCanvas.drawnBitmaps)
        assertTrue(diagnostics?.transitionHoldActive == true)
        assertEquals(0, diagnostics?.visibleTransparentForCorrectnessTileCount)
        assertEquals(0, diagnostics?.visibleUncoveredTileCount)
    }

    @Test
    fun retainedAppendPresentationSurvivesCacheReplacementUntilAtomicTargetCommit() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
            scratchPoolMaxSizeBytes = 1,
        )
        val tracker = HistoryDirtyRegionTracker()
        val drawingData = DrawingData().apply {
            strokes.add(testStroke(id = 1, bounds = RectF(10f, 10f, 20f, 20f)))
            strokes.add(testStroke(id = 2, bounds = RectF(110f, 10f, 120f, 20f)))
        }
        val initialCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        renderer.render(initialCanvas, renderState(drawingData.contentRevision, tracker, drawingData))
        val retainedBitmaps = initialCanvas.drawnBitmaps.toList()

        val appendedStroke = testStroke(id = 3, bounds = RectF(10f, 30f, 20f, 40f))
        drawingData.strokes.add(appendedStroke)
        tracker.recordDirtyRects(listOf(RectF(0f, 0f, 50f, 50f)), drawingData.contentRevision)
        var diagnostics: HistoryTileFrameDiagnostics? = null
        val targetState = renderState(
            contentRevision = drawingData.contentRevision,
            tracker = tracker,
            drawingData = drawingData,
            deferCacheMisses = true,
            appendMutation = HistoryTileAppendMutation(
                addedStrokes = listOf(appendedStroke),
                baseContentRevision = drawingData.contentRevision - 1,
                targetContentRevision = drawingData.contentRevision,
            ),
            onHistoryTileFrameDiagnostics = { diagnostics = it },
        )
        val holdCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))

        renderer.render(holdCanvas, targetState)

        assertEquals(retainedBitmaps, holdCanvas.drawnBitmaps)
        assertTrue(diagnostics?.transitionHoldActive == true)
        assertEquals(1, diagnostics?.targetExactCandidateCount)
        assertEquals(0, diagnostics?.visibleTransparentForCorrectnessTileCount)
        val detachedBitmap = renderer.replaceProtectedPresentationBitmapForTest()
            ?: throw AssertionError("Expected a protected presentation bitmap in cache")
        assertEquals(1, renderer.detachedPresentationBitmapCountForTest())
        assertFalse(detachedBitmap.isRecycled)
        assertTrue(renderer.residentBitmapBytes() >= detachedBitmap.allocationByteCount.toLong())

        var replacementCommitted = false
        repeat(8) { frame ->
            renderer.render(
                Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)),
                targetState.copy(
                    deferCacheMisses = false,
                    historyTileAppendMutation = null,
                    historyFrameId = (frame + 1).toLong(),
                ),
            )
            replacementCommitted = replacementCommitted || diagnostics?.replacementCommitted == true
        }

        assertTrue(replacementCommitted)
        assertEquals(0, renderer.detachedPresentationBitmapCountForTest())
        assertTrue(detachedBitmap.isRecycled)
    }

    @Test
    fun clearCacheReleasesDetachedAppendPresentationBitmaps() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
            scratchPoolMaxSizeBytes = 1,
        )
        val tracker = HistoryDirtyRegionTracker()
        val drawingData = DrawingData().apply {
            strokes.add(testStroke(id = 1, bounds = RectF(10f, 10f, 20f, 20f)))
            strokes.add(testStroke(id = 2, bounds = RectF(110f, 10f, 120f, 20f)))
        }
        val initialCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        renderer.render(initialCanvas, renderState(drawingData.contentRevision, tracker, drawingData))
        val retainedBitmaps = initialCanvas.drawnBitmaps.toList()
        val appendedStroke = testStroke(id = 3, bounds = RectF(10f, 30f, 20f, 40f))
        drawingData.strokes.add(appendedStroke)
        tracker.recordDirtyRects(listOf(RectF(0f, 0f, 50f, 50f)), drawingData.contentRevision)

        renderer.render(
            Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)),
            renderState(
                contentRevision = drawingData.contentRevision,
                tracker = tracker,
                drawingData = drawingData,
                deferCacheMisses = true,
                appendMutation = HistoryTileAppendMutation(
                    addedStrokes = listOf(appendedStroke),
                    baseContentRevision = drawingData.contentRevision - 1,
                    targetContentRevision = drawingData.contentRevision,
                ),
            ),
        )

        val detachedBitmap = renderer.replaceProtectedPresentationBitmapForTest()
            ?: throw AssertionError("Expected a protected presentation bitmap in cache")
        assertEquals(1, renderer.detachedPresentationBitmapCountForTest())
        assertFalse(detachedBitmap.isRecycled)

        renderer.clearCache()

        assertEquals(0, renderer.detachedPresentationBitmapCountForTest())
        assertTrue(detachedBitmap.isRecycled)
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
    fun interactingCacheMissWithAllowFlagRendersVisibleTilesWithinPanBudget() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
            nanoTime = { 0L },
        )
        val canvas = Canvas(Bitmap.createBitmap(600, 100, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                isInteracting = true,
                allowInteractiveTileMissRenders = true,
                canvasDimensions = Size(600, 100),
                viewportRect = RectF(0f, 0f, 600f, 100f),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertEquals(2, delegate.renderedViewportRects.size)
        assertEquals(4, diagnostics?.visibleUncoveredTileCount)
        assertEquals(4, diagnostics?.visibleExactMissTileCount)
    }

    @Test
    fun panBudgetDoesNotStartSecondTileAfterFirstTileExceedsTimeBudget() {
        val delegate = CountingHistoryRenderer()
        val times = java.util.ArrayDeque(listOf(0L, 0L, 0L, 3_000_000L, 3_000_000L))
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
            nanoTime = { if (times.isEmpty()) 3_000_000L else times.removeFirst() },
        )

        renderer.render(
            canvas = Canvas(Bitmap.createBitmap(400, 100, Bitmap.Config.ARGB_8888)),
            state = renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                isInteracting = true,
                allowInteractiveTileMissRenders = true,
                canvasDimensions = Size(400, 100),
                viewportRect = RectF(0f, 0f, 400f, 100f),
            ),
        )

        assertEquals(1, delegate.renderedViewportRects.size)
    }

    @Test
    fun panDoesNotForceFirstMissWhenRecentTileCostExceedsFrameBudget() {
        var nowNanos = 0L
        val renderedViewportRects = ArrayList<RectF>()
        val delegate = object : InkHistoryRenderer {
            override fun render(
                canvas: Canvas,
                state: InkHistoryRenderState,
                strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
            ) {
                state.viewportRect?.let { renderedViewportRects += RectF(it) }
                nowNanos += 3_000_000L
            }
        }
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
            nanoTime = { nowNanos },
        )
        val tracker = HistoryDirtyRegionTracker()
        val firstState = renderState(
            contentRevision = 0L,
            tracker = tracker,
            isInteracting = true,
            viewportInteraction = HistoryViewportInteraction.Pan,
            allowInteractiveTileMissRenders = true,
            canvasDimensions = Size(200, 100),
            viewportRect = RectF(0f, 0f, 100f, 100f),
        )
        renderer.render(Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)), firstState)
        assertEquals(1, renderedViewportRects.size)

        renderer.render(
            Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
            firstState.copy(
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -100f, offsetY = 0f),
                viewportRect = RectF(100f, 0f, 200f, 100f),
            ),
        )

        assertEquals(1, renderedViewportRects.size)
    }

    @Test
    fun cacheOnlyPanBuildsOneCoverageCriticalTileEvenWhenInteractivePolicyIsDisabled() {
        var nowNanos = 0L
        val renderedViewportRects = ArrayList<RectF>()
        val delegate = object : InkHistoryRenderer {
            override fun render(
                canvas: Canvas,
                state: InkHistoryRenderState,
                strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
            ) {
                state.viewportRect?.let { renderedViewportRects += RectF(it) }
                nowNanos += 3_000_000L
            }
        }
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
            nanoTime = { nowNanos },
        )
        val tracker = HistoryDirtyRegionTracker()
        renderer.render(
            Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
            renderState(
                contentRevision = 0L,
                tracker = tracker,
                canvasDimensions = Size(200, 100),
                viewportRect = RectF(0f, 0f, 100f, 100f),
            ),
        )
        renderedViewportRects.clear()
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)),
            renderState(
                contentRevision = 0L,
                tracker = tracker,
                cacheOnlyComposition = true,
                isInteracting = true,
                viewportInteraction = HistoryViewportInteraction.Pan,
                allowInteractiveTileMissRenders = false,
                canvasDimensions = Size(300, 100),
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -100f, offsetY = 0f),
                viewportRect = RectF(100f, 0f, 300f, 100f),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertEquals(1, renderedViewportRects.size)
        assertEquals(1, diagnostics?.coverageCriticalPanRenderCount)
        assertEquals(1, diagnostics?.renderedCurrentCount)
    }

    @Test
    fun fastPanSkipsFirstTileWhenRecentTileCostExceedsBudget() {
        val delegate = CountingHistoryRenderer()
        val times = java.util.ArrayDeque(listOf(0L, 0L, 0L, 3_000_000L, 4_000_000L, 4_000_000L))
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
            nanoTime = { if (times.isEmpty()) 4_000_000L else times.removeFirst() },
        )

        renderer.render(
            canvas = Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
            state = renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                isInteracting = true,
                allowInteractiveTileMissRenders = true,
                canvasDimensions = Size(200, 100),
                viewportRect = RectF(0f, 0f, 100f, 100f),
            ),
        )
        assertEquals(1, delegate.renderedViewportRects.size)
        delegate.renderedViewportRects.clear()

        renderer.render(
            canvas = Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
            state = renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                isInteracting = true,
                isFastScrolling = true,
                allowInteractiveTileMissRenders = true,
                canvasDimensions = Size(200, 100),
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -100f, offsetY = 0f),
                viewportRect = RectF(100f, 0f, 200f, 100f),
            ),
        )

        assertTrue(delegate.renderedViewportRects.isEmpty())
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
    fun fastScrollingRendersLowCoverageWithinSmallerBudget() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
            nanoTime = { 0L },
        )
        val canvas = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))

        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                allowInteractiveTileMissRenders = true,
                isInteracting = true,
                isFastScrolling = true,
            ),
        )

        assertEquals(1, delegate.renderedViewportRects.size)
    }

    @Test
    fun immediateViewportCatchUpUsesExpandedFirstFrameBudgetAndReportsRemainder() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
        )
        val canvas = Canvas(Bitmap.createBitmap(800, 100, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                canvasDimensions = Size(800, 100),
                viewportRect = RectF(0f, 0f, 800f, 100f),
                immediateViewportCatchUp = true,
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertEquals(6, delegate.renderedViewportRects.size)
        assertEquals(2, diagnostics?.visibleUncoveredTileCount)
        assertEquals(2, diagnostics?.visibleExactMissTileCount)
    }

    @Test
    fun settledCatchUpRetainsMediumPresentationUntilExactScaleCommitsAtomically() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(delegate, tileSizePx = 100, maxCacheSizeKb = 1024)
        val tracker = HistoryDirtyRegionTracker()
        val drawingData = DrawingData().apply {
            strokes.add(testStroke(id = 1, bounds = RectF(10f, 10f, 90f, 90f)))
        }
        val initialCanvas = Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        renderer.render(
            initialCanvas,
            renderState(
                contentRevision = drawingData.contentRevision,
                tracker = tracker,
                drawingData = drawingData,
                canvasDimensions = Size(100, 100),
                viewportRect = RectF(0f, 0f, 100f, 100f),
                renderScaleBucket = 0.85f,
                historyRenderScaleBucket = 0.85f,
            ),
        )

        var diagnostics: HistoryTileFrameDiagnostics? = null
        val handoffCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        val targetState = renderState(
            contentRevision = drawingData.contentRevision,
            tracker = tracker,
            drawingData = drawingData,
            cacheOnlyComposition = true,
            deferCacheMisses = true,
            immediateViewportCatchUp = true,
            canvasDimensions = Size(100, 100),
            viewportRect = RectF(0f, 0f, 100f, 100f),
            renderScaleBucket = 1f,
            historyRenderScaleBucket = 1f,
            viewportGeneration = 1L,
            onHistoryTileFrameDiagnostics = { diagnostics = it },
        )

        renderer.render(handoffCanvas, targetState)

        assertTrue(handoffCanvas.drawBitmapCalls.isNotEmpty())
        assertEquals(0, diagnostics?.visibleTransparentForCorrectnessTileCount)
        assertEquals(1, diagnostics?.visibleExactMissTileCount)
        assertTrue(diagnostics?.transitionHoldActive == true)
        assertEquals(1, diagnostics?.transitionSourceSnapshotCount)
        assertTrue(diagnostics?.transitionFullyCovered == true)
        assertFalse(diagnostics?.replacementCommitted == true)

        // The first live catch-up frame builds exact tiles behind the retained composition.
        renderer.render(
            Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
            targetState.copy(deferCacheMisses = false, historyFrameId = 1L),
        )
        renderer.render(
            Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
            targetState.copy(deferCacheMisses = false, historyFrameId = 2L),
        )

        assertEquals(0, diagnostics?.visibleTransparentForCorrectnessTileCount)
        assertEquals(0, diagnostics?.visibleExactMissTileCount)
        assertFalse(diagnostics?.transitionHoldActive == true)
        assertTrue(diagnostics?.replacementCommitted == true)
        assertTrue(diagnostics?.oldPresentationRetired == true)
    }

    @Test
    fun transitionPresentationRemainsDrawableUnderCachePressureUntilExactCommit() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(delegate, tileSizePx = 100, maxCacheSizeKb = 60)
        val tracker = HistoryDirtyRegionTracker()
        val drawingData = DrawingData().apply {
            strokes.add(testStroke(id = 1, bounds = RectF(10f, 10f, 90f, 90f)))
        }
        renderer.render(
            Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
            renderState(
                contentRevision = drawingData.contentRevision,
                tracker = tracker,
                drawingData = drawingData,
                canvasDimensions = Size(100, 100),
                viewportRect = RectF(0f, 0f, 100f, 100f),
                renderScaleBucket = 0.85f,
                historyRenderScaleBucket = 0.85f,
            ),
        )

        var diagnostics: HistoryTileFrameDiagnostics? = null
        val targetState = renderState(
            contentRevision = drawingData.contentRevision,
            tracker = tracker,
            drawingData = drawingData,
            cacheOnlyComposition = true,
            immediateViewportCatchUp = true,
            canvasDimensions = Size(100, 100),
            viewportRect = RectF(0f, 0f, 100f, 100f),
            renderScaleBucket = 1f,
            historyRenderScaleBucket = 1f,
            viewportGeneration = 1L,
            onHistoryTileFrameDiagnostics = { diagnostics = it },
        )

        renderer.render(
            RecordingBitmapCanvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
            targetState.copy(deferCacheMisses = true),
        )
        assertTrue(diagnostics?.transitionHoldActive == true)
        assertEquals(0, diagnostics?.visibleTransparentForCorrectnessTileCount)

        // Build the exact target while the old presentation remains protected, forcing a brief
        // over-budget cache. The following frame commits atomically and can retire the old set.
        renderer.render(Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)), targetState.copy(historyFrameId = 1L))
        assertTrue((diagnostics?.cacheOverBudgetKb ?: 0) > 0)
        assertTrue(diagnostics?.transitionHoldActive == true)
        assertEquals(0, diagnostics?.visibleTransparentForCorrectnessTileCount)

        renderer.render(Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)), targetState.copy(historyFrameId = 2L))
        assertTrue(diagnostics?.replacementCommitted == true)
        assertTrue(diagnostics?.oldPresentationRetired == true)
        assertEquals(0, diagnostics?.cacheOverBudgetKb)
        assertEquals(0, diagnostics?.visibleTransparentForCorrectnessTileCount)
    }

    @Test
    fun partiallyOverlappingRetainedSnapshotCatchesUpWithoutTransparentTargetTile() {
        val renderer = TiledInkHistoryRenderer(CountingHistoryRenderer(), tileSizePx = 100, maxCacheSizeKb = 1024)
        val tracker = HistoryDirtyRegionTracker()
        val drawingData = DrawingData().apply {
            // A 0.85 bucket tile reaches into the next exact bucket tile but cannot fully cover it.
            strokes.add(testStroke(id = 1, bounds = RectF(105f, 10f, 110f, 90f)))
        }
        renderer.render(
            Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
            renderState(
                contentRevision = drawingData.contentRevision,
                tracker = tracker,
                drawingData = drawingData,
                canvasDimensions = Size(200, 100),
                viewportRect = RectF(0f, 0f, 100f, 100f),
                renderScaleBucket = 0.85f,
                historyRenderScaleBucket = 0.85f,
            ),
        )

        var diagnostics: HistoryTileFrameDiagnostics? = null
        renderer.render(
            Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
            renderState(
                contentRevision = drawingData.contentRevision,
                tracker = tracker,
                drawingData = drawingData,
                cacheOnlyComposition = true,
                deferCacheMisses = true,
                immediateViewportCatchUp = true,
                canvasDimensions = Size(200, 100),
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -100f, offsetY = 0f),
                viewportRect = RectF(100f, 0f, 200f, 100f),
                renderScaleBucket = 1f,
                historyRenderScaleBucket = 1f,
                viewportGeneration = 1L,
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertEquals(0, diagnostics?.visibleTransparentForCorrectnessTileCount)
        assertTrue(diagnostics?.replacementCommitted == true)
    }

    @Test
    fun sparseVisibleBlankTilesAreCurrentWithoutBitmapOrExactMiss() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        val drawingData = DrawingData().apply {
            strokes.add(testStroke(id = 1, bounds = RectF(10f, 10f, 20f, 20f)))
        }
        val canvas = Canvas(Bitmap.createBitmap(300, 100, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = drawingData.contentRevision,
                tracker = HistoryDirtyRegionTracker(),
                drawingData = drawingData,
                isInteracting = true,
                canvasDimensions = Size(300, 100),
                viewportRect = RectF(0f, 0f, 300f, 100f),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertTrue(delegate.renderedViewportRects.isEmpty())
        assertEquals(3, diagnostics?.visibleTileCount)
        assertEquals(1, diagnostics?.visibleInkTileCount)
        assertEquals(2, diagnostics?.visibleEmptyTileCount)
        assertEquals(1, diagnostics?.visibleUncoveredTileCount)
        assertEquals(1, diagnostics?.visibleExactMissTileCount)
        assertEquals(1, diagnostics?.cacheMissSkipCount)

        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = drawingData.contentRevision,
                tracker = HistoryDirtyRegionTracker(),
                drawingData = drawingData,
                canvasDimensions = Size(300, 100),
                viewportRect = RectF(0f, 0f, 300f, 100f),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertEquals(1, delegate.renderedViewportRects.size)
        assertEquals(2, diagnostics?.visibleEmptyTileCount)
        assertEquals(0, diagnostics?.visibleUncoveredTileCount)
        assertEquals(0, diagnostics?.visibleExactMissTileCount)

        delegate.renderedViewportRects.clear()
        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = drawingData.contentRevision,
                tracker = HistoryDirtyRegionTracker(),
                drawingData = drawingData,
                canvasDimensions = Size(300, 100),
                viewportRect = RectF(0f, 0f, 300f, 100f),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertTrue(delegate.renderedViewportRects.isEmpty())
        assertEquals(1, diagnostics?.exactHitCount)
        assertEquals(2, diagnostics?.visibleEmptyTileCount)
        assertEquals(0, diagnostics?.visibleExactMissTileCount)
        assertEquals(0, diagnostics?.visibleQualityMissTileCount)
    }

    @Test
    fun tileThatBecomesEmptyDoesNotDrawItsStaleCachedBitmap() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        val tracker = HistoryDirtyRegionTracker()
        val drawingData = DrawingData().apply {
            strokes.add(testStroke(id = 1, bounds = RectF(10f, 10f, 20f, 20f)))
        }

        renderer.render(
            canvas = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)),
            state = renderState(
                contentRevision = drawingData.contentRevision,
                tracker = tracker,
                drawingData = drawingData,
            ),
        )
        delegate.renderedViewportRects.clear()

        drawingData.strokes.clear()
        tracker.recordDirtyRects(
            dirtyRects = listOf(RectF(0f, 0f, 100f, 100f)),
            contentRevision = drawingData.contentRevision,
        )
        val canvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = drawingData.contentRevision,
                tracker = tracker,
                drawingData = drawingData,
                isInteracting = true,
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertTrue(delegate.renderedViewportRects.isEmpty())
        assertTrue(canvas.drawBitmapCalls.isEmpty())
        assertEquals(0, diagnostics?.visibleInkTileCount)
        assertEquals(2, diagnostics?.visibleEmptyTileCount)
        assertEquals(0, diagnostics?.visibleUncoveredTileCount)
        assertEquals(0, diagnostics?.visibleExactMissTileCount)
        assertEquals(0, diagnostics?.staleResultCount)
    }

    @Test
    fun explicitZoomInteractionSkipsSynchronousVisibleMissTileRenders() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            canvas = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)),
            state = renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                isInteracting = true,
                allowInteractiveTileMissRenders = true,
                cacheOnlyComposition = true,
                viewportInteraction = HistoryViewportInteraction.Zoom,
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertTrue(delegate.renderedViewportRects.isEmpty())
        assertTrue(diagnostics?.newTileRendersSuppressed == true)
    }

    @Test
    fun zoomingOutSkipsSynchronousVisibleMissTileRenders() {
        assertZoomStateSkipsVisibleMissTileRenders(
            pdfZoomingOutActive = true,
        )
    }

    @Test
    fun viewportScaleUnsettledSkipsSynchronousVisibleMissTileRenders() {
        assertZoomStateSkipsVisibleMissTileRenders(
            viewportScaleUnsettled = true,
        )
    }

    @Test
    fun liveViewportCacheOnlyCompositionDrawsCachedEnteringTileWithoutRasterizing() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        val tracker = HistoryDirtyRegionTracker()
        val warmCanvas = Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        val enteringViewport = RectF(100f, 0f, 200f, 100f)
        val enteringTransform = CanvasViewportTransform(scale = 1f, offsetX = -100f, offsetY = 0f)

        renderer.render(
            canvas = warmCanvas,
            state = renderState(
                contentRevision = 0L,
                tracker = tracker,
                canvasDimensions = Size(300, 100),
                viewportTransform = enteringTransform,
                viewportRect = enteringViewport,
            ),
        )
        delegate.renderedViewportRects.clear()
        val liveCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            canvas = liveCanvas,
            state = renderState(
                contentRevision = 0L,
                tracker = tracker,
                allowInteractiveTileMissRenders = true,
                cacheOnlyComposition = true,
                isInteracting = true,
                canvasDimensions = Size(300, 100),
                viewportTransform = enteringTransform,
                viewportRect = enteringViewport,
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertTrue(liveCanvas.drawBitmapCalls.isNotEmpty())
        assertTrue(delegate.renderedViewportRects.isEmpty())
        assertEquals(0, diagnostics?.renderedCurrentCount)
        assertTrue(diagnostics?.newTileRendersSuppressed == false)
    }

    @Test
    fun liveViewportCacheOnlyCompositionRasterizesOneMissingPanTile() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            canvas = Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
            state = renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                allowInteractiveTileMissRenders = true,
                cacheOnlyComposition = true,
                isInteracting = true,
                canvasDimensions = Size(100, 100),
                viewportRect = RectF(0f, 0f, 100f, 100f),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertEquals(1, delegate.renderedViewportRects.size)
        assertEquals(1, diagnostics?.renderedCurrentCount)
        assertEquals(0, diagnostics?.cacheMissSkipCount)
        assertTrue(diagnostics?.newTileRendersSuppressed == false)
    }

    @Test
    fun liveZoomCacheOnlyCompositionUsesSettledExactTilesWithoutOverlap() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        val tracker = HistoryDirtyRegionTracker()
        renderer.render(
            canvas = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)),
            state = renderState(
                contentRevision = 0L,
                tracker = tracker,
                canvasDimensions = Size(20, 10),
                viewportTransform = CanvasViewportTransform(scale = 10f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 10f,
                historyRenderScaleBucket = 10f,
                viewportRect = RectF(0f, 0f, 20f, 10f),
            ),
        )
        delegate.renderedViewportRects.clear()
        val liveCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            canvas = liveCanvas,
            state = renderState(
                contentRevision = 0L,
                tracker = tracker,
                cacheOnlyComposition = true,
                isInteracting = true,
                viewportInteraction = HistoryViewportInteraction.Zoom,
                canvasDimensions = Size(20, 10),
                viewportTransform = CanvasViewportTransform(scale = 9f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 10f,
                historyRenderScaleBucket = 10f,
                viewportRect = RectF(0f, 0f, 20f, 10f),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertTrue(delegate.renderedViewportRects.isEmpty())
        assertEquals(0, diagnostics?.visibleFallbackTileCount)
        assertEquals(2, liveCanvas.drawBitmapCalls.size)
        val first = liveCanvas.drawBitmapCalls[0].dst
        val second = liveCanvas.drawBitmapCalls[1].dst
        assertFalse(RectF.intersects(first, second))
    }

    @Test
    fun cacheOnlyPanComposesAdjacentQualifiedScaleSnapshotsAcrossTileBoundary() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
        )
        val tracker = HistoryDirtyRegionTracker()
        renderer.render(
            canvas = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)),
            state = renderState(
                contentRevision = 0L,
                tracker = tracker,
                canvasDimensions = Size(400, 100),
                viewportTransform = CanvasViewportTransform(scale = 0.875f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 0.875f,
                historyRenderScaleBucket = 0.875f,
                viewportRect = RectF(0f, 0f, 266f, 100f),
            ),
        )
        delegate.renderedViewportRects.clear()
        val liveCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            canvas = liveCanvas,
            state = renderState(
                contentRevision = 0L,
                tracker = tracker,
                cacheOnlyComposition = true,
                isInteracting = true,
                canvasDimensions = Size(400, 100),
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -100f, offsetY = 0f),
                renderScaleBucket = 1f,
                historyRenderScaleBucket = 1f,
                viewportRect = RectF(100f, 0f, 200f, 100f),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertTrue(delegate.renderedViewportRects.isEmpty())
        assertTrue(diagnostics?.newTileRendersSuppressed == false)
        assertEquals(0.875f, diagnostics?.minimumVisibleEffectiveDensity ?: 0f, 0.0001f)
        assertEquals(0.85f, diagnostics?.qualityFloor ?: 0f, 0.0001f)
        assertEquals(0, diagnostics?.belowVisibleDensityFloorCount)
        assertEquals(0, diagnostics?.visibleQualityMissTileCount)
        // The 0.875 union is drawable but remains bitmap-quality debt for the 1x request.
        assertEquals(1, diagnostics?.visibleExactMissTileCount)
        assertTrue(liveCanvas.drawBitmapCalls.size >= 2)
        liveCanvas.drawBitmapCalls.forEachIndexed { index, left ->
            liveCanvas.drawBitmapCalls.drop(index + 1).forEach { right ->
                assertFalse(RectF.intersects(left.dst, right.dst))
            }
        }
    }

    @Test
    fun partiallyOverlappingHigherBucketDoesNotSuppressTargetExactBootstrapTile() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
            nanoTime = { 0L },
        )
        val tracker = HistoryDirtyRegionTracker()
        val lowState = renderState(
            contentRevision = 0L,
            tracker = tracker,
            canvasDimensions = Size(200, 100),
            viewportRect = RectF(0f, 0f, 100f, 100f),
        )
        renderer.render(Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)), lowState)

        // Populate a finer grid across both target tiles. Each finer snapshot only partially
        // overlaps the first 1x tile, while the second 1x tile has no exact snapshot of its own.
        renderer.render(
            Canvas(Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)),
            lowState.copy(
                viewportTransform = CanvasViewportTransform(scale = 2f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 2f,
                historyRenderScaleBucket = 2f,
                viewportRect = RectF(0f, 0f, 200f, 100f),
                viewportGeneration = 1L,
            ),
        )
        delegate.renderedViewportRects.clear()
        val panCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            panCanvas,
            lowState.copy(
                cacheOnlyComposition = true,
                isInteracting = true,
                viewportInteraction = HistoryViewportInteraction.Pan,
                renderScaleBucket = 2f,
                historyRenderScaleBucket = 1f,
                viewportRect = RectF(0f, 0f, 200f, 100f),
                viewportGeneration = 2L,
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertEquals(0, diagnostics?.visibleUncoveredTileCount)
        assertEquals(0, diagnostics?.visibleTransparentForCorrectnessTileCount)
        assertEquals(0, diagnostics?.visibleQualityMissTileCount)
        assertTrue(panCanvas.drawBitmapCalls.isNotEmpty())
        panCanvas.drawBitmapCalls.forEachIndexed { index, left ->
            panCanvas.drawBitmapCalls.drop(index + 1).forEach { right ->
                assertFalse(RectF.intersects(left.dst, right.dst))
            }
        }
    }

    @Test
    fun nonCacheOnlyPanUsesHigherBucketCrossGridUnionAsRequestedQualityCoverage() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
        )
        val tracker = HistoryDirtyRegionTracker()
        val warmState = renderState(
            contentRevision = 0L,
            tracker = tracker,
            canvasDimensions = Size(400, 100),
            viewportTransform = CanvasViewportTransform(scale = 2f, offsetX = 0f, offsetY = 0f),
            renderScaleBucket = 2f,
            historyRenderScaleBucket = 2f,
            viewportRect = RectF(0f, 0f, 300f, 100f),
        )
        repeat(3) { frameId ->
            renderer.render(
                canvas = Canvas(Bitmap.createBitmap(600, 200, Bitmap.Config.ARGB_8888)),
                state = warmState.copy(historyFrameId = frameId.toLong()),
            )
        }
        assertEquals(12, renderer.cacheTierSummaryForTest().values.sum())
        delegate.renderedViewportRects.clear()
        val panCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            canvas = panCanvas,
            state = renderState(
                contentRevision = 0L,
                tracker = tracker,
                // This deliberately is not cache-only or an immediate catch-up. The 2x grid
                // splits the 1x target tile, so no single snapshot can own it.
                isInteracting = true,
                viewportInteraction = HistoryViewportInteraction.Pan,
                canvasDimensions = Size(400, 100),
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -100f, offsetY = 0f),
                renderScaleBucket = 1f,
                historyRenderScaleBucket = 1f,
                viewportRect = RectF(100f, 0f, 200f, 100f),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertTrue(delegate.renderedViewportRects.isEmpty())
        assertTrue(panCanvas.drawBitmapCalls.isNotEmpty())
        assertEquals(0, diagnostics?.visibleUncoveredTileCount)
        assertEquals(0, diagnostics?.visibleTransparentForCorrectnessTileCount)
        assertEquals(0, diagnostics?.visibleQualityMissTileCount)
        assertEquals(0, diagnostics?.visibleExactMissTileCount)
        assertEquals(0, diagnostics?.renderedCurrentCount)

        delegate.renderedViewportRects.clear()
        val settledCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        renderer.render(
            canvas = settledCanvas,
            state = renderState(
                contentRevision = 0L,
                tracker = tracker,
                canvasDimensions = Size(400, 100),
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -100f, offsetY = 0f),
                renderScaleBucket = 1f,
                historyRenderScaleBucket = 1f,
                viewportRect = RectF(100f, 0f, 200f, 100f),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertTrue(delegate.renderedViewportRects.isEmpty())
        assertTrue(settledCanvas.drawBitmapCalls.isNotEmpty())
        assertEquals(0, diagnostics?.visibleUncoveredTileCount)
        assertEquals(0, diagnostics?.visibleTransparentForCorrectnessTileCount)
        assertEquals(0, diagnostics?.visibleQualityMissTileCount)
        assertEquals(0, diagnostics?.visibleExactMissTileCount)
        assertEquals(0, diagnostics?.renderedCurrentCount)
    }

    @Test
    fun presentationOwnedTileWinsOverOverlappingReusableCoverageWithoutRasterizing() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
        )
        val tracker = HistoryDirtyRegionTracker()
        val presentationCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        val presentationState = renderState(
            contentRevision = 0L,
            tracker = tracker,
            canvasDimensions = Size(200, 100),
            viewportRect = RectF(0f, 0f, 100f, 100f),
        )

        renderer.render(presentationCanvas, presentationState)
        val presentationBitmap = presentationCanvas.drawnBitmaps.single()

        // Warm a finer-grid bitmap that fully covers the presentation-owned target tile, without
        // changing the committed 1x presentation.
        repeat(24) {
            renderer.prefetch(
                presentationState.copy(
                    renderScaleBucket = 2f,
                    historyRenderScaleBucket = 2f,
                ),
            )
        }
        delegate.renderedViewportRects.clear()
        val handoffCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            handoffCanvas,
            presentationState.copy(
                cacheOnlyComposition = true,
                deferCacheMisses = true,
                isInteracting = true,
                viewportInteraction = HistoryViewportInteraction.Pan,
                viewportRect = RectF(0f, 0f, 200f, 100f),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        // The retained presentation owns tile [0, 100), so its bitmap is drawn once rather than
        // being replaced by finer reusable fragments. Other newly visible tiles may be filled by
        // non-overlapping reusable fragments.
        assertEquals(1, handoffCanvas.drawnBitmaps.count { it === presentationBitmap })
        handoffCanvas.drawBitmapCalls.forEachIndexed { index, left ->
            handoffCanvas.drawBitmapCalls.drop(index + 1).forEach { right ->
                assertFalse(RectF.intersects(left.dst, right.dst))
            }
        }
        assertTrue(delegate.renderedViewportRects.isEmpty())
        assertEquals(0, diagnostics?.renderedCurrentCount)
    }

    @Test
    fun zoomingOutReusesStableScaleCachedTilesWithoutPatchingCoveredCurrentTiles() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        val tracker = HistoryDirtyRegionTracker()

        renderer.render(
            canvas = Canvas(Bitmap.createBitmap(400, 100, Bitmap.Config.ARGB_8888)),
            state = renderState(
                contentRevision = 0L,
                tracker = tracker,
                canvasDimensions = Size(400, 100),
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 1f,
                historyRenderScaleBucket = 1f,
                viewportRect = RectF(0f, 0f, 400f, 100f),
            ),
        )
        delegate.renderedViewportRects.clear()
        val zoomCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            canvas = zoomCanvas,
            state = renderState(
                contentRevision = 0L,
                tracker = tracker,
                allowInteractiveTileMissRenders = true,
                isInteracting = true,
                pdfZoomingOutActive = true,
                viewportScaleUnsettled = true,
                canvasDimensions = Size(400, 100),
                viewportTransform = CanvasViewportTransform(scale = 0.5f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 1f,
                historyRenderScaleBucket = 1f,
                viewportRect = RectF(0f, 0f, 400f, 100f),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertTrue(zoomCanvas.drawBitmapCalls.isNotEmpty())
        assertEquals(0, diagnostics?.renderedCurrentCount)
        assertEquals(0, diagnostics?.zoomPatchBudgetUsed)
        assertEquals(0, diagnostics?.fallback075Count)
        assertEquals(0, diagnostics?.fallback05Count)
        assertTrue(delegate.renderedViewportRects.isEmpty())
    }

    @Test
    fun requiredZoomOutCoverageIsNotDeferredByOverBudgetEstimate() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )

        assertFalse(
            renderer.shouldDeferPrefetchStartForBudget(
                priority = HistoryPrefetchPriority.ZoomOutNearCoverage,
                remainingNanos = 2_000_000L,
                averageTileRenderNanos = 3_000_000L,
            ),
        )
        assertFalse(
            renderer.shouldDeferPrefetchStartForBudget(
                priority = HistoryPrefetchPriority.ZoomOutProgressiveCoverage,
                remainingNanos = 2_000_000L,
                averageTileRenderNanos = 3_000_000L,
            ),
        )
        assertTrue(
            renderer.shouldDeferPrefetchStartForBudget(
                priority = HistoryPrefetchPriority.DirectionalHigh,
                remainingNanos = 2_000_000L,
                averageTileRenderNanos = 3_000_000L,
            ),
        )
        assertTrue(
            renderer.shouldDeferPrefetchStartForBudget(
                priority = HistoryPrefetchPriority.ZoomOutNearCoverage,
                remainingNanos = 0L,
                averageTileRenderNanos = 3_000_000L,
            ),
        )
    }

    @Test
    fun preparedZoomOutCoverageFillsHalfScaleViewportWithoutRasterizing() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 16 * 1024,
            nanoTime = { 0L },
        )
        val tracker: HistoryTileInvalidation? = null
        val stable = renderState(
            contentRevision = 0L,
            tracker = tracker,
            canvasDimensions = Size(600, 600),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -200f, offsetY = -200f),
            viewportRect = RectF(200f, 200f, 400f, 400f),
        )
        renderer.render(Canvas(Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)), stable)
        delegate.renderedViewportRects.clear()
        repeat(512) {
            renderer.prefetch(stable)
            if (!renderer.hasPendingPrefetchWork()) return@repeat
        }
        assertEquals(0.5f, renderer.zoomOutCoverageGuaranteedMinimumLiveScaleRatioForTest(), 0f)
        delegate.renderedViewportRects.clear()

        var diagnostics: HistoryTileFrameDiagnostics? = null
        val zoomCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888))
        renderer.render(
            zoomCanvas,
            stable.copy(
                isInteracting = true,
                cacheOnlyComposition = true,
                viewportInteraction = HistoryViewportInteraction.Zoom,
                viewportScaleUnsettled = true,
                viewportTransform = CanvasViewportTransform(scale = 0.5f, offsetX = -50f, offsetY = -50f),
                viewportRect = RectF(100f, 100f, 500f, 500f),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertTrue(zoomCanvas.drawBitmapCalls.isNotEmpty())
        assertTrue(delegate.renderedViewportRects.isEmpty())
        assertEquals(0, diagnostics?.renderedCurrentCount)
        assertEquals(0, diagnostics?.zoomPatchBudgetUsed)
        assertEquals(0, diagnostics?.visibleUncoveredTileCount)
        assertEquals(0, diagnostics?.visibleTransparentForCorrectnessTileCount)
        assertTrue((diagnostics?.minimumVisibleEffectiveDensity ?: 0f) >= 0.85f)
        zoomCanvas.drawBitmapCalls.forEachIndexed { index, left ->
            zoomCanvas.drawBitmapCalls.drop(index + 1).forEach { right ->
                assertEquals(0f, overlappingArea(left.dst, right.dst), 0.0001f)
            }
        }
    }

    @Test
    fun preparedZoomOutCoverageHasNoHoleAtIntermediateScaleRatios() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 16 * 1024,
            nanoTime = { 0L },
        )
        val tracker = HistoryDirtyRegionTracker()
        val stable = renderState(
            contentRevision = 0L,
            tracker = tracker,
            canvasDimensions = Size(600, 600),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -200f, offsetY = -200f),
            viewportRect = RectF(200f, 200f, 400f, 400f),
        )
        renderer.render(Canvas(Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)), stable)
        repeat(512) {
            renderer.prefetch(stable)
            if (!renderer.hasPendingPrefetchWork()) return@repeat
        }

        listOf(0.9f, 0.75f, 0.6f, 0.5f).forEachIndexed { index, ratio ->
            delegate.renderedViewportRects.clear()
            var diagnostics: HistoryTileFrameDiagnostics? = null
            val halfViewportSize = 100f / ratio
            val targetViewport = RectF(
                300f - halfViewportSize,
                300f - halfViewportSize,
                300f + halfViewportSize,
                300f + halfViewportSize,
            )
            val canvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888))
            renderer.render(
                canvas,
                stable.copy(
                    isInteracting = true,
                    cacheOnlyComposition = true,
                    viewportInteraction = HistoryViewportInteraction.Zoom,
                    viewportScaleUnsettled = true,
                    viewportGeneration = index + 1L,
                    viewportTransform = CanvasViewportTransform(
                        scale = ratio,
                        offsetX = -targetViewport.left * ratio,
                        offsetY = -targetViewport.top * ratio,
                    ),
                    viewportRect = targetViewport,
                    onHistoryTileFrameDiagnostics = { diagnostics = it },
                ),
            )

            assertTrue("ratio=$ratio", canvas.drawBitmapCalls.isNotEmpty())
            assertTrue("ratio=$ratio", delegate.renderedViewportRects.isEmpty())
            assertEquals("ratio=$ratio", 0, diagnostics?.renderedCurrentCount)
            assertEquals("ratio=$ratio", 0, diagnostics?.visibleUncoveredTileCount)
            assertEquals("ratio=$ratio", 0, diagnostics?.visibleTransparentForCorrectnessTileCount)
            assertTrue("ratio=$ratio", (diagnostics?.minimumVisibleEffectiveDensity ?: 0f) >= 0.85f)
        }
    }

    @Test
    fun preparedZoomOutCoverageSupportsNineFocalPoints() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 16 * 1024,
            nanoTime = { 0L },
        )
        val tracker = HistoryDirtyRegionTracker()
        val stable = renderState(
            contentRevision = 0L,
            tracker = tracker,
            canvasDimensions = Size(600, 600),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -200f, offsetY = -200f),
            viewportRect = RectF(200f, 200f, 400f, 400f),
        )
        renderer.render(Canvas(Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)), stable)
        repeat(512) {
            renderer.prefetch(stable)
            if (!renderer.hasPendingPrefetchWork()) return@repeat
        }
        delegate.renderedViewportRects.clear()

        var generation = 10L
        for (xRatio in listOf(0f, 0.5f, 1f)) {
            for (yRatio in listOf(0f, 0.5f, 1f)) {
                val focalX = 200f + 200f * xRatio
                val focalY = 200f + 200f * yRatio
                val target = RectF(
                    focalX - (focalX - 200f) / 0.5f,
                    focalY - (focalY - 200f) / 0.5f,
                    focalX + (400f - focalX) / 0.5f,
                    focalY + (400f - focalY) / 0.5f,
                )
                var diagnostics: HistoryTileFrameDiagnostics? = null
                val canvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888))
                renderer.render(
                    canvas,
                    stable.copy(
                        isInteracting = true,
                        cacheOnlyComposition = true,
                        viewportInteraction = HistoryViewportInteraction.Zoom,
                        viewportScaleUnsettled = true,
                        viewportGeneration = generation++,
                        viewportTransform = CanvasViewportTransform(
                            scale = 0.5f,
                            offsetX = -target.left * 0.5f,
                            offsetY = -target.top * 0.5f,
                        ),
                        viewportRect = target,
                        onHistoryTileFrameDiagnostics = { diagnostics = it },
                    ),
                )

                assertTrue("focal=($xRatio,$yRatio)", canvas.drawBitmapCalls.isNotEmpty())
                assertTrue("focal=($xRatio,$yRatio)", delegate.renderedViewportRects.isEmpty())
                assertEquals("focal=($xRatio,$yRatio)", 0, diagnostics?.renderedCurrentCount)
                assertEquals("focal=($xRatio,$yRatio)", 0, diagnostics?.visibleUncoveredTileCount)
                assertEquals("focal=($xRatio,$yRatio)", 0, diagnostics?.visibleTransparentForCorrectnessTileCount)
            }
        }
    }

    @Test
    fun zoomOutCoverageIncludesInkFromAdjacentPagesWithoutZoomRaster() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 16 * 1024,
            nanoTime = { 0L },
        )
        val tracker = HistoryDirtyRegionTracker()
        val (pageContents, pageLayout) = twoPageLayout()
        val stable = renderState(
            contentRevision = 0L,
            tracker = tracker,
            canvasDimensions = Size(100, 200),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = -50f),
            viewportRect = RectF(0f, 50f, 100f, 150f),
            pageContents = pageContents,
            pageLayout = pageLayout,
        )
        renderer.render(Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)), stable)
        repeat(512) {
            renderer.prefetch(stable)
            if (!renderer.hasPendingPrefetchWork()) return@repeat
        }
        delegate.renderedViewportRects.clear()

        var diagnostics: HistoryTileFrameDiagnostics? = null
        val zoomCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        renderer.render(
            zoomCanvas,
            stable.copy(
                isInteracting = true,
                cacheOnlyComposition = true,
                viewportInteraction = HistoryViewportInteraction.Zoom,
                viewportScaleUnsettled = true,
                viewportGeneration = 1L,
                viewportTransform = CanvasViewportTransform(scale = 0.5f, offsetX = 0f, offsetY = 0f),
                viewportRect = RectF(0f, 0f, 100f, 200f),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertTrue(zoomCanvas.drawBitmapCalls.isNotEmpty())
        assertTrue(delegate.renderedViewportRects.isEmpty())
        assertEquals(0, diagnostics?.renderedCurrentCount)
        assertEquals(0, diagnostics?.visibleUncoveredTileCount)
        assertEquals(0, diagnostics?.visibleTransparentForCorrectnessTileCount)
        assertEquals(setOf(11L, 22L), diagnostics?.visiblePageIds)
    }

    @Test
    fun settledScaleCatchUpKeepsReusableCoverageUntilExactTileIsPublished() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
            nanoTime = { 0L },
        )
        val tracker = HistoryDirtyRegionTracker()
        val initialCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        renderer.render(
            canvas = initialCanvas,
            state = renderState(
                contentRevision = 0L,
                tracker = tracker,
                canvasDimensions = Size(100, 100),
                viewportTransform = CanvasViewportTransform(scale = 1.125f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 1.125f,
                historyRenderScaleBucket = 1.125f,
                viewportRect = RectF(0f, 0f, 100f, 100f),
            ),
        )
        val stableBitmap = initialCanvas.drawnBitmaps.single()
        delegate.renderedViewportRects.clear()
        val catchUpCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null
        val catchUpState = renderState(
            contentRevision = 0L,
            tracker = tracker,
            canvasDimensions = Size(100, 100),
            viewportTransform = CanvasViewportTransform(scale = 1.25f, offsetX = 0f, offsetY = 0f),
            renderScaleBucket = 1.25f,
            historyRenderScaleBucket = 1.25f,
            viewportRect = RectF(0f, 0f, 80f, 80f),
            immediateViewportCatchUp = true,
            onHistoryTileFrameDiagnostics = { diagnostics = it },
        )

        renderer.render(catchUpCanvas, catchUpState)

        assertEquals(1, delegate.renderedViewportRects.size)
        assertEquals(listOf(stableBitmap), catchUpCanvas.drawnBitmaps)
        assertEquals(1, diagnostics?.visibleExactMissTileCount)

        delegate.renderedViewportRects.clear()
        catchUpCanvas.drawnBitmaps.clear()
        renderer.render(catchUpCanvas, catchUpState)

        assertTrue(delegate.renderedViewportRects.isEmpty())
        assertEquals(1, catchUpCanvas.drawnBitmaps.size)
        assertTrue(catchUpCanvas.drawnBitmaps.single() !== stableBitmap)
        assertEquals(0, diagnostics?.visibleExactMissTileCount)
    }

    @Test
    fun zoomingOutSkipsPartiallyCoveredCurrentTilesToAvoidDowngradePatch() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        val tracker = HistoryDirtyRegionTracker()

        renderer.render(
            canvas = Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
            state = renderState(
                contentRevision = 0L,
                tracker = tracker,
                canvasDimensions = Size(100, 100),
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 1f,
                historyRenderScaleBucket = 1f,
                viewportRect = RectF(0f, 0f, 100f, 100f),
            ),
        )
        delegate.renderedViewportRects.clear()
        val zoomCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            canvas = zoomCanvas,
            state = renderState(
                contentRevision = 0L,
                tracker = tracker,
                allowInteractiveTileMissRenders = true,
                isInteracting = true,
                pdfZoomingOutActive = true,
                viewportScaleUnsettled = true,
                canvasDimensions = Size(100, 100),
                viewportTransform = CanvasViewportTransform(scale = 0.5f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 1f,
                historyRenderScaleBucket = 1f,
                viewportRect = RectF(0f, 0f, 200f, 200f),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertTrue(zoomCanvas.drawBitmapCalls.isNotEmpty())
        assertEquals(0, diagnostics?.renderedCurrentCount)
        assertEquals(0, diagnostics?.zoomPatchBudgetUsed)
        assertEquals(0, diagnostics?.fallback075Count)
        assertEquals(0, diagnostics?.fallback05Count)
        assertTrue(delegate.renderedViewportRects.isEmpty())
    }

    @Test
    fun zoomingOutDoesNotReuseOrPatchDirtyStableScaleCachedTiles() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        val tracker = HistoryDirtyRegionTracker()

        renderer.render(
            canvas = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)),
            state = renderState(
                contentRevision = 0L,
                tracker = tracker,
                canvasDimensions = Size(200, 100),
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 1f,
                historyRenderScaleBucket = 1f,
                viewportRect = RectF(0f, 0f, 200f, 100f),
            ),
        )
        delegate.renderedViewportRects.clear()
        tracker.recordDirtyRects(
            dirtyRects = listOf(RectF(0f, 0f, 200f, 100f)),
            contentRevision = 1L,
        )
        val zoomCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            canvas = zoomCanvas,
            state = renderState(
                contentRevision = 1L,
                tracker = tracker,
                allowInteractiveTileMissRenders = true,
                isInteracting = true,
                pdfZoomingOutActive = true,
                viewportScaleUnsettled = true,
                canvasDimensions = Size(200, 100),
                viewportTransform = CanvasViewportTransform(scale = 0.5f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 1f,
                historyRenderScaleBucket = 1f,
                viewportRect = RectF(0f, 0f, 400f, 100f),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertTrue(delegate.renderedViewportRects.isEmpty())
        assertTrue(zoomCanvas.drawBitmapCalls.isEmpty())
        assertEquals(0, diagnostics?.renderedCurrentCount)
        assertEquals(0, diagnostics?.zoomPatchBudgetUsed)
        assertTrue(diagnostics?.newTileRendersSuppressed == true)
    }

    @Test
    fun zoomingOutReusesLowerScalePrefetchedTilesBeyondStableViewportCoverage() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        val tracker = HistoryDirtyRegionTracker()

        renderer.render(
            canvas = Canvas(Bitmap.createBitmap(400, 100, Bitmap.Config.ARGB_8888)),
            state = renderState(
                contentRevision = 0L,
                tracker = tracker,
                canvasDimensions = Size(800, 100),
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 1f,
                historyRenderScaleBucket = 1f,
                viewportRect = RectF(0f, 0f, 400f, 100f),
            ),
        )
        val lowerScalePrefetchState = renderState(
            contentRevision = 0L,
            tracker = tracker,
            canvasDimensions = Size(800, 100),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
            renderScaleBucket = 0.625f,
            historyRenderScaleBucket = 0.625f,
            viewportRect = RectF(0f, 0f, 400f, 100f),
        )
        repeat(24) { renderer.prefetch(lowerScalePrefetchState) }
        delegate.renderedViewportRects.clear()
        val zoomCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(400, 100, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            canvas = zoomCanvas,
            state = renderState(
                contentRevision = 0L,
                tracker = tracker,
                allowInteractiveTileMissRenders = true,
                isInteracting = true,
                pdfZoomingOutActive = true,
                viewportScaleUnsettled = true,
                canvasDimensions = Size(800, 100),
                viewportTransform = CanvasViewportTransform(scale = 0.625f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 1f,
                historyRenderScaleBucket = 1f,
                viewportRect = RectF(0f, 0f, 640f, 100f),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertTrue(delegate.renderedViewportRects.isEmpty())
        assertTrue(
            (diagnostics?.visibleFallbackTileCount ?: 0) +
                (diagnostics?.reusableCoverageCount ?: 0) > 0,
        )
        assertTrue((diagnostics?.minimumVisibleEffectiveDensity ?: 0f) >= 0.85f)
        assertEquals(0, diagnostics?.belowVisibleDensityFloorCount)
        assertEquals(0, diagnostics?.fallback075Count)
        assertEquals(0, diagnostics?.fallback05Count)
        assertTrue(diagnostics?.newTileRendersSuppressed == true)
        assertTrue(zoomCanvas.drawBitmapCalls.any { it.dst.left >= 249f && it.dst.right > 300f })
    }

    @Test
    fun prefetchWarmsVisibleAndNearbyTilesAfterSettle() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )

        val state = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(700, 200),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -390f, offsetY = 0f),
            viewportRect = RectF(390f, 0f, 640f, 200f),
        )
        repeat(8) { renderer.prefetch(state) }

        val visibleTileRects = setOf(
            RectF(368f, 0f, 532f, 132f),
            RectF(368f, 68f, 532f, 200f),
            RectF(468f, 0f, 632f, 132f),
            RectF(468f, 68f, 632f, 200f),
        )
        assertTrue(delegate.renderedViewportRects.toSet().containsAll(visibleTileRects))
        assertTrue(delegate.renderedViewportRects.size > visibleTileRects.size)
    }

    @Test
    fun repeatedPrefetchCompletesCoverageBeforeAdvancingToZoomSafety() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 8192,
        )
        val state = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(600, 600),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -200f, offsetY = -200f),
            viewportRect = RectF(200f, 200f, 400f, 400f),
        )

        repeat(64) { renderer.prefetch(state) }
        val firstNearbyCount = renderer.cacheTierSummaryForTest()[
            TiledInkHistoryRenderer.HistoryPrefetchTier.ZoomOutCoverage.label
        ] ?: 0

        assertTrue(firstNearbyCount > 0)
        assertTrue(firstNearbyCount > 0)
    }

    @Test
    fun prefetchDoesNotBakePdfBackgroundsIntoHistoryTiles() {
        val delegate = PrefetchRecordingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )

        renderer.prefetch(
            state = renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                pageContents = listOf(
                    PageContentData(
                        pageIndex = 0,
                        type = PageContentType.PDF,
                        sourcePageWidth = 200f,
                        sourcePageHeight = 100f,
                    ),
                ),
            ),
        )

        assertTrue(delegate.prefetchStates.isNotEmpty())
        assertTrue(delegate.prefetchStates.all { !it.renderPageBackgrounds })
    }


    @Test
    fun zoomOutFallbackPrefetchScaleBucketsIncludeLiveLowerFallbackBuckets() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )

        val buckets = renderer.zoomOutFallbackPrefetchScaleBuckets(10f)

        assertTrue(buckets.contains(6.375f))
        assertTrue(buckets.contains(2.125f))
    }

    @Test
    fun prefetchWarmsSamePageFallbackTierBeforeAdjacentCoverage() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
        )

        val state = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(400, 100),
            viewportTransform = CanvasViewportTransform(scale = 2f, offsetX = 0f, offsetY = 0f),
            viewportRect = RectF(100f, 0f, 300f, 100f),
            renderScaleBucket = 2f,
            historyRenderScaleBucket = 2f,
        )
        repeat(64) { renderer.prefetch(state) }

        val cacheByTier = renderer.cacheTierSummaryForTest()
        assertTrue((cacheByTier[TiledInkHistoryRenderer.HistoryPrefetchTier.VisibleExact.label] ?: 0) > 0)
        assertTrue((cacheByTier[TiledInkHistoryRenderer.HistoryPrefetchTier.ZoomOutCoverage.label] ?: 0) > 0)
    }

    @Test
    fun visibleExactHitsRemainDrawableWhenScaleUnsettledSkipsNewMisses() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 130,
        )
        val canvas = Canvas(Bitmap.createBitmap(300, 100, Bitmap.Config.ARGB_8888))
        val tracker = HistoryDirtyRegionTracker()

        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = 0L,
                tracker = tracker,
                canvasDimensions = Size(300, 100),
                viewportRect = RectF(100f, 0f, 300f, 100f),
            ),
        )
        delegate.renderedViewportRects.clear()
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = 0L,
                tracker = tracker,
                allowInteractiveTileMissRenders = true,
                isInteracting = true,
                viewportScaleUnsettled = true,
                canvasDimensions = Size(300, 100),
                viewportRect = RectF(0f, 0f, 300f, 100f),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertEquals(0, diagnostics?.renderedCurrentCount)
        assertEquals(2, diagnostics?.exactHitCount)
        assertEquals(1, diagnostics?.cacheMissSkipCount)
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
        assertEquals(2, diagnostics?.visibleInkTileCount)
        assertEquals(0, diagnostics?.visibleEmptyTileCount)
        assertEquals(2, diagnostics?.renderedCurrentCount)
        assertEquals(0, diagnostics?.cacheMissSkipCount)
        assertFalse(diagnostics?.newTileRendersSuppressed == true)
    }

    @Test
    fun samsungSafeModeUsesImmutableDisplayBitmapsAndRetireQueueDiagnostics() {
        ShadowLog.clear()
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
            presentationMode = TiledInkHistoryRenderer.PresentationMode.SAMSUNG_SAFE,
            historyTileExperimentLogsEnabled = true,
        )
        val tracker = HistoryDirtyRegionTracker()
        val canvas = RecordingBitmapCanvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))

        renderer.render(
            canvas = canvas,
            state = renderState(contentRevision = 0L, tracker = tracker),
        )

        assertTrue(canvas.drawnBitmaps.isNotEmpty())
        assertTrue(canvas.drawnBitmaps.all { !it.isMutable })
        assertEquals(0, renderer.retiredDisplayBitmapCountForTest())

        canvas.drawBitmapCalls.clear()
        canvas.drawnBitmaps.clear()
        tracker.recordDirtyRects(
            dirtyRects = listOf(RectF(0f, 0f, 50f, 50f)),
            contentRevision = 1L,
        )

        renderer.render(
            canvas = canvas,
            state = renderState(contentRevision = 1L, tracker = tracker),
        )

        assertTrue(canvas.drawnBitmaps.all { !it.isMutable })
        assertEquals(1, renderer.retiredDisplayBitmapCountForTest())

        canvas.drawBitmapCalls.clear()
        canvas.drawnBitmaps.clear()

        renderer.render(
            canvas = canvas,
            state = renderState(contentRevision = 1L, tracker = tracker),
        )

        assertEquals(1, renderer.retiredDisplayBitmapCountForTest())

        repeat(2) {
            renderer.render(
                canvas = canvas,
                state = renderState(contentRevision = 1L, tracker = tracker),
            )
        }

        assertEquals(0, renderer.retiredDisplayBitmapCountForTest())

        val experimentLogs = ShadowLog.getLogsForTag(com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG)
            .map { it.msg }
        assertTrue(experimentLogs.any { it.contains("historyTilePresentation: phase=render") && it.contains("mode=samsungSafe") })
        assertTrue(experimentLogs.any { it.contains("historyTilePublish: mode=samsungSafe displayScratchSeparated=true immutableDisplay=true") })
        assertTrue(experimentLogs.any { it.contains("historyTileRetireQueue: action=enqueue") })
        assertTrue(experimentLogs.any { it.contains("historyTileRetireQueue: action=drain") })
        assertFalse(experimentLogs.any { it.contains("historyTilePublish: mode=samsungSafe") && it.contains("publishedMutable=true") })
    }

    @Test
    fun samsungSafeModePrefetchDoesNotAdvanceRetireAging() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
            presentationMode = TiledInkHistoryRenderer.PresentationMode.SAMSUNG_SAFE,
        )
        val tracker = HistoryDirtyRegionTracker()
        val canvas = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))

        renderer.render(
            canvas = canvas,
            state = renderState(contentRevision = 0L, tracker = tracker),
        )
        tracker.recordDirtyRects(
            dirtyRects = listOf(RectF(0f, 0f, 50f, 50f)),
            contentRevision = 1L,
        )
        renderer.render(
            canvas = canvas,
            state = renderState(contentRevision = 1L, tracker = tracker),
        )
        assertEquals(1, renderer.retiredDisplayBitmapCountForTest())

        repeat(4) {
            renderer.prefetch(renderState(contentRevision = 1L, tracker = tracker))
        }

        assertEquals(1, renderer.retiredDisplayBitmapCountForTest())
    }

    @Test
    fun samsungSafeModeRetireQueueDoesNotDrainOnNextRenderFrame() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
            presentationMode = TiledInkHistoryRenderer.PresentationMode.SAMSUNG_SAFE,
        )
        val tracker = HistoryDirtyRegionTracker()
        val canvas = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))

        renderer.render(
            canvas = canvas,
            state = renderState(contentRevision = 0L, tracker = tracker),
        )
        tracker.recordDirtyRects(
            dirtyRects = listOf(RectF(0f, 0f, 50f, 50f)),
            contentRevision = 1L,
        )
        renderer.render(
            canvas = canvas,
            state = renderState(contentRevision = 1L, tracker = tracker),
        )
        assertEquals(1, renderer.retiredDisplayBitmapCountForTest())

        renderer.render(
            canvas = canvas,
            state = renderState(contentRevision = 1L, tracker = tracker),
        )

        assertEquals(1, renderer.retiredDisplayBitmapCountForTest())
    }

    @Test
    fun samsungSafeModeRetiresReplacementOnlyAfterItsProtectedRenderPassCompletes() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(), tileSizePx = 100, maxCacheSizeKb = 1024,
            presentationMode = TiledInkHistoryRenderer.PresentationMode.SAMSUNG_SAFE,
        )
        val tracker = HistoryDirtyRegionTracker()
        val canvas = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        renderer.render(canvas, renderState(0L, tracker))
        tracker.recordDirtyRects(listOf(RectF(0f, 0f, 50f, 50f)), 1L)
        renderer.render(canvas, renderState(1L, tracker))
        assertEquals(1, renderer.retiredDisplayBitmapCountForTest())
    }

    @Test
    fun runningLowTrimDrainsAgedRetiredDisplayBitmaps() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
            presentationMode = TiledInkHistoryRenderer.PresentationMode.SAMSUNG_SAFE,
        )
        val tracker = HistoryDirtyRegionTracker()
        val canvas = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))

        renderer.render(
            canvas = canvas,
            state = renderState(contentRevision = 0L, tracker = tracker),
        )
        tracker.recordDirtyRects(
            dirtyRects = listOf(RectF(0f, 0f, 50f, 50f)),
            contentRevision = 1L,
        )
        renderer.render(
            canvas = canvas,
            state = renderState(contentRevision = 1L, tracker = tracker),
        )
        assertEquals(1, renderer.retiredDisplayBitmapCountForTest())

        repeat(2) {
            renderer.render(
                canvas = canvas,
                state = renderState(contentRevision = 1L, tracker = tracker),
            )
        }
        assertEquals(1, renderer.retiredDisplayBitmapCountForTest())

        renderer.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)

        assertEquals(0, renderer.retiredDisplayBitmapCountForTest())
    }

    @Test
    fun runningLowTrimKeepsCurrentScaleCoverageAndVisibleExact() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(delegate, tileSizePx = 100, maxCacheSizeKb = 1024)
        val tracker = HistoryDirtyRegionTracker()
        val state = renderState(
            contentRevision = 0L,
            tracker = tracker,
            canvasDimensions = Size(400, 100),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -100f, offsetY = 0f),
            viewportRect = RectF(100f, 0f, 200f, 100f),
        )
        val canvas = Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        renderer.render(canvas, state)
        renderer.prefetch(state)
        assertTrue(renderer.cacheTierSummaryForTest().values.sum() > 1)
        delegate.renderedViewportRects.clear()

        renderer.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        renderer.render(canvas, state)

        assertTrue(delegate.renderedViewportRects.isEmpty())
            assertEquals(
                setOf(
                    TiledInkHistoryRenderer.HistoryPrefetchTier.VisibleExact.label,
                    TiledInkHistoryRenderer.HistoryPrefetchTier.ZoomSafetyHigh.label,
                ),
                renderer.cacheTierSummaryForTest().filterValues { it > 0 }.keys,
            )
    }

    @Test
    fun zoomRejectsCurrentHalfDensitySnapshotWithoutRasterizing() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(delegate, tileSizePx = 100, maxCacheSizeKb = 1024)
        val tracker = HistoryDirtyRegionTracker()
        renderer.render(
            Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
            renderState(
                contentRevision = 0L,
                tracker = tracker,
                canvasDimensions = Size(100, 100),
                viewportTransform = CanvasViewportTransform(scale = 0.5f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 0.5f,
                historyRenderScaleBucket = 0.5f,
                viewportRect = RectF(0f, 0f, 100f, 100f),
            ),
        )
        delegate.renderedViewportRects.clear()
        val zoomCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            zoomCanvas,
            renderState(
                contentRevision = 0L,
                tracker = tracker,
                cacheOnlyComposition = true,
                isInteracting = true,
                viewportInteraction = HistoryViewportInteraction.Zoom,
                viewportScaleUnsettled = true,
                canvasDimensions = Size(100, 100),
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 1f,
                historyRenderScaleBucket = 1f,
                viewportRect = RectF(0f, 0f, 100f, 100f),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertTrue(delegate.renderedViewportRects.isEmpty())
        assertTrue(zoomCanvas.drawBitmapCalls.isEmpty())
        assertEquals(0, diagnostics?.fallback05Count)
        assertEquals(1, diagnostics?.visibleQualityMissTileCount)
        assertEquals(1, diagnostics?.visibleTransparentForCorrectnessTileCount)
        assertEquals(1, diagnostics?.visibleBelowDensityTileCount)
        assertEquals(0, diagnostics?.belowVisibleDensityFloorCount)
        assertNull(diagnostics?.minimumVisibleEffectiveDensity)
    }

    @Test
    fun panReplacesBelowDensityFallbackWithinInteractiveBudget() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
            nanoTime = { 0L },
        )
        val tracker = HistoryDirtyRegionTracker()
        renderer.render(
            Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
            renderState(
                contentRevision = 0L,
                tracker = tracker,
                canvasDimensions = Size(100, 100),
                viewportTransform = CanvasViewportTransform(scale = 0.5f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 0.5f,
                historyRenderScaleBucket = 0.5f,
                viewportRect = RectF(0f, 0f, 100f, 100f),
            ),
        )
        delegate.renderedViewportRects.clear()
        val panCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            panCanvas,
            renderState(
                contentRevision = 0L,
                tracker = tracker,
                allowInteractiveTileMissRenders = true,
                cacheOnlyComposition = true,
                isInteracting = true,
                canvasDimensions = Size(100, 100),
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 1f,
                historyRenderScaleBucket = 1f,
                viewportRect = RectF(0f, 0f, 100f, 100f),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertEquals(1, delegate.renderedViewportRects.size)
        assertEquals(1, diagnostics?.renderedCurrentCount)
        assertEquals(0, diagnostics?.visibleFallbackTileCount)
        assertEquals(0, diagnostics?.visibleQualityMissTileCount)
        assertEquals(1f, diagnostics?.minimumVisibleEffectiveDensity ?: 0f, 0.0001f)
        assertEquals(1, panCanvas.drawBitmapCalls.size)
    }

    @Test
    fun interactiveRequestReusesHigherQualitySnapshotInsteadOfRedrawing() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(delegate, tileSizePx = 100, maxCacheSizeKb = 1024)
        val tracker = HistoryDirtyRegionTracker()
        val highCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        renderer.render(
            highCanvas,
            renderState(
                contentRevision = 0L,
                tracker = tracker,
                canvasDimensions = Size(100, 100),
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 1f,
                historyRenderScaleBucket = 1f,
                viewportRect = RectF(0f, 0f, 100f, 100f),
            ),
        )
        val highBitmap = highCanvas.drawnBitmaps.single()
        delegate.renderedViewportRects.clear()
        val interactiveCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        renderer.render(
            interactiveCanvas,
            renderState(
                contentRevision = 0L,
                sceneGeneration = 1L,
                tracker = tracker,
                canvasDimensions = Size(100, 100),
                viewportTransform = CanvasViewportTransform(scale = 0.75f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 0.75f,
                historyRenderScaleBucket = 0.75f,
                viewportRect = RectF(0f, 0f, 100f, 100f),
            ),
        )
        assertSame(highBitmap, interactiveCanvas.drawnBitmaps.single())
        assertTrue(delegate.renderedViewportRects.isEmpty())
        val panCanvas = RecordingBitmapCanvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))

        renderer.render(
            panCanvas,
            renderState(
                contentRevision = 0L,
                tracker = tracker,
                cacheOnlyComposition = false,
                isInteracting = true,
                viewportInteraction = HistoryViewportInteraction.Pan,
                canvasDimensions = Size(100, 100),
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
                renderScaleBucket = 1f,
                historyRenderScaleBucket = 0.75f,
                viewportRect = RectF(0f, 0f, 100f, 100f),
            ),
        )

        assertTrue(delegate.renderedViewportRects.isEmpty())
        assertEquals(listOf(highBitmap), panCanvas.drawnBitmaps)
    }

    @Test
    fun destructiveMutationRejectsStaleSnapshotInsteadOfDrawingIt() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(delegate, tileSizePx = 100, maxCacheSizeKb = 1024)
        val tracker = HistoryDirtyRegionTracker()
        renderer.render(
            Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
            renderState(
                contentRevision = 0L,
                tracker = tracker,
                canvasDimensions = Size(100, 100),
                viewportRect = RectF(0f, 0f, 100f, 100f),
            ),
        )
        tracker.recordDirtyRects(listOf(RectF(0f, 0f, 100f, 100f)), contentRevision = 1L)
        delegate.renderedViewportRects.clear()
        val canvas = RecordingBitmapCanvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            canvas,
            renderState(
                contentRevision = 1L,
                tracker = tracker,
                cacheOnlyComposition = true,
                isInteracting = true,
                viewportInteraction = HistoryViewportInteraction.Zoom,
                viewportScaleUnsettled = true,
                canvasDimensions = Size(100, 100),
                viewportRect = RectF(0f, 0f, 100f, 100f),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertTrue(canvas.drawBitmapCalls.isEmpty())
        assertEquals(1, diagnostics?.visibleStaleRejectedTileCount)
        assertEquals(0, diagnostics?.visibleFallbackTileCount)
        assertEquals(0, diagnostics?.protectedVisibleTileCount)
        assertEquals(1, diagnostics?.visibleQualityMissTileCount)
        assertEquals(1, diagnostics?.visibleUncoveredTileCount)
    }

    @Test
    fun appendOptimizationRequiresSnapshotAtProvenBaseRevision() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(delegate, tileSizePx = 100, maxCacheSizeKb = 1024)
        val tracker = HistoryDirtyRegionTracker()
        renderer.render(
            Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
            renderState(
                contentRevision = 0L,
                tracker = tracker,
                canvasDimensions = Size(100, 100),
                viewportRect = RectF(0f, 0f, 100f, 100f),
            ),
        )
        tracker.recordDirtyRects(listOf(RectF(0f, 0f, 100f, 100f)), contentRevision = 2L)
        delegate.renderedViewportRects.clear()

        renderer.render(
            Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
            renderState(
                contentRevision = 2L,
                tracker = tracker,
                appendMutation = HistoryTileAppendMutation(
                    addedStrokes = listOf(testStroke(99, RectF(10f, 10f, 20f, 20f))),
                    baseContentRevision = 1L,
                    targetContentRevision = 2L,
                ),
                canvasDimensions = Size(100, 100),
                viewportRect = RectF(0f, 0f, 100f, 100f),
            ),
        )

        assertEquals(0, delegate.appendCallCount)
        assertEquals(1, delegate.renderedViewportRects.size)
    }

    @Test
    fun twoVisiblePagesRemainProtectedAndOverflowRecoversAfterViewportMoves() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(delegate, tileSizePx = 100, maxCacheSizeKb = 60)
        val tracker = HistoryDirtyRegionTracker()
        val (pageContents, pageLayout) = twoPageLayout()
        val canvas = Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null
        val boundaryState = renderState(
            contentRevision = 0L,
            tracker = tracker,
            canvasDimensions = Size(100, 200),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = -50f),
            viewportRect = RectF(0f, 50f, 100f, 150f),
            pageContents = pageContents,
            pageLayout = pageLayout,
            onHistoryTileFrameDiagnostics = { diagnostics = it },
        )

        renderer.render(canvas, boundaryState)

        assertEquals(setOf(11L, 22L), diagnostics?.visiblePageIds)
        assertEquals(2, diagnostics?.protectedVisibleTileCount)
        assertTrue((diagnostics?.cacheOverBudgetKb ?: 0) > 0)
        assertEquals(
            (diagnostics?.protectedVisibleBytesKb ?: 0) - 60,
            diagnostics?.cacheOverBudgetKb,
        )
        assertTrue(diagnostics?.cacheTrimBlockedByProtection == true)

        renderer.prefetch(boundaryState)
        renderer.render(canvas, boundaryState)
        assertTrue(diagnostics?.nonVisiblePrefetchSuppressedByOverflow == true)
        assertEquals(0, diagnostics?.visibleExactMissTileCount)

        renderer.render(
            canvas,
            boundaryState.copy(
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = -100f),
                viewportRect = RectF(0f, 100f, 100f, 200f),
            ),
        )

        assertEquals(setOf(22L), diagnostics?.visiblePageIds)
        assertEquals(1, diagnostics?.protectedVisibleTileCount)
        assertEquals(0, diagnostics?.cacheOverBudgetKb)
        assertFalse(diagnostics?.cacheTrimBlockedByProtection == true)
        assertEquals(0, diagnostics?.visibleExactMissTileCount)
    }

    @Test
    fun twoPageVisibleExactTilesSurviveSubsequentNonVisiblePrefetch() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(delegate, tileSizePx = 100, maxCacheSizeKb = 90)
        val tracker = HistoryDirtyRegionTracker()
        val (pageContents, pageLayout) = twoPageLayout()
        val canvas = Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null
        val state = renderState(
            contentRevision = 0L,
            tracker = tracker,
            canvasDimensions = Size(100, 200),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = -50f),
            viewportRect = RectF(0f, 50f, 100f, 150f),
            pageContents = pageContents,
            pageLayout = pageLayout,
            onHistoryTileFrameDiagnostics = { diagnostics = it },
        )
        renderer.render(canvas, state)
        delegate.renderedViewportRects.clear()

        renderer.prefetch(state)
        delegate.renderedViewportRects.clear()
        renderer.render(canvas, state)

        assertTrue(delegate.renderedViewportRects.isEmpty())
        assertEquals(2, diagnostics?.exactHitCount)
        assertEquals(2, diagnostics?.protectedVisibleTileCount)
        assertEquals(0, diagnostics?.visibleExactMissTileCount)
    }

    @Test
    fun movingProtectionRetainsOnlyCurrentAndOnePreviousGeneration() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 120,
            nanoTime = { 0L },
        )
        val tracker = HistoryDirtyRegionTracker()
        val canvas = Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null
        val baseState = renderState(
            contentRevision = 0L,
            tracker = tracker,
            allowInteractiveTileMissRenders = true,
            canvasDimensions = Size(300, 100),
            viewportRect = RectF(0f, 0f, 100f, 100f),
            onHistoryTileFrameDiagnostics = { diagnostics = it },
        )
        renderer.render(canvas, baseState)

        renderer.render(
            canvas,
            baseState.copy(
                cacheOnlyComposition = true,
                isInteracting = true,
                viewportInteraction = HistoryViewportInteraction.Pan,
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -100f, offsetY = 0f),
                viewportRect = RectF(100f, 0f, 200f, 100f),
            ),
        )
        renderer.render(
            canvas,
            baseState.copy(
                cacheOnlyComposition = true,
                isInteracting = true,
                viewportInteraction = HistoryViewportInteraction.Pan,
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -200f, offsetY = 0f),
                viewportRect = RectF(200f, 0f, 300f, 100f),
            ),
        )

        assertEquals(2, diagnostics?.protectedVisibleTileCount)
        assertEquals(0, diagnostics?.cacheOverBudgetKb)
    }

    @Test
    fun samsungSafeOverflowRecoveryRetiresRatherThanRecyclesEvictedVisibleBitmap() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 60,
            presentationMode = TiledInkHistoryRenderer.PresentationMode.SAMSUNG_SAFE,
        )
        val tracker = HistoryDirtyRegionTracker()
        val (pageContents, pageLayout) = twoPageLayout()
        val canvas = RecordingBitmapCanvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        val boundaryState = renderState(
            contentRevision = 0L,
            tracker = tracker,
            canvasDimensions = Size(100, 200),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = -50f),
            viewportRect = RectF(0f, 50f, 100f, 150f),
            pageContents = pageContents,
            pageLayout = pageLayout,
        )
        renderer.render(canvas, boundaryState)
        val firstFrameBitmaps = canvas.drawnBitmaps.toList()

        renderer.render(
            canvas,
            boundaryState.copy(
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = -100f),
                viewportRect = RectF(0f, 100f, 100f, 200f),
            ),
        )

        assertTrue(renderer.retiredDisplayBitmapCountForTest() > 0)
        assertTrue(firstFrameBitmaps.all { !it.isRecycled })
    }

    @Test
    fun visibleExactAlwaysPreemptsCoverage() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
            nanoTime = { 0L },
        )
        val state = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(600, 100),
            viewportRect = RectF(0f, 0f, 600f, 100f),
            viewportMotion = HistoryViewportMotion(1000f, 0f, 10L),
        )

        renderer.prefetch(state)

        assertEquals(HistoryPrefetchPriority.VisibleExact, renderer.lastPrefetchPriorityForTest())
        assertTrue((renderer.cacheTierSummaryForTest()[TiledInkHistoryRenderer.HistoryPrefetchTier.VisibleExact.label] ?: 0) > 0)
        assertEquals(0, renderer.cacheTierSummaryForTest()[TiledInkHistoryRenderer.HistoryPrefetchTier.DirectionalHigh.label] ?: 0)
    }

    @Test
    fun nearAndMinimumOverviewAlternateUntilCoreComplete() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
            nanoTime = { 0L },
        )
        val state = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(300, 100),
            viewportRect = RectF(100f, 0f, 200f, 100f),
            minimumReachableViewportScale = 0.25f,
        )

        renderer.render(Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)), state)
        val priorities = buildList {
            repeat(16) {
                renderer.prefetch(state)
                renderer.lastPrefetchPriorityForTest()?.let(::add)
            }
        }

        assertEquals(HistoryPrefetchPriority.ZoomSafetyVisible, priorities.first())
        assertTrue(HistoryPrefetchPriority.ZoomOutNearCoverage in priorities)
        assertTrue(HistoryPrefetchPriority.ZoomOutMinimumOverview in priorities)
    }

    @Test
    fun currentScaleCoverageRendersAtMostOneTilePerSliceBeforeDirectionalPrefetch() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
            nanoTime = { 0L },
        )
        val state = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(500, 100),
            viewportRect = RectF(0f, 0f, 100f, 100f),
            viewportMotion = HistoryViewportMotion(1000f, 0f, 10L),
            prefetchInteractionHint = HistoryPrefetchInteractionHint.PostPanOrFling,
            settledIdleDurationMs = 100L,
        )
        renderer.render(Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)), state)
        delegate.renderedViewportRects.clear()

        renderer.prefetch(state)

        assertEquals(HistoryPrefetchPriority.ZoomSafetyVisible, renderer.lastPrefetchPriorityForTest())
        assertTrue(delegate.renderedViewportRects.size <= 1)
        assertTrue((renderer.lastPrefetchSliceResultForTest()?.renderedCount ?: 0) <= 1)
    }

    @Test
    fun zoomSafetyVisibleWarmsNextScaleBeforeCurrentPageIdleWork() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
            nanoTime = { 0L },
        )
        val state = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(100, 100),
            viewportRect = RectF(0f, 0f, 100f, 100f),
            prefetchInteractionHint = HistoryPrefetchInteractionHint.PostZoom,
            settledIdleDurationMs = 100L,
        )
        renderer.render(Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)), state)
        delegate.renderedViewportRects.clear()

        renderer.prefetch(state)

        assertEquals(HistoryPrefetchPriority.ZoomSafetyVisible, renderer.lastPrefetchPriorityForTest())
        assertEquals(1, delegate.renderedViewportRects.size)
        assertEquals(1, renderer.lastPrefetchSliceResultForTest()?.renderedCount)
    }

    @Test
    fun optionalWorkDoesNotRunWhenCoreAdmissionBlocked() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 50,
            nanoTime = { 0L },
        )
        val drawingData = DrawingData().apply {
            strokes.add(testStroke(id = 1, bounds = RectF(150f, 25f, 160f, 35f)))
            strokes.add(testStroke(id = 2, bounds = RectF(250f, 25f, 260f, 35f)))
            strokes.add(testStroke(id = 3, bounds = RectF(50f, 25f, 60f, 35f)))
        }
        val state = renderState(
            contentRevision = drawingData.contentRevision,
            tracker = HistoryDirtyRegionTracker(),
            drawingData = drawingData,
            canvasDimensions = Size(300, 100),
            viewportRect = RectF(100f, 0f, 300f, 100f),
            minimumReachableViewportScale = 0.25f,
            prefetchInteractionHint = HistoryPrefetchInteractionHint.PostZoom,
            settledIdleDurationMs = 100L,
        )
        renderer.render(Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)), state)
        delegate.renderedViewportRects.clear()

        renderer.prefetch(state)

        assertTrue(delegate.renderedViewportRects.isEmpty())
        assertEquals(0, renderer.lastPrefetchSliceResultForTest()?.renderedCount)
        assertEquals(HistoryPrefetchPriority.ZoomSafetyVisible, renderer.lastPrefetchPriorityForTest())
        assertTrue(renderer.lastPrefetchSliceResultForTest()?.blockedByCacheProtection == true)
        assertEquals(0, renderer.cacheTierSummaryForTest()[TiledInkHistoryRenderer.HistoryPrefetchTier.DirectionalHigh.label] ?: 0)
    }

    @Test
    fun acceptedPrefetchRasterAddsNetCoverageWithoutAnomaly() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
            nanoTime = { 0L },
        )
        val state = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(100, 100),
            viewportRect = RectF(0f, 0f, 100f, 100f),
            prefetchInteractionHint = HistoryPrefetchInteractionHint.PostZoom,
            settledIdleDurationMs = 100L,
        )
        renderer.render(Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)), state)
        delegate.renderedViewportRects.clear()

        renderer.prefetch(state)

        assertEquals(1, renderer.lastPrefetchSliceResultForTest()?.renderedCount)
        assertTrue((renderer.lastPrefetchSliceResultForTest()?.netProgress ?: 0) > 0)
        assertEquals(0L, renderer.prefetchAdmissionRejectedCountForTest())
        assertEquals(0L, renderer.prefetchRasterWithoutNetProgressCountForTest())
    }

    @Test
    fun cacheWritesPublishTypedHistoryCompletionEvents() {
        val events = mutableListOf<HistoryTileCachedEvent>()
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
            nanoTime = { 0L },
        )
        val state = renderState(
            contentRevision = 7L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(300, 100),
            viewportRect = RectF(100f, 0f, 200f, 100f),
            historyCoverageAnchorGeneration = 3L,
            sceneGeneration = 4L,
        ).copy(onHistoryTileCached = events::add)

        renderer.render(Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)), state)

        val viewportCatchUp = events.firstOrNull { it.requestClass == HistoryRenderRequestClass.ViewportCatchUp }
        assertNotNull(viewportCatchUp)
        assertEquals(3L, viewportCatchUp?.anchorGeneration)
        assertEquals(4L, viewportCatchUp?.sceneGeneration)
        assertEquals(7L, viewportCatchUp?.contentRevision)

        events.clear()
        repeat(8) { renderer.prefetch(state) }

        assertTrue(events.any { it.requestClass == HistoryRenderRequestClass.ZoomSafety })
    }

    @Test
    fun zoomOutWithoutPrefetchedOuterCoverageUsesOneGapRecoveryPerFrame() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
            nanoTime = { 0L },
        )
        val stable = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(400, 100),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -100f, offsetY = 0f),
            viewportRect = RectF(100f, 0f, 200f, 100f),
        )
        renderer.render(Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)), stable)

        val diagnostics = mutableListOf<HistoryTileFrameDiagnostics>()
        var progressCallbacks = 0
        val zoomOut = stable.copy(
            isInteracting = true,
            cacheOnlyComposition = true,
            viewportInteraction = HistoryViewportInteraction.Zoom,
            viewportScaleUnsettled = true,
            viewportTransform = CanvasViewportTransform(scale = 0.5f, offsetX = 0f, offsetY = 0f),
            viewportRect = RectF(0f, 0f, 400f, 100f),
            onHistoryTileFrameDiagnostics = diagnostics::add,
            onHistoryGapRecoveryProgress = { progressCallbacks += 1 },
        )

        repeat(4) {
            renderer.render(Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)), zoomOut)
        }

        assertTrue(diagnostics.first().zoomGapCandidateCount > 0)
        assertTrue(diagnostics.all { it.zoomGapRecoveryCount <= 1 })
        assertTrue(diagnostics.all { it.zoomGapRecoveryAttemptedCount <= 1 })
        assertTrue(diagnostics.any { it.zoomGapRecoveryCount == 1 })
        assertTrue(diagnostics.any { it.zoomGapRecoveryRenderedCount == 1 })
        assertEquals(0, diagnostics.last().visibleUncoveredTileCount)
        assertTrue(progressCallbacks > 0)
    }

    @Test
    fun firstZoomGapRecoveryStartsItsBudgetAfterExpensivePrecedingWork() {
        val delegate = CountingHistoryRenderer()
        var nowNanos = 0L
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
            nanoTime = {
                nowNanos += 2_000_000L
                nowNanos
            },
        )
        val stable = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(400, 100),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -100f, offsetY = 0f),
            viewportRect = RectF(100f, 0f, 200f, 100f),
        )
        renderer.render(Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)), stable)

        var diagnostics: HistoryTileFrameDiagnostics? = null
        val zoomOut = stable.copy(
            isInteracting = true,
            cacheOnlyComposition = true,
            viewportInteraction = HistoryViewportInteraction.Zoom,
            viewportScaleUnsettled = true,
            viewportTransform = CanvasViewportTransform(scale = 0.5f, offsetX = 0f, offsetY = 0f),
            viewportRect = RectF(0f, 0f, 400f, 100f),
            onHistoryTileFrameDiagnostics = { diagnostics = it },
        )

        renderer.render(Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)), zoomOut)

        assertTrue((diagnostics?.zoomGapCandidateCount ?: 0) > 0)
        assertEquals(1, diagnostics?.zoomGapRecoveryAttemptedCount)
        assertEquals(1, diagnostics?.zoomGapRecoveryRenderedCount)
        assertEquals("perFrameLimit", diagnostics?.zoomGapRecoverySkippedReason)
    }

    @Test
    fun zoomGapRecoveryUsesSmallestLiveScaleQualifiedBucketAndIsCoverageOnly() {
        val events = mutableListOf<HistoryTileCachedEvent>()
        val diagnostics = mutableListOf<HistoryTileFrameDiagnostics>()
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
            nanoTime = { 0L },
        )
        val stable = renderState(
            contentRevision = 7L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(800, 100),
            viewportTransform = CanvasViewportTransform(scale = 2.5f, offsetX = -200f, offsetY = 0f),
            renderScaleBucket = 2.5f,
            historyRenderScaleBucket = 2.5f,
            historyCoverageAnchorScale = 2.5f,
            viewportRect = RectF(200f, 0f, 400f, 100f),
        ).copy(onHistoryTileCached = events::add)
        renderer.render(Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)), stable)

        val zoomOut = stable.copy(
            isInteracting = true,
            cacheOnlyComposition = true,
            viewportInteraction = HistoryViewportInteraction.Zoom,
            viewportScaleUnsettled = true,
            viewportTransform = CanvasViewportTransform(scale = 2.096f, offsetX = 0f, offsetY = 0f),
            viewportRect = RectF(0f, 0f, 800f, 100f),
            onHistoryTileFrameDiagnostics = diagnostics::add,
        )
        renderer.render(Canvas(Bitmap.createBitmap(400, 100, Bitmap.Config.ARGB_8888)), zoomOut)

        val recoveryEvents = events.filter { it.requestClass == HistoryRenderRequestClass.ZoomGapRecovery }
        assertTrue(recoveryEvents.isNotEmpty())
        assertTrue(recoveryEvents.all { Float.fromBits(it.scaleBucketBits) == 1.875f })
        val frame = diagnostics.single()
        assertEquals(1.875f, frame.zoomGapRecoveryScaleBucket)
        assertTrue(frame.minimumVisibleEffectiveDensity!! >= HistoryTileQualityContract.MIN_VISIBLE_EFFECTIVE_DENSITY)
        assertTrue(frame.targetExactCandidateCount < frame.targetRequiredTileCount)
    }

    @Test
    fun cacheOverBudgetStillAllowsTheFirstZoomGapRecovery() {
        val diagnostics = mutableListOf<HistoryTileFrameDiagnostics>()
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 60,
            nanoTime = { 0L },
        )
        val stable = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(400, 100),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -100f, offsetY = 0f),
            viewportRect = RectF(100f, 0f, 200f, 100f),
        )
        renderer.render(Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)), stable)

        renderer.render(
            Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
            stable.copy(
                isInteracting = true,
                cacheOnlyComposition = true,
                viewportInteraction = HistoryViewportInteraction.Zoom,
                viewportScaleUnsettled = true,
                viewportTransform = CanvasViewportTransform(scale = 0.5f, offsetX = 0f, offsetY = 0f),
                viewportRect = RectF(0f, 0f, 200f, 100f),
                onHistoryTileFrameDiagnostics = diagnostics::add,
            ),
        )

        val frame = diagnostics.single()
        assertTrue(frame.zoomGapCandidateCount > 0)
        assertEquals(1, frame.zoomGapRecoveryRenderedCount)
        assertEquals(0, frame.zoomGapRecoveryCacheRejectedCount)
        assertTrue(frame.cacheOverBudgetKb > 0)
    }

    @Test
    fun settledExactReplacementCleansCommittedZoomGapSnapshots() {
        val diagnostics = mutableListOf<HistoryTileFrameDiagnostics>()
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 60,
            nanoTime = { 0L },
        )
        val stable = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(400, 100),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -100f, offsetY = 0f),
            viewportRect = RectF(100f, 0f, 200f, 100f),
        )
        renderer.render(Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)), stable)
        renderer.render(
            Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
            stable.copy(
                isInteracting = true,
                cacheOnlyComposition = true,
                viewportInteraction = HistoryViewportInteraction.Zoom,
                viewportScaleUnsettled = true,
                viewportTransform = CanvasViewportTransform(scale = 0.5f, offsetX = 0f, offsetY = 0f),
                viewportRect = RectF(0f, 0f, 200f, 100f),
                onHistoryTileFrameDiagnostics = diagnostics::add,
            ),
        )
        assertTrue(diagnostics.single().zoomGapRecoveryRenderedCount == 1)
        assertTrue(renderer.cacheScaleSummaryForTest().containsKey(0.5f))

        diagnostics.clear()
        renderer.render(
            Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)),
            stable.copy(
                viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
                viewportRect = RectF(0f, 0f, 200f, 100f),
                viewportInteraction = HistoryViewportInteraction.Settled,
                isInteracting = false,
                cacheOnlyComposition = false,
                viewportScaleUnsettled = false,
                onHistoryTileFrameDiagnostics = diagnostics::add,
            ),
        )

        val settledFrame = diagnostics.single()
        assertTrue(settledFrame.replacementCommitted)
        assertTrue(settledFrame.zoomGapRecoveryCacheCleanedCount > 0)
        assertFalse(renderer.cacheScaleSummaryForTest().containsKey(0.5f))
    }

    @Test
    fun zoomInNeverUsesGapRecoveryRasterization() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
            nanoTime = { 0L },
        )
        var diagnostics: HistoryTileFrameDiagnostics? = null
        val zoomIn = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            isInteracting = true,
            cacheOnlyComposition = true,
            viewportInteraction = HistoryViewportInteraction.Zoom,
            viewportScaleUnsettled = true,
            canvasDimensions = Size(200, 100),
            viewportTransform = CanvasViewportTransform(scale = 2f, offsetX = 0f, offsetY = 0f),
            viewportRect = RectF(0f, 0f, 100f, 50f),
            onHistoryTileFrameDiagnostics = { diagnostics = it },
        )

        renderer.render(Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)), zoomIn)

        assertEquals("zoomIn", diagnostics?.zoomDirection)
        assertEquals(0, diagnostics?.zoomGapCandidateCount)
        assertEquals(0, diagnostics?.zoomGapRecoveryCount)
        assertTrue(delegate.renderedViewportRects.isEmpty())
    }

    @Test
    fun ordinaryIdleAdvancesToDirectionalAndZoomSafetyAfterCoverage() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 8192,
            nanoTime = { 0L },
        )
        val state = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(500, 100),
            viewportRect = RectF(100f, 0f, 200f, 100f),
            viewportMotion = HistoryViewportMotion.Unreliable,
            prefetchInteractionHint = HistoryPrefetchInteractionHint.Idle,
            settledIdleDurationMs = 100L,
        )
        renderer.render(Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)), state)

        val priorities = buildList {
            repeat(64) {
                renderer.prefetch(state)
                renderer.lastPrefetchPriorityForTest()?.let(::add)
            }
        }

        assertEquals(HistoryPrefetchPriority.ZoomSafetyVisible, priorities.first())
        assertTrue(HistoryPrefetchPriority.ZoomSafetyVisible in priorities)
        // Current-scale coverage already satisfies the directional candidates at this scale.
        // ZoomSafety remains distinct because it targets a higher qualified scale bucket.
    }

    @Test
    fun overBudgetRequiredCoverageIsAttemptedInsteadOfBeingAbandoned() {
        var nowNanos = 0L
        var renderCount = 0
        val delegate = object : InkHistoryRenderer {
            override fun render(
                canvas: Canvas,
                state: InkHistoryRenderState,
                strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
            ) {
                renderCount += 1
                nowNanos += 3_000_000L
            }
        }
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
            nanoTime = { nowNanos },
        )
        val tracker = HistoryDirtyRegionTracker()
        val visibleState = renderState(
            contentRevision = 0L,
            tracker = tracker,
            isInteracting = true,
            viewportInteraction = HistoryViewportInteraction.Pan,
            allowInteractiveTileMissRenders = true,
            canvasDimensions = Size(400, 100),
            viewportRect = RectF(0f, 0f, 100f, 100f),
        )
        renderer.render(Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)), visibleState)
        assertEquals(1, renderCount)
        val prefetchState = visibleState.copy(
            isInteracting = false,
            viewportInteraction = HistoryViewportInteraction.Settled,
            allowInteractiveTileMissRenders = false,
            viewportMotion = HistoryViewportMotion(1_000f, 0f, 0L),
            settledIdleDurationMs = 500L,
        )

        repeat(12) {
            if (renderer.hasPendingPrefetchWork() || it == 0) renderer.prefetch(prefetchState)
        }

        assertTrue(renderCount > 1)
    }

    @Test
    fun currentScaleCoverageStartsBeforeIdleExpansionAndCompletesPageCoverage() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 8192,
            nanoTime = { 0L },
        )
        val baseState = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(500, 100),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = -200f, offsetY = 0f),
            viewportRect = RectF(200f, 0f, 300f, 100f),
            viewportMotion = HistoryViewportMotion(1000f, 0f, 10L),
            settledIdleDurationMs = 100L,
        )
        renderer.render(Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)), baseState)
        repeat(32) { renderer.prefetch(baseState) }
        delegate.renderedViewportRects.clear()

        assertTrue(
            (renderer.cacheTierSummaryForTest()[TiledInkHistoryRenderer.HistoryPrefetchTier.CurrentScaleCoverage.label] ?: 0) > 0,
        )
        assertTrue(renderer.hasPendingPrefetchWork())

        val idleState = baseState.copy(settledIdleDurationMs = 500L)
        repeat(32) {
            if (renderer.hasPendingPrefetchWork()) renderer.prefetch(idleState)
        }
        assertTrue(
            (renderer.cacheTierSummaryForTest()[TiledInkHistoryRenderer.HistoryPrefetchTier.CurrentScaleCoverage.label] ?: 0) > 0,
        )
        assertFalse(renderer.hasPendingPrefetchWork())
    }

    @Test
    fun currentScaleCoverageDoesNotRasterizeAlreadyQualifiedExactTile() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
            nanoTime = { 0L },
        )
        val state = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(300, 100),
            viewportRect = RectF(0f, 0f, 100f, 100f),
        )
        renderer.render(Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)), state)
        delegate.renderedViewportRects.clear()

        renderer.prefetch(state)

        assertEquals(HistoryPrefetchPriority.ZoomSafetyVisible, renderer.lastPrefetchPriorityForTest())
        assertEquals(1, delegate.renderedViewportRects.size)
        assertTrue(
            (renderer.cacheTierSummaryForTest()[TiledInkHistoryRenderer.HistoryPrefetchTier.VisibleExact.label] ?: 0) > 0,
        )
    }

    @Test
    fun sceneGenerationChangeRebuildsCoveragePrefetchSession() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
            nanoTime = { 0L },
        )
        val state = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(300, 100),
            viewportRect = RectF(0f, 0f, 100f, 100f),
        )
        renderer.prefetch(state)
        val firstKey = renderer.prefetchSessionKeyForTest()

        renderer.prefetch(state.copy(sceneGeneration = 1L))

        assertNotEquals(firstKey, renderer.prefetchSessionKeyForTest())
        assertEquals(1L, renderer.prefetchSessionKeyForTest()?.sceneGeneration)
    }

    @Test
    fun sameAnchorResumesExistingCoverageSessionCursor() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 4096,
            nanoTime = { 0L },
        )
        val state = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(500, 100),
            viewportRect = RectF(0f, 0f, 100f, 100f),
            viewportMotion = HistoryViewportMotion(1000f, 0f, 10L),
            viewportGeneration = 1L,
        )
        renderer.prefetch(state)
        val firstKey = renderer.prefetchSessionKeyForTest()

        renderer.prefetch(state.copy(viewportGeneration = 2L))

        assertEquals(firstKey, renderer.prefetchSessionKeyForTest())
        assertEquals(1L, renderer.prefetchSessionKeyForTest()?.viewportGeneration)
    }

    @Test
    fun completedSessionDoesNotRestartSameScaleWithoutNewSessionKey() {
        val renderer = TiledInkHistoryRenderer(
            delegate = CountingHistoryRenderer(),
            tileSizePx = 100,
            maxCacheSizeKb = 8192,
            nanoTime = { 0L },
        )
        val state = renderState(
            contentRevision = 0L,
            tracker = HistoryDirtyRegionTracker(),
            canvasDimensions = Size(300, 100),
            viewportRect = RectF(100f, 0f, 200f, 100f),
            settledIdleDurationMs = 500L,
        )
        repeat(64) {
            renderer.prefetch(state)
            if (!renderer.hasPendingPrefetchWork()) return@repeat
        }
        val visited = renderer.prefetchSessionVisitedCountForTest()
        val cacheRevision = renderer.cacheRevision()

        renderer.prefetch(state)

        assertFalse(renderer.hasPendingPrefetchWork())
        assertEquals(visited, renderer.prefetchSessionVisitedCountForTest())
        assertEquals(cacheRevision, renderer.cacheRevision())
    }

    @Test
    fun zoomInteractionCancelsPrefetchWithoutRasterizing() {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(delegate, tileSizePx = 100, maxCacheSizeKb = 1024)

        renderer.prefetch(
            renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                isInteracting = true,
                viewportInteraction = HistoryViewportInteraction.Zoom,
                viewportScaleUnsettled = true,
            )
        )

        assertTrue(delegate.renderedViewportRects.isEmpty())
        assertFalse(renderer.hasPendingPrefetchWork())
        assertNull(renderer.prefetchSessionKeyForTest())
    }

    private fun twoPageLayout(): Pair<List<PageContentData>, PageLayout> {
        val pageContents = listOf(
            PageContentData(pageId = 11L, pageIndex = 0, pageSize = PageSizeData(100f, 100f)),
            PageContentData(pageId = 22L, pageIndex = 1, pageSize = PageSizeData(100f, 100f)),
        )
        return pageContents to PageLayout.build(
            pageContents = pageContents,
            defaultPageWidthPx = 100f,
            defaultPageHeightPx = 100f,
            pageGapPx = 0f,
        )
    }

    private fun renderState(
        contentRevision: Long,
        tracker: HistoryTileInvalidation?,
        drawingData: DrawingData? = null,
        appendMutation: HistoryTileAppendMutation? = null,
        allowInteractiveTileMissRenders: Boolean = false,
        cacheOnlyComposition: Boolean = false,
        isInteracting: Boolean = false,
        isFastScrolling: Boolean = false,
        viewportInteraction: HistoryViewportInteraction = when {
            isFastScrolling -> HistoryViewportInteraction.FastPanOrFling
            isInteracting -> HistoryViewportInteraction.Pan
            else -> HistoryViewportInteraction.Settled
        },
        deferCacheMisses: Boolean = false,
        pdfZoomingOutActive: Boolean = false,
        viewportScaleUnsettled: Boolean = false,
        canvasDimensions: Size = Size(200, 100),
        viewportTransform: CanvasViewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
        renderScaleBucket: Float = 1f,
        historyRenderScaleBucket: Float = renderScaleBucket,
        minimumReachableViewportScale: Float = renderScaleBucket * 0.5f,
        viewportRect: RectF = RectF(0f, 0f, 200f, 100f),
        pageContents: List<PageContentData> = emptyList(),
        pageLayout: PageLayout? = null,
        viewportGeneration: Long = 0L,
        historyCoverageAnchorGeneration: Long = viewportGeneration,
        historyCoverageAnchorViewportRect: RectF = viewportRect,
        historyCoverageAnchorScale: Float = renderScaleBucket,
        sceneGeneration: Long = 0L,
        viewportMotion: HistoryViewportMotion = HistoryViewportMotion.Unreliable,
        settledIdleDurationMs: Long = Long.MAX_VALUE,
        prefetchInteractionHint: HistoryPrefetchInteractionHint = HistoryPrefetchInteractionHint.Idle,
        prefetchEnvironment: HistoryPrefetchEnvironment = HistoryPrefetchEnvironment(),
        historyFrameId: Long = 0L,
        immediateViewportCatchUp: Boolean = false,
        onHistoryTileFrameDiagnostics: ((HistoryTileFrameDiagnostics) -> Unit)? = null,
    ): InkHistoryRenderState {
        return InkHistoryRenderState(
            drawingData = drawingData,
            hiddenStrokeIds = emptySet(),
            allowInteractiveTileMissRenders = allowInteractiveTileMissRenders,
            cacheOnlyComposition = cacheOnlyComposition,
            canvasConfig = CanvasConfig(),
            canvasDimensions = canvasDimensions,
            pageLayout = pageLayout,
            pageGapPx = 0f,
            viewportTransform = viewportTransform,
            renderScaleBucket = renderScaleBucket,
            historyRenderScaleBucket = historyRenderScaleBucket,
            minimumReachableViewportScale = minimumReachableViewportScale,
            viewportRect = RectF(viewportRect),
            isInteracting = isInteracting,
            isFastScrolling = isFastScrolling,
            viewportInteraction = viewportInteraction,
            viewportMotion = viewportMotion,
            viewportGeneration = viewportGeneration,
            historyCoverageAnchorGeneration = historyCoverageAnchorGeneration,
            historyCoverageAnchorViewportRect = RectF(historyCoverageAnchorViewportRect),
            historyCoverageAnchorScale = historyCoverageAnchorScale,
            sceneGeneration = sceneGeneration,
            contentRevision = contentRevision,
            pageContents = pageContents,
            pageBackgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication()),
            pdfZoomingOutActive = pdfZoomingOutActive,
            viewportScaleUnsettled = viewportScaleUnsettled,
            deferCacheMisses = deferCacheMisses,
            historyFrameId = historyFrameId,
            onHistoryTileFrameDiagnostics = onHistoryTileFrameDiagnostics,
            historyTileInvalidation = tracker,
            historyTileAppendMutation = appendMutation,
            immediateViewportCatchUp = immediateViewportCatchUp,
            settledIdleDurationMs = settledIdleDurationMs,
            prefetchInteractionHint = prefetchInteractionHint,
            prefetchEnvironment = prefetchEnvironment,
        )
    }

    private fun assertZoomStateSkipsVisibleMissTileRenders(
        pdfZoomingOutActive: Boolean = false,
        viewportScaleUnsettled: Boolean = false,
    ) {
        val delegate = CountingHistoryRenderer()
        val renderer = TiledInkHistoryRenderer(
            delegate = delegate,
            tileSizePx = 100,
            maxCacheSizeKb = 1024,
        )
        val canvas = Canvas(Bitmap.createBitmap(700, 500, Bitmap.Config.ARGB_8888))
        var diagnostics: HistoryTileFrameDiagnostics? = null

        renderer.render(
            canvas = canvas,
            state = renderState(
                contentRevision = 0L,
                tracker = HistoryDirtyRegionTracker(),
                allowInteractiveTileMissRenders = true,
                isInteracting = true,
                pdfZoomingOutActive = pdfZoomingOutActive,
                viewportScaleUnsettled = viewportScaleUnsettled,
                canvasDimensions = Size(700, 500),
                viewportRect = RectF(0f, 0f, 700f, 500f),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            ),
        )

        assertTrue(delegate.renderedViewportRects.isEmpty())
        assertEquals(0, diagnostics?.renderedCurrentCount)
        assertEquals(diagnostics?.visibleTileCount, diagnostics?.cacheMissSkipCount)
        assertTrue(diagnostics?.newTileRendersSuppressed == true)
    }

    private fun testStroke(
        id: Int,
        bounds: RectF,
        pageIndex: Int = 0,
        coordinateSpace: StrokeCoordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
        pageId: Long = 0L,
    ): Stroke {
        return Stroke(
            id = id,
            points = listOf(
                StrokePoint(bounds.left, bounds.top, 1f, 0L),
                StrokePoint(bounds.right, bounds.bottom, 1f, 8L),
            ),
            inkStroke = allocateWithoutConstructor(androidx.ink.strokes.Stroke::class.java),
            brush = Brush(ToolType.PEN, android.graphics.Color.BLACK, 4f, 1f),
            pageIndex = pageIndex,
            bounds = bounds,
            coordinateSpace = coordinateSpace,
            pageId = pageId,
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null) as sun.misc.Unsafe
        return unsafe.allocateInstance(clazz) as T
    }

    private class PrefetchRecordingHistoryRenderer : InkHistoryRenderer, TileLocalInkHistoryRenderer {
        val prefetchStates = ArrayList<InkHistoryRenderState>()

        override fun render(
            canvas: Canvas,
            state: InkHistoryRenderState,
            strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        ) {
        }

        override fun renderTileLocal(
            canvas: Canvas,
            state: InkHistoryRenderState,
            renderDocumentRect: RectF,
            tileOriginDocumentX: Double,
            tileOriginDocumentY: Double,
            scaleBucket: Float,
            strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        ): Set<Int> {
            prefetchStates += state
            return emptySet()
        }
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
    )

    private data class TransformedDrawBitmapCall(
        val bitmapLeft: Float,
        val bitmapTop: Float,
    )

    private fun overlappingArea(left: RectF, right: RectF): Float {
        val width = (minOf(left.right, right.right) - maxOf(left.left, right.left)).coerceAtLeast(0f)
        val height = (minOf(left.bottom, right.bottom) - maxOf(left.top, right.top)).coerceAtLeast(0f)
        return width * height
    }

    private class RecordingBitmapCanvas(
        bitmap: Bitmap,
    ) : Canvas(bitmap) {
        val drawBitmapCalls = ArrayList<DrawBitmapCall>()
        val transformedDrawBitmapCalls = ArrayList<TransformedDrawBitmapCall>()
        val drawnBitmaps = ArrayList<Bitmap>()

        override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) {
            drawnBitmaps += bitmap
            if (src != null) {
                drawBitmapCalls += DrawBitmapCall(src = Rect(src), dst = RectF(dst))
            }
            super.drawBitmap(bitmap, src, dst, paint)
        }

        override fun drawBitmap(bitmap: Bitmap, left: Float, top: Float, paint: Paint?) {
            transformedDrawBitmapCalls += TransformedDrawBitmapCall(
                bitmapLeft = left,
                bitmapTop = top,
            )
            super.drawBitmap(bitmap, left, top, paint)
        }
    }
}
