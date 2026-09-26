package com.lavacrafter.notes.ink.history

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.Size
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.ink.HistoryViewportInteraction
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.ink.HistoryPrefetchEnvironment
import com.lavacrafter.notes.ink.HistoryTileFrameDiagnostics
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.ink.PageBackgroundRenderer
import com.lavacrafter.notes.ink.RenderedStrokeConfirmation
import com.lavacrafter.notes.ink.RenderMemoryAllocator
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.ToolType
import androidx.ink.strokes.Stroke as InkStroke
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BaseHighInkHistoryRendererTest {
    @Test
    fun crossPageMaterializationRetainsOnlyVerifiedHighAndNeverPresentsChangedPageInk() {
        val allocator = RenderMemoryAllocator(capBytes = 1_048_576L)
        val rasterizer = MaterializationRasterizer()
        val renderer = BaseHighInkHistoryRenderer(
            baseCacheBytes = allocator.capBytes,
            highCacheBytes = allocator.capBytes,
            rasterizer = rasterizer,
            memoryAllocator = allocator,
        )
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val firstInk = testStroke(42).copy(pageId = 1L)
        val oldSecondInk = testStroke(43).copy(pageId = 2L, pageIndex = 1)
        val data = DrawingData().apply { strokes.addAll(listOf(firstInk, oldSecondInk)) }
        val pages = (1L..2L).mapIndexed { index, pageId ->
            PageSpec(index, pageId, index * 110f, index * 110f + 100f, 100f, 100f,
                PageContentData(pageId = pageId, pageIndex = index))
        }
        val layout = PageLayout(pages, 10f)
        val first = state(data, backgroundRenderer).copy(pageLayout = layout)
        val second = first.copy(
            viewportRect = RectF(0f, 110f, 100f, 210f),
            viewportTransform = CanvasViewportTransform(1f, 0f, -110f),
        )
        fun pixel(state: InkHistoryRenderState): Int {
            val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            return try {
                renderer.render(Canvas(bitmap), state) { /* Vector fallback is not under test. */ }
                bitmap.getPixel(50, 50)
            } finally {
                bitmap.recycle()
            }
        }
        try {
            renderer.prepare(first)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            assertFalse(renderer.needsSynchronousContentPreparation(first))
            assertFalse(renderer.needsSynchronousContentPreparation(second)) // viewport-only move
            renderer.prepare(second) // Prewarm both pages before returning to the first.
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            renderer.prepare(first)
            assertTrue(Color.blue(pixel(first)) > 240)
            assertTrue(Color.blue(pixel(second)) > 240)
            val firstPageCalls = rasterizer.rasteredPageIds.count { it == 1L }

            val newSecondInk = testStroke(44).copy(pageId = 2L, pageIndex = 1)
            synchronized(data.lock) { data.strokes.replaceAll(listOf(firstInk, newSecondInk)) }
            val changed = first.copy(
                sceneGeneration = 2L,
                contentRevision = data.contentRevision,
                historyInvalidationScope = HistoryInvalidationScope.PageMaterialization,
            )
            assertTrue(renderer.needsSynchronousContentPreparation(changed))
            assertEquals(0, Color.alpha(pixel(changed))) // Draw-only cannot present the old identity.
            renderer.prepare(changed)
            assertFalse(renderer.needsSynchronousContentPreparation(changed))
            assertTrue(rasterizer.newPageStarted.await(2, TimeUnit.SECONDS))
            val retained = pixel(changed)
            assertEquals(128, Color.alpha(retained))
            assertTrue("unchanged first page must keep HIGH", Color.blue(retained) > 240)
            assertEquals(firstPageCalls, rasterizer.rasteredPageIds.count { it == 1L })
            assertEquals(renderer.residentBitmapBytes(), allocator.snapshot().residentBytes)

            val changedSecond = changed.copy(
                viewportRect = second.viewportRect,
                viewportTransform = second.viewportTransform,
            )
            // The old second-page bitmap was blue. No unchanged-page rekey may include it.
            assertTrue("changed second page must not show stale HIGH", Color.blue(pixel(changedSecond)) < 240)
            rasterizer.releaseNewPage.countDown()
            renderer.prepare(changedSecond)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            val newPixel = pixel(changedSecond)
            assertEquals(128, Color.alpha(newPixel))
            assertTrue(Color.green(newPixel) > 240)
            renderer.prepare(changed)
            assertTrue(Color.blue(pixel(changed)) > 240)
            assertEquals(firstPageCalls, rasterizer.rasteredPageIds.count { it == 1L })
            assertTrue(allocator.snapshot().grantedBytes <= allocator.capBytes)
            assertEquals(renderer.residentBitmapBytes(), allocator.snapshot().residentBytes)

            // The same unchanged first page must NOT survive an ordinary Full invalidation.
            val otherSecondInk = testStroke(45).copy(pageId = 2L, pageIndex = 1)
            synchronized(data.lock) { data.strokes.replaceAll(listOf(firstInk, otherSecondInk)) }
            renderer.prepare(changed.copy(
                sceneGeneration = 3L,
                contentRevision = data.contentRevision,
                historyInvalidationScope = HistoryInvalidationScope.Full,
            ))
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            assertTrue(rasterizer.rasteredPageIds.count { it == 1L } > firstPageCalls)

            val callsAfterFull = rasterizer.rasteredPageIds.count { it == 1L }
            val changedGeometry = PageLayout(
                listOf(pages[0].copy(bottomPx = 120f, heightPx = 120f), pages[1].copy(topPx = 130f, bottomPx = 230f)),
                10f,
            )
            renderer.prepare(changed.copy(
                sceneGeneration = 4L,
                contentRevision = data.contentRevision,
                pageLayout = changedGeometry,
                historyInvalidationScope = HistoryInvalidationScope.PageMaterialization,
            ))
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            assertTrue("Geometry changes must fail closed", rasterizer.rasteredPageIds.count { it == 1L } > callsAfterFull)
        } finally {
            rasterizer.releaseNewPage.countDown()
            renderer.close()
            backgroundRenderer.close()
            assertEquals(0L, allocator.snapshot().grantedBytes)
        }
    }

    @Test
    fun baseRemainsVisibleUntilHighCommitsWithoutDuplicateAlpha() {
        val rasterizer = ColorRasterizer(blockCall = 2)
        val renderer = renderer(rasterizer)
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        var diagnostics: HistoryTileFrameDiagnostics? = null
        val state = state(DrawingData(), backgroundRenderer).copy(
            onHistoryTileFrameDiagnostics = { diagnostics = it },
        )
        try {
            renderer.prepare(state)
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))

            val baseFrame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            renderer.render(Canvas(baseFrame), state)
            assertTrue("diagnostics=$diagnostics", diagnostics?.currentCoverageComplete == true)
            val baseColor = baseFrame.getPixel(50, 50)
            assertEquals("baseColor=${Integer.toHexString(baseColor)}", 128, Color.alpha(baseColor))
            assertTrue(Color.red(baseColor) > 240)

            rasterizer.releaseBlockedCall.countDown()
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })

            val highFrame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            renderer.render(Canvas(highFrame), state)
            val highColor = highFrame.getPixel(50, 50)
            assertEquals("highColor=${Integer.toHexString(highColor)}", 128, Color.alpha(highColor))
            assertTrue(Color.red(highColor) < 10)
            assertTrue(Color.blue(highColor) > 240)
            baseFrame.recycle()
            highFrame.recycle()
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            renderer.close()
            backgroundRenderer.close()
        }
    }

    @Test
    fun debugHistoryBridgeRecordsSettledFastStopExactHighLifecycle() {
        HistoryRenderDebugDiagnostics.clear()
        val rasterizer = ColorRasterizer(blockCall = 3)
        val renderer = renderer(rasterizer)
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val settled = state(DrawingData(), backgroundRenderer).copy(
            viewportGeneration = 10L,
            historyFrameId = 100L,
        )
        try {
            renderer.prepare(settled)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            render(renderer, settled)

            val fast = settled.copy(
                viewportGeneration = 11L,
                historyFrameId = 101L,
                isInteracting = true,
                isFastScrolling = true,
                viewportInteraction = HistoryViewportInteraction.FastPanOrFling,
                viewportTransform = CanvasViewportTransform(1.25f, 0f, 0f),
                stableRenderScale = 1.25f,
                historyRenderScaleBucket = 1.25f,
            )
            renderer.prepare(fast)
            render(renderer, fast)

            val stopped = fast.copy(
                viewportGeneration = 12L,
                historyFrameId = 102L,
                isInteracting = false,
                isFastScrolling = false,
                viewportInteraction = HistoryViewportInteraction.Settled,
            )
            renderer.prepare(stopped)
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))
            render(renderer, stopped)
            // Keep the pending STOP publication above, then release the synthetic raster block
            // before waiting for completion; otherwise this wait races its two-second timeout.
            rasterizer.releaseBlockedCall.countDown()
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            render(renderer, stopped.copy(historyFrameId = 103L))

            val history = HistoryRenderDebugDiagnostics.snapshotHistoryForNote(1L)
            assertTrue("History diagnostics must not be empty", history.isNotEmpty())
            val initialSettled = history.last { snapshot ->
                snapshot.viewportGeneration == 10L &&
                    snapshot.viewportInteraction == HistoryViewportInteraction.Settled.name
            }
            val fastSnapshot = history.last { snapshot ->
                snapshot.viewportGeneration == 11L &&
                    snapshot.viewportInteraction == HistoryViewportInteraction.FastPanOrFling.name &&
                    snapshot.interacting
            }
            val stopSnapshots = history.filter { snapshot ->
                snapshot.viewportGeneration == 12L &&
                    snapshot.viewportInteraction == HistoryViewportInteraction.Settled.name &&
                    !snapshot.interacting
            }
            assertTrue("STOP must publish a new settled demand", stopSnapshots.isNotEmpty())
            assertTrue(fastSnapshot.demandRevision > initialSettled.demandRevision)
            assertTrue(stopSnapshots.all { it.demandRevision > fastSnapshot.demandRevision })
            assertTrue(
                "STOP must expose non-empty pending exact HIGH before completion: $stopSnapshots",
                stopSnapshots.any {
                    it.visibleHighDemandCount > 0 &&
                        it.missingVisibleHighCount > 0 &&
                        it.presentationBarrierActive
                },
            )

            val final = requireNotNull(HistoryRenderDebugDiagnostics.latestForNote(1L))
            assertEquals(12L, final.viewportGeneration)
            assertTrue(final.visibleHighDemandCount > 0)
            assertEquals(0, final.missingVisibleHighCount)
            assertEquals(final.visibleHighDemandCount, final.committedVisibleHighCount)
            assertTrue(final.completedHighCount > 0)
            assertEquals(0, final.budgetBlockedVisibleHighCount)
            assertEquals("BASE+HIGH", final.presentationMode)
            assertEquals(false, final.presentationBarrierActive)
            assertTrue(final.currentCoverageComplete)
            assertTrue(final.pendingExactComplete)
            assertEquals(0L, final.staleCompletionCount)
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            renderer.close()
            backgroundRenderer.close()
            HistoryRenderDebugDiagnostics.clear()
        }
    }

    @Test
    fun zoomReprojectsCommittedHighWithoutCreatingAnotherRaster() {
        val rasterizer = ColorRasterizer(blockCall = null)
        val renderer = renderer(rasterizer)
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val settled = state(DrawingData(), backgroundRenderer)
        try {
            renderer.prepare(settled)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            assertEquals(2, rasterizer.callCount.get())

            val zoom = settled.copy(
                viewportTransform = CanvasViewportTransform(2f, 0f, 0f),
                viewportRect = RectF(0f, 0f, 50f, 50f),
                viewportInteraction = HistoryViewportInteraction.Zoom,
                isInteracting = true,
                stableRenderScale = 2f,
            )
            renderer.prepare(zoom)
            val frame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            renderer.render(Canvas(frame), zoom)

            val color = frame.getPixel(50, 50)
            assertEquals(128, Color.alpha(color))
            assertTrue(Color.blue(color) > 240)
            assertEquals(2, rasterizer.callCount.get())
            frame.recycle()
        } finally {
            renderer.close()
            backgroundRenderer.close()
        }
    }

    @Test
    fun destructiveIdentityChangeNeverDrawsOldBitmapWhileCurrentBaseBuilds() {
        val rasterizer = ColorRasterizer(blockCall = 3)
        val renderer = renderer(rasterizer)
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val first = state(DrawingData(), backgroundRenderer)
        val replacement = state(DrawingData(), backgroundRenderer).copy(sceneGeneration = 2L)
        try {
            renderer.prepare(first)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })

            val preplanFrame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            renderer.render(Canvas(preplanFrame), replacement)
            assertEquals(Color.TRANSPARENT, preplanFrame.getPixel(50, 50))
            preplanFrame.recycle()

            renderer.prepare(replacement)
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))

            val frame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            renderer.render(Canvas(frame), replacement)
            assertEquals(Color.TRANSPARENT, frame.getPixel(50, 50))
            frame.recycle()
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            renderer.close()
            backgroundRenderer.close()
        }
    }

    @Test
    fun removalKeepsUnchangedHighPixelsAndClearsOnlyTheDirtyRegionWhileReplacementBuilds() {
        val rasterizer = ColorRasterizer(blockCall = 3)
        val renderer = renderer(rasterizer)
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val drawingData = DrawingData()
        val removedStroke = testStroke(42)
        drawingData.strokes.addAll(listOf(removedStroke, testStroke(43)))
        val first = state(drawingData, backgroundRenderer)
        var diagnostics: HistoryTileFrameDiagnostics? = null
        try {
            renderer.prepare(first)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })

            drawingData.strokes.remove(removedStroke)
            val removed = first.copy(
                sceneGeneration = 2L,
                contentRevision = drawingData.contentRevision,
                historyInvalidationScope = HistoryInvalidationScope.strokesRemoved(listOf(removedStroke)),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            )
            renderer.prepare(removed)
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))

            val frame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            val frameCanvas = Canvas(frame)
            val vectorPaint = Paint().apply { color = Color.GREEN }
            renderer.render(frameCanvas, removed) {
                frameCanvas.drawRect(0f, 0f, 100f, 100f, vectorPaint)
            }

            assertEquals(Color.GREEN, frame.getPixel(20, 20))
            assertEquals(128, Color.alpha(frame.getPixel(50, 50)))
            assertTrue(Color.blue(frame.getPixel(50, 50)) > 240)
            assertEquals(1, diagnostics?.continuityBasePageCount)
            frame.recycle()
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            renderer.close()
            backgroundRenderer.close()
        }
    }

    @Test
    fun removalUsesCurrentBaseForDirtyPixelsWithoutDroppingUnchangedHigh() {
        val rasterizer = ColorRasterizer(blockCall = 4)
        val renderer = renderer(rasterizer)
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val drawingData = DrawingData()
        val removedStroke = testStroke(42)
        drawingData.strokes.add(removedStroke)
        val first = state(drawingData, backgroundRenderer)
        try {
            renderer.prepare(first)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })

            drawingData.strokes.remove(removedStroke)
            val removed = first.copy(
                sceneGeneration = 2L,
                contentRevision = drawingData.contentRevision,
                historyInvalidationScope = HistoryInvalidationScope.strokesRemoved(listOf(removedStroke)),
            )
            renderer.prepare(removed)
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))

            val frame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            renderer.render(Canvas(frame), removed) { }

            assertEquals(128, Color.alpha(frame.getPixel(20, 20)))
            assertTrue(Color.red(frame.getPixel(20, 20)) > 240)
            assertTrue(Color.blue(frame.getPixel(50, 50)) > 240)
            frame.recycle()
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            renderer.close()
            backgroundRenderer.close()
        }
    }

    @Test
    fun powerSaveKeepsVisibleCoverageButSkipsGuardRaster() {
        val rasterizer = ColorRasterizer(blockCall = null)
        val renderer = renderer(rasterizer)
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val state = state(DrawingData(), backgroundRenderer).copy(
            canvasDimensions = Size(2_000, 100),
            viewportRect = RectF(0f, 0f, 100f, 100f),
            prefetchEnvironment = HistoryPrefetchEnvironment(powerSaveMode = true),
        )
        try {
            renderer.prepare(state)

            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            assertEquals(2, rasterizer.callCount.get())
        } finally {
            renderer.close()
            backgroundRenderer.close()
        }
    }

    @Test
    fun ordinaryPanBuildsNewVisibleHighButFastPanDefersIt() {
        val rasterizer = ColorRasterizer(blockCall = null)
        val renderer = renderer(rasterizer)
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val settled = state(DrawingData(), backgroundRenderer).copy(
            canvasDimensions = Size(2_000, 100),
            viewportRect = RectF(0f, 0f, 100f, 100f),
        )
        try {
            renderer.prepare(settled)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            assertEquals(3, rasterizer.callCount.get()) // BASE, visible HIGH, settled guard HIGH.

            val pan = settled.copy(
                viewportRect = RectF(1_100f, 0f, 1_200f, 100f),
                viewportInteraction = HistoryViewportInteraction.Pan,
                isInteracting = true,
            )
            renderer.prepare(pan)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            assertEquals(4, rasterizer.callCount.get())

            val fastPan = pan.copy(
                viewportRect = RectF(1_600f, 0f, 1_700f, 100f),
                viewportInteraction = HistoryViewportInteraction.FastPanOrFling,
                isFastScrolling = true,
            )
            renderer.prepare(fastPan)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            assertEquals(4, rasterizer.callCount.get())
        } finally {
            renderer.close()
            backgroundRenderer.close()
        }
    }

    @Test
    fun smallPanGuardIsBoundedAndPowerSaveDisablesOnlySpeculativeWork() {
        listOf(false, true).forEach { powerSave ->
            val rasterizer = ColorRasterizer(blockCall = null)
            val renderer = renderer(rasterizer)
            val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
            val settled = state(DrawingData(), backgroundRenderer).copy(
                canvasDimensions = Size(2_000, 100),
                viewportRect = RectF(0f, 0f, 100f, 100f),
            )
            try {
                renderer.prepare(settled)
                assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
                assertEquals(3, rasterizer.callCount.get()) // BASE, visible HIGH, ONE_RING.
                val small = settled.copy(
                    viewportRect = RectF(600f, 0f, 700f, 100f),
                    viewportInteraction = HistoryViewportInteraction.Pan,
                    historySmallPan = true,
                    isInteracting = true,
                    prefetchEnvironment = HistoryPrefetchEnvironment(powerSaveMode = powerSave),
                )
                renderer.prepare(small)
                assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
                assertEquals(if (powerSave) 3 else 4, rasterizer.callCount.get())
                // A return across the resident tile must be a cache hit, not another raster.
                renderer.prepare(settled.copy(viewportInteraction = HistoryViewportInteraction.Pan))
                assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
                assertEquals(if (powerSave) 3 else 4, rasterizer.callCount.get())
            } finally {
                renderer.close()
                backgroundRenderer.close()
            }
        }
    }

    @Test
    fun farFastToFarSlowBuildsAndDrawsVisibleHighWhileStillInteracting() {
        HistoryRenderDebugDiagnostics.clear()
        val rasterizer = ColorRasterizer(blockCall = null, renderedStrokeIds = setOf(42))
        val renderer = renderer(rasterizer)
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val drawingData = DrawingData().apply { strokes.add(testStroke(42, RectF(1_620f, 10f, 1_650f, 30f))) }
        val settled = state(drawingData, backgroundRenderer).copy(canvasDimensions = Size(2_000, 100))
        try {
            renderer.prepare(settled)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            val fast = settled.copy(
                viewportRect = RectF(1_600f, 0f, 1_700f, 100f),
                viewportTransform = CanvasViewportTransform(1f, -1_600f, 0f),
                viewportInteraction = HistoryViewportInteraction.FastPanOrFling,
                isInteracting = true,
                isFastScrolling = true,
            )
            renderer.prepare(fast)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            val fastRasterCount = rasterizer.callCount.get()
            val slow = fast.copy(viewportInteraction = HistoryViewportInteraction.Pan, isFastScrolling = false)
            renderer.prepare(slow)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            assertTrue(rasterizer.callCount.get() > fastRasterCount)

            val frame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            try {
                renderer.render(Canvas(frame), slow)
                assertEquals(128, Color.alpha(frame.getPixel(50, 50)))
                assertTrue(Color.blue(frame.getPixel(50, 50)) > 240)
                val snapshot = requireNotNull(HistoryRenderDebugDiagnostics.latestForNote(1L))
                assertTrue(snapshot.interacting)
                assertTrue(snapshot.visibleHighDemandCount > 0)
                assertEquals(0, snapshot.missingVisibleHighCount)
                assertEquals(snapshot.visibleHighDemandCount, snapshot.committedVisibleHighCount)
                assertEquals(0, snapshot.budgetBlockedVisibleHighCount)
                assertEquals("BASE+HIGH", snapshot.presentationMode)
            } finally {
                frame.recycle()
            }
        } finally {
            renderer.close()
            backgroundRenderer.close()
            HistoryRenderDebugDiagnostics.clear()
        }
    }

    @Test
    fun fastMoveReusesCachedHighAcrossViewportWithoutRasterAndLeavesUncachedAreaAtBase() {
        val rasterizer = ColorRasterizer(blockCall = null)
        val renderer = renderer(rasterizer)
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val first = state(DrawingData(), backgroundRenderer).copy(
            canvasDimensions = Size(2_000, 100),
        )
        try {
            renderer.prepare(first)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            val warmCalls = rasterizer.callCount.get()
            var diagnostics: HistoryTileFrameDiagnostics? = null

            val uncached = first.copy(
                viewportRect = RectF(1_600f, 0f, 1_700f, 100f),
                viewportTransform = CanvasViewportTransform(1f, -1_600f, 0f),
                viewportInteraction = HistoryViewportInteraction.FastPanOrFling,
                isFastScrolling = true,
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            )
            renderer.prepare(uncached)
            val baseFrame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            try {
                renderer.render(Canvas(baseFrame), uncached)
                assertEquals(128, Color.alpha(baseFrame.getPixel(50, 50)))
                assertTrue(Color.red(baseFrame.getPixel(50, 50)) > 240)
                val missingDiagnostics = requireNotNull(diagnostics)
                assertTrue(missingDiagnostics.visibleTileCount > 0)
                assertEquals(0, missingDiagnostics.exactHitCount)
                assertTrue(missingDiagnostics.cacheMissSkipCount > 0)
            } finally {
                baseFrame.recycle()
            }

            val cached = first.copy(
                viewportInteraction = HistoryViewportInteraction.FastPanOrFling,
                isFastScrolling = true,
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            )
            renderer.prepare(cached)
            val highFrame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            try {
                renderer.render(Canvas(highFrame), cached)
                assertEquals(128, Color.alpha(highFrame.getPixel(50, 50)))
                assertTrue(Color.blue(highFrame.getPixel(50, 50)) > 240)
                val cachedDiagnostics = requireNotNull(diagnostics)
                assertEquals(cachedDiagnostics.visibleTileCount, cachedDiagnostics.exactHitCount)
                assertEquals(0, cachedDiagnostics.cacheMissSkipCount)
            } finally {
                highFrame.recycle()
            }
            assertEquals(warmCalls, rasterizer.callCount.get())
        } finally {
            renderer.close()
            backgroundRenderer.close()
        }
    }

    @Test
    fun cachedAdjacentHighIsDrawnBeforeViewportPlanCatchesUpWithoutDoubleAlphaOrRaster() {
        val rasterizer = ColorRasterizer(blockCall = null, renderedStrokeIds = setOf(42))
        val renderer = renderer(rasterizer)
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val drawingData = DrawingData().apply { strokes.add(testStroke(42, RectF(610f, 10f, 630f, 30f))) }
        val first = state(drawingData, backgroundRenderer).copy(
            canvasDimensions = Size(2_000, 100),
            viewportRect = RectF(0f, 0f, 100f, 100f),
        )
        try {
            renderer.prepare(first)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            assertEquals(3, rasterizer.callCount.get()) // BASE, current HIGH, adjacent HIGH.

            val seam = first.copy(
                viewportRect = RectF(500f, 0f, 600f, 100f),
                viewportTransform = CanvasViewportTransform(1f, -500f, 0f),
                viewportInteraction = HistoryViewportInteraction.Pan,
                isInteracting = true,
            )
            val seamFrame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            renderer.render(Canvas(seamFrame), seam) // Still no prepare for the crossing viewport.
            for (x in listOf(10, 20)) { // Document x=510 and x=520 lie on opposite sides of the tile seam.
                assertEquals(128, Color.alpha(seamFrame.getPixel(x, 50)))
                assertTrue(Color.blue(seamFrame.getPixel(x, 50)) > 240)
            }
            seamFrame.recycle()

            var diagnostics: HistoryTileFrameDiagnostics? = null
            val adjacent = first.copy(
                viewportRect = RectF(600f, 0f, 700f, 100f),
                viewportTransform = CanvasViewportTransform(1f, -600f, 0f),
                viewportInteraction = HistoryViewportInteraction.Pan,
                isInteracting = true,
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            )
            // No prepare(adjacent): the presentation index still names the previous viewport.
            val highFrame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            renderer.render(Canvas(highFrame), adjacent)
            assertEquals(128, Color.alpha(highFrame.getPixel(50, 50)))
            assertTrue(Color.blue(highFrame.getPixel(50, 50)) > 240)
            assertEquals("BASE+HIGH", diagnostics?.presentationMode)
            assertEquals(0, diagnostics?.visibleExactMissTileCount)
            assertTrue(requireNotNull(diagnostics).visibleInkTileCount > 0)
            highFrame.recycle()
            assertEquals(3, rasterizer.callCount.get())

            val cold = adjacent.copy(
                viewportRect = RectF(1_600f, 0f, 1_700f, 100f),
                viewportTransform = CanvasViewportTransform(1f, -1_600f, 0f),
            )
            val baseFrame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            renderer.render(Canvas(baseFrame), cold)
            assertEquals(128, Color.alpha(baseFrame.getPixel(50, 50)))
            assertTrue(Color.red(baseFrame.getPixel(50, 50)) > 240)
            assertTrue(requireNotNull(diagnostics).visibleExactMissTileCount > 0)
            baseFrame.recycle()

            val returnFrame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            renderer.render(Canvas(returnFrame), adjacent)
            assertEquals(128, Color.alpha(returnFrame.getPixel(50, 50)))
            assertTrue(Color.blue(returnFrame.getPixel(50, 50)) > 240)
            returnFrame.recycle()
            assertEquals(3, rasterizer.callCount.get())

            val differentBranch = adjacent.copy(activeBranchId = "another-branch")
            val branchFrame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            renderer.render(Canvas(branchFrame), differentBranch)
            assertEquals(Color.TRANSPARENT, branchFrame.getPixel(50, 50))
            branchFrame.recycle()

            val changingScale = adjacent.copy(stableRenderScale = 1.25f)
            val scaleFrame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            renderer.render(Canvas(scaleFrame), changingScale)
            assertEquals(128, Color.alpha(scaleFrame.getPixel(50, 50)))
            assertTrue(Color.red(scaleFrame.getPixel(50, 50)) > 240)
            scaleFrame.recycle()

            val zoomFrame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            renderer.render(Canvas(zoomFrame), adjacent.copy(
                viewportInteraction = HistoryViewportInteraction.Zoom,
                viewportScaleUnsettled = true,
            ))
            assertTrue(Color.red(zoomFrame.getPixel(50, 50)) > 240)
            zoomFrame.recycle()
        } finally {
            renderer.close()
            backgroundRenderer.close()
        }
    }

    @Test
    fun realtimeInputCanDrawCachedHighAheadOfViewportPlanWithoutNewRaster() {
        val rasterizer = ColorRasterizer(blockCall = null)
        val renderer = renderer(rasterizer)
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val first = state(DrawingData(), backgroundRenderer).copy(
            canvasDimensions = Size(2_000, 100),
            viewportRect = RectF(600f, 0f, 700f, 100f),
            viewportTransform = CanvasViewportTransform(1f, -600f, 0f),
        )
        try {
            renderer.prepare(first)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            val warmCalls = rasterizer.callCount.get()

            // A pan plans the old viewport while the ink View has already moved back onto a
            // resident HIGH tile. Input activity must defer raster misses, not cached draws.
            val planned = first.copy(
                viewportRect = RectF(0f, 0f, 100f, 100f),
                viewportTransform = CanvasViewportTransform(1f, 0f, 0f),
                viewportInteraction = HistoryViewportInteraction.FastPanOrFling,
                deferCacheMisses = true,
            )
            renderer.prepare(planned)
            var diagnostics: HistoryTileFrameDiagnostics? = null
            val live = first.copy(
                viewportInteraction = HistoryViewportInteraction.FastPanOrFling,
                deferCacheMisses = true,
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            )
            val frame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            try {
                renderer.render(Canvas(frame), live)
                assertEquals(128, Color.alpha(frame.getPixel(50, 50)))
                assertTrue(Color.blue(frame.getPixel(50, 50)) > 240)
                assertEquals("BASE+HIGH", diagnostics?.presentationMode)
                assertEquals(0, diagnostics?.visibleExactMissTileCount)
            } finally {
                frame.recycle()
            }
            assertEquals(warmCalls, rasterizer.callCount.get())
        } finally {
            renderer.close()
            backgroundRenderer.close()
        }
    }

    @Test
    fun debugShortTraceRecordsOnlyChangedDrawSourcesAndRelevantHighRemoval() {
        HistoryRenderDebugDiagnostics.clear()
        val rasterizer = ColorRasterizer(blockCall = null, renderedStrokeIds = setOf(42))
        val renderer = renderer(rasterizer)
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val drawingData = DrawingData().apply { strokes.add(testStroke(42, RectF(610f, 10f, 630f, 30f))) }
        val first = state(drawingData, backgroundRenderer).copy(canvasDimensions = Size(2_000, 100))
        try {
            renderer.prepare(first)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            HistoryRenderDebugDiagnostics.startShortTraceForNote(1L)
            val adjacent = first.copy(
                viewportRect = RectF(600f, 0f, 700f, 100f),
                viewportTransform = CanvasViewportTransform(1f, -600f, 0f),
                viewportInteraction = HistoryViewportInteraction.Pan,
                isInteracting = true,
            )
            render(renderer, adjacent)
            render(renderer, adjacent.copy(historyFrameId = 2L))
            val trace = HistoryRenderDebugDiagnostics.shortTraceForNote(1L)
            assertEquals(1, trace.size)
            val event = trace.single()
            assertEquals("FRAME_CHANGE", event.kind)
            assertEquals(first.viewportRect, event.plannedViewport)
            assertEquals(adjacent.viewportRect, event.actualViewport)
            assertTrue(event.tiles.any { tile ->
                tile.cachePresent && !tile.inCurrent && !tile.inFallback &&
                    tile.drawnSource == "CACHE_HIGH" && tile.contentIdentity.contentRevision == adjacent.contentRevision
            })

            renderer.clearCache()
            assertTrue(HistoryRenderDebugDiagnostics.shortTraceForNote(1L).any {
                it.kind == "VISIBLE_HIGH_REMOVED"
            })
            assertTrue(HistoryRenderDebugDiagnostics.shortTraceForNote(2L).isEmpty())
        } finally {
            renderer.close()
            backgroundRenderer.close()
            HistoryRenderDebugDiagnostics.clear()
        }
    }

    @Test
    fun debugShortTraceKeepsAtMost128ChangesForOneNote() {
        HistoryRenderDebugDiagnostics.clear()
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val original = state(DrawingData(), backgroundRenderer)
        try {
            HistoryRenderDebugDiagnostics.startShortTraceForNote(1L)
            repeat(200) { index ->
                HistoryRenderDebugDiagnostics.recordFrame(
                    state = original.copy(
                        historyFrameId = index.toLong(),
                        viewportInteraction = if (index % 2 == 0) HistoryViewportInteraction.Pan
                        else HistoryViewportInteraction.Settled,
                    ),
                    plannedViewport = HistoryRect(0f, 0f, 100f, 100f),
                    demandRevision = 1L,
                    presentation = HistoryHighPresentation(emptySet(), emptySet(), HistoryMutationKind.NONE),
                    visibleKeys = emptySet(),
                    drawnSources = emptyMap(),
                    baseSources = emptyMap(),
                    getHigh = { null },
                )
            }
            assertEquals(128, HistoryRenderDebugDiagnostics.shortTraceForNote(1L).size)
            assertEquals(72L, HistoryRenderDebugDiagnostics.shortTraceForNote(1L).first().frameId)
            assertTrue(HistoryRenderDebugDiagnostics.shortTraceForNote(2L).isEmpty())
        } finally {
            backgroundRenderer.close()
            HistoryRenderDebugDiagnostics.clear()
        }
    }

    @Test
    fun removalOnEnteringCachedGuardTileNeverPaintsRemovedInkBeforeReplacement() {
        val rasterizer = ColorRasterizer(blockCall = 4)
        val renderer = renderer(rasterizer)
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val removedStroke = testStroke(42, RectF(610f, 10f, 630f, 30f))
        val drawingData = DrawingData().apply { strokes.add(removedStroke) }
        val first = state(drawingData, backgroundRenderer).copy(canvasDimensions = Size(2_000, 100))
        try {
            renderer.prepare(first)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            drawingData.strokes.remove(removedStroke)
            val removed = first.copy(
                sceneGeneration = 2L,
                contentRevision = drawingData.contentRevision,
                historyInvalidationScope = HistoryInvalidationScope.strokesRemoved(listOf(removedStroke)),
                viewportRect = RectF(600f, 0f, 700f, 100f),
                viewportTransform = CanvasViewportTransform(1f, -600f, 0f),
                viewportInteraction = HistoryViewportInteraction.Pan,
                isInteracting = true,
            )
            renderer.prepare(removed)
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))
            val beforeDraw = rasterizer.callCount.get()
            val frame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            renderer.render(Canvas(frame), removed) { }
            assertTrue("Removed ink must not be drawn from cached guard HIGH", Color.blue(frame.getPixel(20, 20)) < 50)
            assertEquals(beforeDraw, rasterizer.callCount.get())
            frame.recycle()
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            renderer.close()
            backgroundRenderer.close()
        }
    }

    @Test
    fun drawnCurrentSnapshotConfirmsFinishedStrokeHandoffIdentity() {
        val rasterizer = ColorRasterizer(blockCall = null, renderedStrokeIds = setOf(42))
        val renderer = renderer(rasterizer)
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val confirmations = mutableListOf<RenderedStrokeConfirmation>()
        val drawingData = DrawingData().apply { strokes.add(testStroke(42)) }
        val state = state(drawingData, backgroundRenderer).copy(onRenderedStrokeIds = confirmations::add)
        try {
            renderer.prepare(state)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })

            val frame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            renderer.render(Canvas(frame), state)

            assertEquals(setOf(42), confirmations.single().strokeIds)
            assertEquals(state.contentRevision, confirmations.single().contentRevision)
            assertEquals(state.sceneGeneration, confirmations.single().sceneGeneration)
            frame.recycle()
        } finally {
            renderer.close()
            backgroundRenderer.close()
        }
    }

    @Test
    fun pureAppendUsesPreviousBaseUntilCurrentBaseIsReady() {
        val rasterizer = ColorRasterizer(blockCall = 3)
        val renderer = renderer(rasterizer)
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val drawingData = DrawingData()
        val first = state(drawingData, backgroundRenderer)
        var diagnostics: HistoryTileFrameDiagnostics? = null
        try {
            renderer.prepare(first)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })

            val added = testStroke(42)
            drawingData.strokes.add(added)
            val appended = first.copy(
                sceneGeneration = 2L,
                contentRevision = drawingData.contentRevision,
                historyInvalidationScope = HistoryInvalidationScope.handoffStrokeAdded(added),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            )
            renderer.prepare(appended)
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))

            val frame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            renderer.render(Canvas(frame), appended) { }

            assertEquals(128, Color.alpha(frame.getPixel(50, 50)))
            assertTrue(Color.blue(frame.getPixel(50, 50)) > 240)
            assertEquals(1, diagnostics?.continuityBasePageCount)
            frame.recycle()
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            renderer.close()
            backgroundRenderer.close()
        }
    }

    @Test
    fun appendWithoutVisibleHandoffRejectsPreviousBase() {
        val rasterizer = ColorRasterizer(blockCall = 3)
        val renderer = renderer(rasterizer)
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val drawingData = DrawingData()
        val first = state(drawingData, backgroundRenderer)
        var diagnostics: HistoryTileFrameDiagnostics? = null
        try {
            renderer.prepare(first)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })

            val added = testStroke(43)
            drawingData.strokes.add(added)
            val appended = first.copy(
                sceneGeneration = 2L,
                contentRevision = drawingData.contentRevision,
                historyInvalidationScope = HistoryInvalidationScope.strokeAdded(added),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            )
            renderer.prepare(appended)
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))

            val frame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            renderer.render(Canvas(frame), appended) { }

            assertEquals(0, diagnostics?.continuityBasePageCount)
            frame.recycle()
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            renderer.close()
            backgroundRenderer.close()
        }
    }

    @Test
    fun reorderedStrokePrefixRejectsAppendReuse() {
        val rasterizer = ColorRasterizer(blockCall = 3)
        val renderer = renderer(rasterizer)
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val drawingData = DrawingData()
        val firstStroke = testStroke(40)
        val secondStroke = testStroke(41)
        drawingData.strokes.addAll(listOf(firstStroke, secondStroke))
        val first = state(drawingData, backgroundRenderer)
        var diagnostics: HistoryTileFrameDiagnostics? = null
        try {
            renderer.prepare(first)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })

            val added = testStroke(42)
            drawingData.strokes.replaceAll(listOf(secondStroke, firstStroke, added))
            val reordered = first.copy(
                sceneGeneration = 2L,
                contentRevision = drawingData.contentRevision,
                historyInvalidationScope = HistoryInvalidationScope.handoffStrokeAdded(added),
                onHistoryTileFrameDiagnostics = { diagnostics = it },
            )
            renderer.prepare(reordered)
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))

            val frame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            var vectorDrawCount = 0
            renderer.render(Canvas(frame), reordered) { vectorDrawCount += 1 }

            assertEquals(0, diagnostics?.continuityBasePageCount)
            assertEquals(3, vectorDrawCount)
            frame.recycle()
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            renderer.close()
            backgroundRenderer.close()
        }
    }

    @Test
    fun appendVectorTailConfirmsStrokeBeforeDirtyHighHandoffCompletes() {
        val renderer = renderer(SceneIdsRasterizer())
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val drawingData = DrawingData()
        val confirmations = mutableListOf<RenderedStrokeConfirmation>()
        val first = state(drawingData, backgroundRenderer).copy(onRenderedStrokeIds = confirmations::add)
        try {
            renderer.prepare(first)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })

            val added = testStroke(42)
            drawingData.strokes.add(added)
            val realtimeAppend = first.copy(
                sceneGeneration = 2L,
                contentRevision = drawingData.contentRevision,
                historyInvalidationScope = HistoryInvalidationScope.handoffStrokeAdded(added),
                deferCacheMisses = true,
            )
            renderer.prepare(realtimeAppend)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })

            val sourceFrame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            var vectorTailDrawCount = 0
            renderer.render(Canvas(sourceFrame), realtimeAppend) { vectorTailDrawCount += 1 }
            assertEquals(1, vectorTailDrawCount)
            assertTrue(confirmations.any { 42 in it.strokeIds })
            sourceFrame.recycle()

            val settled = realtimeAppend.copy(
                deferCacheMisses = false,
                historyInvalidationScope = HistoryInvalidationScope.None,
            )
            renderer.prepare(settled)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })

            val targetFrame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            renderer.render(Canvas(targetFrame), settled) { vectorTailDrawCount += 1 }
            assertTrue(confirmations.any { 42 in it.strokeIds })
            assertEquals(1, vectorTailDrawCount)
            targetFrame.recycle()
        } finally {
            renderer.close()
            backgroundRenderer.close()
        }
    }

    @Test
    fun appendSafeRenderRaceKeepsRetainedSceneAndVectorTailVisibleWithoutCapturingInDraw() {
        val renderer = renderer(SceneIdsRasterizer())
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val original = testStroke(41)
        val drawingData = DrawingData().apply { strokes.add(original) }
        val confirmations = mutableListOf<RenderedStrokeConfirmation>()
        val first = state(drawingData, backgroundRenderer).copy(onRenderedStrokeIds = confirmations::add)
        try {
            renderer.prepare(first)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })

            val added = testStroke(42)
            drawingData.strokes.add(added)
            val racedState = first.copy(
                sceneGeneration = 2L,
                contentRevision = drawingData.contentRevision,
                historyInvalidationScope = HistoryInvalidationScope.handoffStrokeAdded(added),
            )
            val frame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            var vectorDrawCount = 0
            renderer.render(Canvas(frame), racedState) { vectorDrawCount += 1 }

            assertEquals(2, vectorDrawCount)
            assertTrue(confirmations.any { 42 in it.strokeIds })
            frame.recycle()
        } finally {
            renderer.close()
            backgroundRenderer.close()
        }
    }

    private fun renderer(rasterizer: HistoryRasterizer) = BaseHighInkHistoryRenderer(
        baseCacheBytes = 1024L * 1024L,
        highCacheBytes = 1024L * 1024L,
        rasterizer = rasterizer,
    )

    private fun render(renderer: BaseHighInkHistoryRenderer, state: InkHistoryRenderState) {
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        try {
            renderer.render(Canvas(bitmap), state)
        } finally {
            bitmap.recycle()
        }
    }

    private fun state(drawingData: DrawingData, backgroundRenderer: PageBackgroundRenderer) = InkHistoryRenderState(
        drawingData = drawingData,
        hiddenStrokeIds = emptySet(),
        canvasConfig = CanvasConfig(),
        canvasDimensions = Size(100, 100),
        pageLayout = null,
        pageGapPx = 0f,
        viewportTransform = CanvasViewportTransform(1f, 0f, 0f),
        renderScaleBucket = 1f,
        historyRenderScaleBucket = 1f,
        viewportRect = RectF(0f, 0f, 100f, 100f),
        viewportInteraction = HistoryViewportInteraction.Settled,
        stableRenderScale = 1f,
        sceneGeneration = 1L,
        contentRevision = drawingData.contentRevision,
        noteId = 1L,
        activeBranchId = "main",
        pageBackgroundRenderer = backgroundRenderer,
        renderPageBackgrounds = false,
        historyCoverageReuseContextSignature = "test",
    )

    private fun eventually(timeoutMs: Long = 2_000L, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(10L)
        }
        return condition()
    }

    private fun testStroke(id: Int, bounds: RectF = RectF(10f, 10f, 30f, 30f)): Stroke = Stroke(
        id = id,
        brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
        inkStroke = allocateWithoutConstructor(InkStroke::class.java),
        bounds = bounds,
        points = listOf(
            StrokePoint(bounds.left, bounds.top, 1f, 0L),
            StrokePoint(bounds.right, bounds.bottom, 1f, 8L),
        ),
        pageIndex = 0,
        coordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        return (unsafeField.get(null) as sun.misc.Unsafe).allocateInstance(clazz) as T
    }

    private class ColorRasterizer(
        private val blockCall: Int?,
        private val renderedStrokeIds: Set<Int> = emptySet(),
    ) : HistoryRasterizer {
        val callCount = AtomicInteger(0)
        val blockedCallStarted = CountDownLatch(1)
        val releaseBlockedCall = CountDownLatch(if (blockCall == null) 0 else 1)

        override fun rasterize(request: HistoryRasterRequest, isCanceled: () -> Boolean): HistoryRasterResult {
            val call = callCount.incrementAndGet()
            if (call == blockCall) {
                blockedCallStarted.countDown()
                releaseBlockedCall.await(2, TimeUnit.SECONDS)
            }
            if (isCanceled()) return HistoryRasterResult.StaleOrCanceled
            val color = if (request.key is HistoryBaseKey) {
                Color.argb(128, 255, 0, 0)
            } else {
                Color.argb(128, 0, 0, 255)
            }
            val bitmap = Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(color)
            return HistoryRasterResult.Success(bitmap, renderedStrokeIds)
        }
    }

    private class MaterializationRasterizer : HistoryRasterizer {
        val rasteredPageIds = java.util.Collections.synchronizedList(mutableListOf<Long>())
        val newPageStarted = CountDownLatch(1)
        val releaseNewPage = CountDownLatch(1)

        override fun rasterize(request: HistoryRasterRequest, isCanceled: () -> Boolean): HistoryRasterResult {
            val pageId = request.page.identity.pageId
            rasteredPageIds += pageId
            val strokeIds = request.page.strokes.mapTo(linkedSetOf()) { it.stroke.id }
            if (44 in strokeIds) {
                newPageStarted.countDown()
                releaseNewPage.await(2, TimeUnit.SECONDS)
            }
            if (isCanceled()) return HistoryRasterResult.StaleOrCanceled
            val color = if (44 in strokeIds) Color.argb(128, 0, 255, 0)
                else Color.argb(128, 0, 0, 255)
            val bitmap = Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(color)
            return HistoryRasterResult.Success(bitmap, strokeIds)
        }
    }

    private class SceneIdsRasterizer : HistoryRasterizer {
        override fun rasterize(request: HistoryRasterRequest, isCanceled: () -> Boolean): HistoryRasterResult {
            if (isCanceled()) return HistoryRasterResult.StaleOrCanceled
            val bitmap = Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.argb(128, 0, 0, 255))
            return HistoryRasterResult.Success(
                bitmap = bitmap,
                renderedStrokeIds = request.page.strokes.mapTo(linkedSetOf()) { it.stroke.id },
            )
        }
    }
}
