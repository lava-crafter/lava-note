// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import android.graphics.RectF
import android.graphics.Bitmap
import android.util.Size
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageContentType
import com.lavacrafter.notes.ink.pdf.PdfBackendRenderResult
import com.lavacrafter.notes.ink.pdf.PdfPageIdentity
import com.lavacrafter.notes.ink.pdf.PdfRasterizer
import com.lavacrafter.notes.ink.pdf.PdfRasterRequest
import com.lavacrafter.notes.ink.pdf.PdfRenderCoordinator
import com.lavacrafter.notes.ink.pdf.PdfScaleBucketId
import com.lavacrafter.notes.ink.pdf.PdfScaleBucketPolicy
import com.lavacrafter.notes.ink.pdf.PdfSourceRevision
import com.lavacrafter.notes.ink.pdf.PdfStableScaleBucket
import com.lavacrafter.notes.ink.pdf.PdfViewportMotionState
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageBackgroundRendererTest {
    @Test
    fun measurementReportsActualSelectedDensityNotDemandOrFullyExcludedResources() {
        val full = com.lavacrafter.notes.performance.QualityRect(0.0, 0.0, 10.0, 10.0)
        val collector = com.lavacrafter.notes.performance.LayerQualityCollector("pdf", full, 1.0)
        collector.required(listOf(full))
        collector.capacity = mapOf("plannedRasterScale" to 0.75)
        collector.draw(full, 0.75, excluded = listOf(full))
        collector.draw(com.lavacrafter.notes.performance.QualityRect(0.0, 0.0, 5.0, 10.0), 1.25)
        collector.draw(full, 0.01, vector = true)
        assertEquals(1.25, collector.finish().capacity["actualRasterScale"])
        collector.draw(com.lavacrafter.notes.performance.QualityRect(5.0, 0.0, 10.0, 10.0), 1.0)
        assertEquals(1.0, collector.finish().capacity["actualRasterScale"])
        assertEquals(0.75, collector.finish().capacity["plannedRasterScale"])
    }

    @Test
    fun multiscaleResidentCoverageMatchesIndependentMixedAlphaSceneAfterZoomOutAndBack() {
        val context = RuntimeEnvironment.getApplication()
        val root = File(context.cacheDir, "pdf-multiscale-pixels").apply { deleteRecursively(); mkdirs() }
        val store = NoteContentFileStore(context, root)
        val source = File(store.noteDir(7L), "pdf/source.pdf").apply {
            parentFile?.mkdirs(); writeText("initial source")
        }
        var changed = false
        val calls = mutableListOf<PdfRasterRequest>()
        fun drawScene(canvas: android.graphics.Canvas) {
            val paint = android.graphics.Paint()
            paint.color = if (changed) android.graphics.Color.argb(128, 0, 255, 0)
                else android.graphics.Color.argb(128, 255, 0, 0)
            canvas.drawRect(0f, 0f, 384f, 100f, paint)
            paint.color = android.graphics.Color.argb(96, 0, 0, 255)
            canvas.drawRect(128f, 0f, 640f, 100f, paint)
        }
        val coordinator = PdfRenderCoordinator(rasterizer = object : PdfRasterizer {
            override fun rasterize(request: PdfRasterRequest, isCanceled: () -> Boolean): PdfBackendRenderResult {
                calls += request
                val bitmap = Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(bitmap)
                canvas.translate(request.offsetX, request.offsetY)
                canvas.scale(request.renderScale, request.renderScale)
                // Model a lossy low-density approximation. It is still the same source identity.
                if (request.renderScale < 1.25f && !changed) bitmap.eraseColor(android.graphics.Color.argb(128, 80, 80, 80))
                else drawScene(canvas)
                return PdfBackendRenderResult.Success(bitmap)
            }
        }, highCacheBytes = 16L * 1024 * 1024,
            scope = CoroutineScope(Dispatchers.Unconfined))
        val renderer = PageBackgroundRenderer(context) { _, _ -> coordinator }
        val content = PageContentData(pageIndex = 0, type = PageContentType.PDF,
            sourcePath = "pdf/source.pdf", sourcePageWidth = 640f, sourcePageHeight = 100f).let {
            it.copy(background = it.background.copy(pdfSourceMetricsVersion = 1))
        }
        val layout = com.lavacrafter.notes.model.PageLayout.build(listOf(content), 640f, 100f, 0f)
        val first = InkHistoryRenderState(drawingData = null, hiddenStrokeIds = emptySet(),
            canvasConfig = com.lavacrafter.notes.model.CanvasConfig(), canvasDimensions = Size(640, 100),
            pageLayout = layout, pageGapPx = 0f,
            viewportTransform = com.lavacrafter.notes.model.CanvasViewportTransform(1.25f, 0f, 0f),
            renderScaleBucket = 1.25f, viewportRect = RectF(0f, 0f, 640f, 100f), stableRenderScale = 1.25f,
            rasterTargetScale = 1.25f, contentRevision = 1L, noteId = 7L, activeBranchId = "main",
            noteContentFileStore = store, pageBackgroundRenderer = renderer)
        fun assertScene(state: InkHistoryRenderState) {
            val scale = state.viewportTransform.safeScale
            val frame = Bitmap.createBitmap((640 * scale).toInt(), (100 * scale).toInt(), Bitmap.Config.ARGB_8888)
            val reference = Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888)
            val sceneReference = Bitmap.createBitmap(800, 125, Bitmap.Config.ARGB_8888)
            val collector = com.lavacrafter.notes.performance.LayerQualityCollector("pdf",
                com.lavacrafter.notes.performance.QualityRect(0.0, 0.0, 640.0, 100.0), scale.toDouble()).apply {
                required(listOf(viewport)); allHighTilesComplete = true
            }
            try {
                val canvas = android.graphics.Canvas(frame).apply { scale(scale, scale) }
                renderer.renderPage(canvas, 0, layout.pageRect(layout.pageSpec(0)!!), state.viewportRect,
                    state.copy().also { it.qualityCollector = collector })
                val expected = android.graphics.Canvas(reference)
                expected.drawColor(android.graphics.Color.WHITE)
                expected.scale(scale, scale)
                // Independent whole-scene reference at the retained best density. Reprojecting
                // it uses the same sampling contract, but no tile grids/cache/draw helpers.
                android.graphics.Canvas(sceneReference).apply { scale(1.25f, 1.25f); drawScene(this) }
                expected.drawBitmap(sceneReference, null, RectF(0f, 0f, 640f, 100f),
                    android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
                for (y in 2 until frame.height - 2) for (x in 2 until frame.width - 2) {
                    assertEquals("scale=$scale pixel=($x,$y)", reference.getPixel(x, y), frame.getPixel(x, y))
                }
                val quality = collector.finish()
                assertTrue("actual cross-bucket raster coverage must remain complete: $quality", quality.allHighTilesComplete)
                assertEquals(quality.requiredArea, quality.highArea, 0.01)
                assertEquals(0.0, quality.vectorArea, 0.0)
            } finally { frame.recycle(); reference.recycle(); sceneReference.recycle() }
        }
        try {
            for (scale in listOf(1.25f, 1f, 0.75f, 0.9f, 1.25f)) {
                val state = first.copy(stableRenderScale = scale, rasterTargetScale = scale,
                    viewportTransform = com.lavacrafter.notes.model.CanvasViewportTransform(scale, 0f, 0f))
                renderer.scheduleViewport(state)
                if (calls.none { it.key.fixedTileEdgePx == 256 }) {
                    val identity = PdfPageIdentity(7L, "pdf/source.pdf", 0)
                    val page = com.lavacrafter.notes.ink.pdf.PdfPageTileRect(0f, 0f, 640f, 100f)
                    val keys = com.lavacrafter.notes.ink.pdf.PdfTilePlanner.plan(page, page, identity,
                        PdfSourceRevision.from(source), PdfScaleBucketId(1_250), fixedTileEdgePx = 256).visibleTileKeys
                    coordinator.publishDemand(com.lavacrafter.notes.ink.pdf.PdfTileDemand(renderer.measurementDemandRevision,
                        visibleHigh = keys.map { PdfRasterRequest.highTile(it, source, page) }))
                }
                assertScene(state)
            }
            assertEquals("zooming back must reuse original high grid", 2,
                calls.count { it.key.fixedTileEdgePx == 512 && it.renderScale == 1.25f })
            assertEquals(4, calls.count { it.key.fixedTileEdgePx == 256 })
            changed = true
            source.appendText(" changed content")
            renderer.scheduleViewport(first)
            assertScene(first) // Old sharper red pixels must not reappear for a new source revision.
        } finally { renderer.close(); root.deleteRecursively() }
    }

    @Test
    fun sharedRasterTargetSelectsActualPdfHighDemandDespiteStableOneX() {
        val context = RuntimeEnvironment.getApplication()
        val root = File(context.cacheDir, "pdf-shared-raster-target").apply { deleteRecursively(); mkdirs() }
        val store = NoteContentFileStore(context, root)
        val source = File(store.noteDir(7L), "pdf/source.pdf").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }
        val coordinator = PdfRenderCoordinator(
            rasterizer = object : PdfRasterizer {
                override fun rasterize(request: PdfRasterRequest, isCanceled: () -> Boolean): PdfBackendRenderResult {
                    return PdfBackendRenderResult.Success(Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888))
                }
            },
            highCacheBytes = 8L * 1024L * 1024L,
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
        val renderer = PageBackgroundRenderer(context) { _, _ -> coordinator }
        val identity = PdfPageIdentity(7L, "pdf/source.pdf", 0)
        val layout = com.lavacrafter.notes.model.PageLayout.build(
            pageContents = listOf(PageContentData(
                pageIndex = 0,
                type = PageContentType.PDF,
                sourcePath = "pdf/source.pdf",
                sourcePageWidth = 612f,
                sourcePageHeight = 792f,
            )),
            defaultPageWidthPx = 612f,
            defaultPageHeightPx = 792f,
            pageGapPx = 0f,
        )
        val state = InkHistoryRenderState(
            drawingData = null,
            hiddenStrokeIds = emptySet(),
            canvasConfig = com.lavacrafter.notes.model.CanvasConfig(),
            canvasDimensions = Size(100, 100),
            pageLayout = layout,
            pageGapPx = 0f,
            viewportTransform = com.lavacrafter.notes.model.CanvasViewportTransform(10f, 0f, 0f),
            renderScaleBucket = 1f,
            viewportRect = RectF(0f, 0f, 10f, 10f),
            stableRenderScale = 1f,
            rasterTargetScale = 10f,
            contentRevision = 1L,
            noteId = 7L,
            activeBranchId = "main",
            noteContentFileStore = store,
            pageBackgroundRenderer = renderer,
        )
        try {
            renderer.scheduleViewport(state)
            val highKeys = coordinator.visibleHighKeys(identity)
            assertTrue("actual PDF visible HIGH demand must be present", highKeys.isNotEmpty())
            assertTrue("every visible PDF HIGH key must use shared 10x target: $highKeys",
                highKeys.all { it.scaleBucketId.rasterScale == 10f })
            assertEquals(1, coordinator.snapshot().visibleHighRequiredCount)

            renderer.scheduleViewport(state.copy(rasterTargetScale = 1f))
            val returnedKeys = coordinator.visibleHighKeys(identity)
            assertTrue("target returning to 1x must replace 10x demand: $returnedKeys",
                returnedKeys.isNotEmpty() && returnedKeys.all { it.scaleBucketId.rasterScale == 1f })
        } finally {
            renderer.close()
            root.deleteRecursively()
        }
    }

    /** P7-D2 (Phase 7 §17.33): a pinch through an intermediate bucket keeps demanding resident finer HIGH. */
    @Test
    fun zoomingWithHighRequiredDemandsResidentFinerTilesInsteadOfAnIntermediateBucket() {
        val context = RuntimeEnvironment.getApplication()
        val root = File(context.cacheDir, "pdf-zoom-reuse").apply { deleteRecursively(); mkdirs() }
        val store = NoteContentFileStore(context, root)
        File(store.noteDir(7L), "pdf/source.pdf").apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(1, 2, 3)) }
        val rastered = java.util.Collections.synchronizedList(mutableListOf<PdfRasterRequest>())
        val coordinator = PdfRenderCoordinator(
            rasterizer = object : PdfRasterizer {
                override fun rasterize(request: PdfRasterRequest, isCanceled: () -> Boolean): PdfBackendRenderResult {
                    rastered += request
                    return PdfBackendRenderResult.Success(Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888))
                }
            },
            highCacheBytes = 32L * 1024L * 1024L,
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
        val renderer = PageBackgroundRenderer(context) { _, _ -> coordinator }
        val identity = PdfPageIdentity(7L, "pdf/source.pdf", 0)
        val layout = com.lavacrafter.notes.model.PageLayout.build(
            pageContents = listOf(PageContentData(pageIndex = 0, type = PageContentType.PDF,
                sourcePath = "pdf/source.pdf", sourcePageWidth = 612f, sourcePageHeight = 792f)),
            defaultPageWidthPx = 612f, defaultPageHeightPx = 792f, pageGapPx = 0f,
        )
        val settledAt10 = InkHistoryRenderState(
            drawingData = null, hiddenStrokeIds = emptySet(),
            canvasConfig = com.lavacrafter.notes.model.CanvasConfig(), canvasDimensions = Size(100, 100),
            pageLayout = layout, pageGapPx = 0f,
            viewportTransform = com.lavacrafter.notes.model.CanvasViewportTransform(10f, 0f, 0f),
            renderScaleBucket = 10f, viewportRect = RectF(0f, 0f, 10f, 10f), stableRenderScale = 10f,
            rasterTargetScale = 10f, contentRevision = 1L, noteId = 7L, activeBranchId = "main",
            noteContentFileStore = store, pageBackgroundRenderer = renderer,
        )
        val zoomingAt8 = settledAt10.copy(
            viewportTransform = com.lavacrafter.notes.model.CanvasViewportTransform(8.2f, 0f, 0f),
            viewportRect = RectF(0f, 0f, 12.2f, 12.2f), rasterTargetScale = 8.2f, viewportGeneration = 1L,
            pdfMotion = com.lavacrafter.notes.ink.pdf.PdfViewportMotionSnapshot.Settled.copy(
                state = PdfViewportMotionState.ZOOM_UNSETTLED, highRequiredWhileMoving = true),
        )
        fun waitCached(keys: Set<com.lavacrafter.notes.ink.pdf.PdfHighTileKey>): Boolean {
            val deadline = System.currentTimeMillis() + 2_000L
            while (System.currentTimeMillis() < deadline) {
                if (keys.all { coordinator.getHigh(it) != null }) return true
                Thread.sleep(10L)
            }
            return false
        }
        try {
            renderer.scheduleViewport(settledAt10)
            val fine = coordinator.visibleHighKeys(identity)
            assertTrue(fine.isNotEmpty() && fine.all { it.scaleBucketId.rasterScale == 10f })
            assertTrue(waitCached(fine))
            val rasteredBefore = rastered.size

            renderer.scheduleViewport(zoomingAt8)
            val reused = coordinator.visibleHighKeys(identity)
            assertEquals("moving demand keeps the resident 10x tiles that cover the view", fine, reused)
            Thread.sleep(50L)
            assertEquals("no intermediate HIGH is rastered", 0,
                rastered.drop(rasteredBefore).size)

            // Settled at the same scale still asks for the exact bucket.
            renderer.scheduleViewport(zoomingAt8.copy(viewportGeneration = 2L,
                pdfMotion = com.lavacrafter.notes.ink.pdf.PdfViewportMotionSnapshot.Settled))
            val settled = coordinator.visibleHighKeys(identity)
            assertTrue("settled demand uses the exact bucket: $settled",
                settled.isNotEmpty() && settled.all { it.scaleBucketId == PdfScaleBucketPolicy.select(8.2f) })
        } finally {
            renderer.close()
            root.deleteRecursively()
        }
    }

    /**
     * Phase 10 W3: while the pen writes (REALTIME_INK) the PDF layer asks for no new visible HIGH, and since Phase 9
     * there is no BASE under it, so an area the viewport passively scrolls into while writing stays paper until the
     * pen has been up for the realtime window. Already shown tiles must not cost new raster work while writing.
     */
    @Test
    fun writingAfterAPassiveScrollRastersOnlyTheNewlyExposedArea() {
        val context = RuntimeEnvironment.getApplication()
        val root = File(context.cacheDir, "pdf-realtime-exposed").apply { deleteRecursively(); mkdirs() }
        val store = NoteContentFileStore(context, root)
        File(store.noteDir(7L), "pdf/source.pdf").apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(1, 2, 3)) }
        val rastered = java.util.Collections.synchronizedList(mutableListOf<PdfRasterRequest>())
        val coordinator = PdfRenderCoordinator(
            rasterizer = object : PdfRasterizer {
                override fun rasterize(request: PdfRasterRequest, isCanceled: () -> Boolean): PdfBackendRenderResult {
                    rastered += request
                    return PdfBackendRenderResult.Success(Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888))
                }
            },
            highCacheBytes = 64L * 1024L * 1024L,
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
        val renderer = PageBackgroundRenderer(context) { _, _ -> coordinator }
        val identity = PdfPageIdentity(7L, "pdf/source.pdf", 0)
        val layout = com.lavacrafter.notes.model.PageLayout.build(
            pageContents = listOf(PageContentData(pageIndex = 0, type = PageContentType.PDF,
                sourcePath = "pdf/source.pdf", sourcePageWidth = 612f, sourcePageHeight = 792f)),
            defaultPageWidthPx = 612f, defaultPageHeightPx = 792f, pageGapPx = 0f,
        )
        val settled = InkHistoryRenderState(
            drawingData = null, hiddenStrokeIds = emptySet(),
            canvasConfig = com.lavacrafter.notes.model.CanvasConfig(), canvasDimensions = Size(600, 600),
            pageLayout = layout, pageGapPx = 0f,
            viewportTransform = com.lavacrafter.notes.model.CanvasViewportTransform(2f, 0f, 0f),
            renderScaleBucket = 2f, viewportRect = RectF(0f, 0f, 300f, 300f), stableRenderScale = 2f,
            rasterTargetScale = 2f, contentRevision = 1L, noteId = 7L, activeBranchId = "main",
            noteContentFileStore = store, pageBackgroundRenderer = renderer,
        )
        val realtime = com.lavacrafter.notes.ink.pdf.PdfViewportMotionSnapshot.Settled.copy(
            state = PdfViewportMotionState.REALTIME_INK)
        fun waitCached(keys: Set<com.lavacrafter.notes.ink.pdf.PdfHighTileKey>): Boolean {
            val deadline = System.currentTimeMillis() + 2_000L
            while (System.currentTimeMillis() < deadline) {
                if (keys.all { coordinator.getHigh(it) != null }) return true
                Thread.sleep(10L)
            }
            return false
        }
        try {
            renderer.scheduleViewport(settled)
            val shown = coordinator.visibleHighKeys(identity)
            assertTrue(shown.isNotEmpty() && waitCached(shown))
            val rasteredBefore = rastered.size

            // Writing without moving: nothing new to raster.
            renderer.scheduleViewport(settled.copy(viewportGeneration = 1L, pdfMotion = realtime))
            Thread.sleep(50L)
            assertEquals("writing in place rasters nothing", 0, rastered.size - rasteredBefore)

            // The viewport moves 480 units down (past the guard ring) while the pen is still writing.
            renderer.scheduleViewport(settled.copy(viewportGeneration = 2L, viewportRect = RectF(0f, 480f, 300f, 780f),
                viewportTransform = com.lavacrafter.notes.model.CanvasViewportTransform(2f, 0f, -960f), pdfMotion = realtime))
            val deadline = System.currentTimeMillis() + 2_000L
            while (rastered.size == rasteredBefore && System.currentTimeMillis() < deadline) Thread.sleep(10L)
            val newlyRastered = rastered.drop(rasteredBefore).map { it.key }
            assertTrue("the newly exposed area is rastered while writing", newlyRastered.isNotEmpty())
            assertTrue("already shown tiles are not rastered again: $newlyRastered", newlyRastered.none { it in shown })
        } finally {
            renderer.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun pdfLookaheadBandOnlyForMovingStatesThatOweHighAndOnlyAheadOfTheMotion() {
        val viewport = RectF(0f, 400f, 1_000f, 800f)
        fun band(state: PdfViewportMotionState, required: Boolean = true, speculative: Boolean = true,
                 direction: com.lavacrafter.notes.ink.pdf.PdfTileGuardDirection = com.lavacrafter.notes.ink.pdf.PdfTileGuardDirection.BOTTOM) =
            com.lavacrafter.notes.ink.pdf.PdfMotionPolicy.lookaheadBand(viewport, state, required, speculative, direction)?.let {
                listOf(it.left, it.top, it.right, it.bottom)
            }

        assertEquals(listOf(0f, 800f, 1_000f, 900f), band(PdfViewportMotionState.FAR_OR_FAST_MOVE))
        assertEquals(listOf(0f, 300f, 1_000f, 400f), band(PdfViewportMotionState.MEDIUM_MOVE, direction = com.lavacrafter.notes.ink.pdf.PdfTileGuardDirection.TOP))
        // P7-H (§17.53): a small move always plans visible HIGH, so it owes the band whatever the quality class.
        assertEquals(listOf(0f, 800f, 1_000f, 900f), band(PdfViewportMotionState.SMALL_MOVE))
        assertEquals(listOf(0f, 800f, 1_000f, 900f), band(PdfViewportMotionState.SMALL_MOVE, required = false))
        listOf(
            band(PdfViewportMotionState.SETTLED),
            band(PdfViewportMotionState.ZOOM_UNSETTLED), band(PdfViewportMotionState.REALTIME_INK),
            band(PdfViewportMotionState.FAR_OR_FAST_MOVE, required = false),
            band(PdfViewportMotionState.FAR_OR_FAST_MOVE, speculative = false),
            band(PdfViewportMotionState.SMALL_MOVE, speculative = false),
            band(PdfViewportMotionState.SMALL_MOVE, direction = com.lavacrafter.notes.ink.pdf.PdfTileGuardDirection.NONE),
            band(PdfViewportMotionState.FAR_OR_FAST_MOVE, direction = com.lavacrafter.notes.ink.pdf.PdfTileGuardDirection.NONE),
        ).forEach { assertEquals(null, it) }
    }

    @Test
    fun settledAdjacentBandsAreOneTileRowEachSideOnlyWhenSettledAndSpeculative() {
        val viewport = RectF(0f, 400f, 1_000f, 800f)
        val bands = com.lavacrafter.notes.ink.pdf.PdfMotionPolicy.settledAdjacentBands(viewport, PdfViewportMotionState.SETTLED, true, 128f)
            .map { listOf(it.left, it.top, it.right, it.bottom) }
        assertEquals(listOf(listOf(0f, 272f, 1_000f, 400f), listOf(0f, 800f, 1_000f, 928f)), bands)
        assertTrue(com.lavacrafter.notes.ink.pdf.PdfMotionPolicy.settledAdjacentBands(viewport, PdfViewportMotionState.SETTLED, false, 128f).isEmpty())
        PdfViewportMotionState.entries.filter { it != PdfViewportMotionState.SETTLED }.forEach { state ->
            assertTrue(com.lavacrafter.notes.ink.pdf.PdfMotionPolicy.settledAdjacentBands(viewport, state, true, 128f).isEmpty())
        }
    }

    /** P7-G (Phase 7 §17.36): a fling toward the next page plans its entering band before it is visible. */
    @Test
    fun movingTowardTheNextPagePlansItsEnteringBandAsGuardHigh() = assertEnteringBandIsGuardHigh(
        com.lavacrafter.notes.ink.pdf.PdfViewportMotionSnapshot.Settled.copy(
            state = PdfViewportMotionState.FAR_OR_FAST_MOVE, highRequiredWhileMoving = true))

    /** P7-H (Phase 7 §17.53): a slow pan reaches the next page with its first row already requested. */
    @Test
    fun aSmallMoveTowardTheNextPagePlansItsEnteringBandAsGuardHigh() = assertEnteringBandIsGuardHigh(
        com.lavacrafter.notes.ink.pdf.PdfViewportMotionSnapshot.Settled.copy(state = PdfViewportMotionState.SMALL_MOVE))

    private fun assertEnteringBandIsGuardHigh(motion: com.lavacrafter.notes.ink.pdf.PdfViewportMotionSnapshot) {
        val context = RuntimeEnvironment.getApplication()
        val root = File(context.cacheDir, "pdf-lookahead").apply { deleteRecursively(); mkdirs() }
        val store = NoteContentFileStore(context, root)
        File(store.noteDir(7L), "pdf/source.pdf").apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(1, 2, 3)) }
        val rastered = java.util.Collections.synchronizedList(mutableListOf<PdfRasterRequest>())
        val coordinator = PdfRenderCoordinator(
            rasterizer = object : PdfRasterizer {
                override fun rasterize(request: PdfRasterRequest, isCanceled: () -> Boolean): PdfBackendRenderResult {
                    rastered += request
                    return PdfBackendRenderResult.Success(Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888))
                }
            },
            highCacheBytes = 32L * 1024L * 1024L,
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
        val renderer = PageBackgroundRenderer(context) { _, _ -> coordinator }
        val pages = (0..1).map { index ->
            PageContentData(pageIndex = index, type = PageContentType.PDF, sourcePath = "pdf/source.pdf",
                sourcePageIndex = index, sourcePageWidth = 612f, sourcePageHeight = 792f)
        }
        val layout = com.lavacrafter.notes.model.PageLayout.build(pageContents = pages,
            defaultPageWidthPx = 612f, defaultPageHeightPx = 792f, pageGapPx = 0f)
        val moving = InkHistoryRenderState(
            drawingData = null, hiddenStrokeIds = emptySet(),
            canvasConfig = com.lavacrafter.notes.model.CanvasConfig(), canvasDimensions = Size(612, 400),
            pageLayout = layout, pageGapPx = 0f,
            viewportTransform = com.lavacrafter.notes.model.CanvasViewportTransform(1f, 0f, -380f),
            renderScaleBucket = 1f, viewportRect = RectF(0f, 380f, 612f, 780f), stableRenderScale = 1f,
            rasterTargetScale = 1f, contentRevision = 1L, noteId = 7L, activeBranchId = "main",
            noteContentFileStore = store, pageBackgroundRenderer = renderer,
            scrollDirection = ScrollDirection.Down,
            pdfMotion = motion,
        )
        val nextPage = PdfPageIdentity(7L, "pdf/source.pdf", 1)
        fun nextPageHigh() = rastered.count { it.key.identity == nextPage }
        fun settle(): Boolean {
            val deadline = System.currentTimeMillis() + 2_000L
            while (System.currentTimeMillis() < deadline) {
                if (nextPageHigh() > 0) return true
                Thread.sleep(10L)
            }
            return false
        }
        try {
            renderer.scheduleViewport(moving)
            assertTrue("page 1 is not visible", coordinator.visibleHighKeys(nextPage).isEmpty())
            assertTrue("its entering band is rastered as guard HIGH", settle())
            assertTrue("only fixed tiles for the band", rastered.filter { it.key.identity == nextPage }.all {
                it.widthPx <= it.key.fixedTileEdgePx })
        } finally {
            renderer.close()
            root.deleteRecursively()
        }
    }

    /**
     * Phase 9 stage C: a settled view rasters fixed HIGH tiles only; no whole-page raster for it or its neighbours.
     * Record §12.36: the neighbours get one bounded row of guard tiles at their facing edge, and only when
     * speculative work is allowed.
     */
    @Test
    fun settledScheduleRastersOnlyFixedTilesAndOneFacingRowOfEachNeighbour() {
        fun rastered(speculative: Boolean = true): List<PdfRasterRequest> {
            val context = RuntimeEnvironment.getApplication()
            val root = File(context.cacheDir, "pdf-settled-tiles").apply { deleteRecursively(); mkdirs() }
            val store = NoteContentFileStore(context, root)
            File(store.noteDir(7L), "pdf/source.pdf").apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(1, 2, 3)) }
            val rastered = java.util.Collections.synchronizedList(mutableListOf<PdfRasterRequest>())
            val coordinator = PdfRenderCoordinator(
                rasterizer = object : PdfRasterizer {
                    override fun rasterize(request: PdfRasterRequest, isCanceled: () -> Boolean): PdfBackendRenderResult {
                        rastered += request
                        return PdfBackendRenderResult.Success(Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888))
                    }
                },
                highCacheBytes = 32L * 1024L * 1024L,
                scope = CoroutineScope(Dispatchers.Unconfined),
            )
            val renderer = PageBackgroundRenderer(context) { _, _ -> coordinator }
            val pages = (0..2).map { index ->
                PageContentData(pageIndex = index, type = PageContentType.PDF, sourcePath = "pdf/source.pdf",
                    sourcePageIndex = index, sourcePageWidth = 612f, sourcePageHeight = 792f)
            }
            val layout = com.lavacrafter.notes.model.PageLayout.build(pageContents = pages,
                defaultPageWidthPx = 612f, defaultPageHeightPx = 792f, pageGapPx = 0f)
            // Settled on page 1; before Phase 9 the settled plan also owed adjacent-page BASE for pages 0 and 2.
            val settled = InkHistoryRenderState(
                drawingData = null, hiddenStrokeIds = emptySet(),
                canvasConfig = com.lavacrafter.notes.model.CanvasConfig(), canvasDimensions = Size(612, 400),
                pageLayout = layout, pageGapPx = 0f,
                viewportTransform = com.lavacrafter.notes.model.CanvasViewportTransform(1f, 0f, -800f),
                renderScaleBucket = 1f, viewportRect = RectF(0f, 800f, 612f, 1200f), stableRenderScale = 1f,
                rasterTargetScale = 1f, contentRevision = 1L, noteId = 7L, activeBranchId = "main",
                noteContentFileStore = store, pageBackgroundRenderer = renderer,
                prefetchEnvironment = com.lavacrafter.notes.ink.HistoryPrefetchEnvironment(powerSaveMode = !speculative),
            )
            try {
                renderer.scheduleViewport(settled)
                val deadline = System.currentTimeMillis() + 2_000L
                while (System.currentTimeMillis() < deadline && coordinator.snapshot().let { it.queuedCount > 0 || it.renderingKey != null }) {
                    Thread.sleep(10L)
                }
                return rastered.toList()
            } finally {
                renderer.close()
                root.deleteRecursively()
            }
        }
        val requests = rastered()
        assertTrue("every raster is one fixed tile: $requests", requests.isNotEmpty() && requests.all {
            val key = it.key
            it.widthPx <= key.fixedTileEdgePx && it.heightPx <= key.fixedTileEdgePx })
        assertTrue("visible HIGH is rastered", requests.any { it.key.identity.pageIndex == 1 })
        fun keys(page: Int) = requests.map { it.key }
            .filter { it.identity.pageIndex == page }
        assertTrue("the page above gets guard tiles at its facing edge", keys(0).isNotEmpty())
        // The band below reaches one tile edge past the viewport bottom (1200 + edge), and page 2 starts at 1584.
        val below = keys(2)
        assertTrue("the page below gets only its top row: $below", below.isNotEmpty() && below.all { it.tileY == 0 })
        assertTrue("no neighbour tiles without speculative work",
            rastered(speculative = false).none { it.key.identity.pageIndex != 1 })
    }

    @Test
    fun subTileViewportSamplesDoNotChangePdfRasterWork() {
        val source = File("/notes/7/pdf/document.pdf")
        val revision = PdfSourceRevision(source.absolutePath, 1_024L, 200L)
        val request = PdfRasterRequest.highTile(
            com.lavacrafter.notes.ink.pdf.PdfHighTileKey(PdfPageIdentity(7L, "pdf/document.pdf", 3), revision,
                PdfScaleBucketId(2_000), 0, 0),
            source,
            com.lavacrafter.notes.ink.pdf.PdfPageTileRect(0f, 0f, 1_000f, 1_400f),
        )
        val signature = PageBackgroundRenderer.PdfDemandSignature(
            viewportId = 8L,
            viewportGeneration = 12L,
            motionState = PdfViewportMotionState.SETTLED,
            selectedBucket = PdfScaleBucketId(2_000),
            visibleHigh = listOf(request),
            guardHigh = emptyList(),
            visiblePages = setOf(com.lavacrafter.notes.ink.pdf.PdfVisiblePage(PdfPageIdentity(7L, "pdf/document.pdf", 3), revision)),
        )

        assertTrue(signature.sameRasterWorkAs(signature.copy(viewportGeneration = 13L)))
        assertFalse(signature.sameRasterWorkAs(signature.copy(viewportId = 9L)))
        assertFalse(signature.sameRasterWorkAs(signature.copy(selectedBucket = PdfScaleBucketId(1_600))))
        assertFalse(signature.sameRasterWorkAs(signature.copy(visibleHigh = emptyList())))
        // Which pages are on screen is part of the demand even when they request nothing (writing, far scrollbar).
        assertFalse(signature.sameRasterWorkAs(signature.copy(visiblePages = emptySet())))
    }

    @Test
    fun pressureOverridePersistsAcrossOrdinarySchedulesAtSameNormalBucket() {
        val requiredScale = 2.1f
        val normalBucket = PdfScaleBucketPolicy.select(requiredScale)
        val lowerBucket = lowerBucket(normalBucket)
        val stableBucket = PdfStableScaleBucket()
        assertEquals(normalBucket, stableBucket.selectForScheduling(requiredScale, holdStableBucket = false))

        val pressureBucket: PdfScaleBucketId? = lowerBucket

        assertEquals(
            lowerBucket,
            stableBucket.selectForScheduling(
                requiredPhysicalScale = requiredScale,
                holdStableBucket = false,
                pressureBucket = pressureBucket,
            ),
        )
        // Convergence does not change the fallback; later ordinary schedules retain it.
        assertEquals(
            lowerBucket,
            pdfPressureOverrideForNormalBucket(pressureBucket, normalBucket, normalBucket),
        )
    }

    @Test
    fun pressureOverrideClearsWhenNormalBucketChanges() {
        val requiredScale = 2.1f
        val normalBucket = PdfScaleBucketPolicy.select(requiredScale)
        val lowerBucket = lowerBucket(normalBucket)
        val newNormalBucket = PdfScaleBucketPolicy.DEFAULT_BUCKETS.first { it > normalBucket }

        assertNull(pdfPressureOverrideForNormalBucket(lowerBucket, normalBucket, newNormalBucket))
        assertEquals(newNormalBucket, PdfStableScaleBucket().selectForScheduling(
            requiredPhysicalScale = newNormalBucket.rasterScale,
            holdStableBucket = false,
        ))
    }

    @Test
    fun secondPressureAtSameOriginLowersFallbackWithoutChangingOrigin() {
        val origin = PdfScaleBucketId(4_760)
        val firstFallback = PdfScaleBucketId(3_810)
        val secondFallback = PdfScaleBucketId(3_050)

        assertEquals(
            origin,
            pdfPressureOriginBucketForReplan(firstFallback, origin, secondFallback),
        )
        assertEquals(
            secondFallback,
            pdfPressureOverrideForNormalBucket(secondFallback, origin, origin),
        )
    }

    @Test
    fun zoomUnsettledDoesNotPrematurelyClearPressureOrigin() {
        val stableBucket = PdfStableScaleBucket()
        val origin = PdfScaleBucketId(4_760)
        val fallback = PdfScaleBucketId(3_810)
        assertEquals(origin, stableBucket.selectForScheduling(origin.rasterScale, holdStableBucket = false))

        val normalBucket = stableBucket.selectForScheduling(
            requiredPhysicalScale = PdfScaleBucketId(6_750).rasterScale,
            holdStableBucket = true,
        )
        assertEquals(origin, normalBucket)
        assertEquals(fallback, pdfPressureOverrideForNormalBucket(fallback, origin, normalBucket))
    }

    @Test
    fun measurementRecordsWhyAVisiblePdfPageDrewNothingBeforeItsPlanIsPublished() {
        val context = RuntimeEnvironment.getApplication()
        val root = File(context.cacheDir, "pdf-page-outcome").apply { deleteRecursively(); mkdirs() }
        val store = NoteContentFileStore(context, root)
        File(store.noteDir(7L), "pdf/source.pdf").apply { parentFile?.mkdirs(); writeText("source") }
        val coordinator = PdfRenderCoordinator(rasterizer = object : PdfRasterizer {
            override fun rasterize(request: PdfRasterRequest, isCanceled: () -> Boolean): PdfBackendRenderResult =
                PdfBackendRenderResult.Success(Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888))
        }, highCacheBytes = 16L * 1024 * 1024,
            scope = CoroutineScope(Dispatchers.Unconfined))
        val renderer = PageBackgroundRenderer(context) { _, _ -> coordinator }
        val content = PageContentData(pageIndex = 0, type = PageContentType.PDF,
            sourcePath = "pdf/source.pdf", sourcePageWidth = 640f, sourcePageHeight = 100f).let {
            it.copy(background = it.background.copy(pdfSourceMetricsVersion = 1))
        }
        val layout = com.lavacrafter.notes.model.PageLayout.build(listOf(content), 640f, 100f, 0f)
        val state = InkHistoryRenderState(drawingData = null, hiddenStrokeIds = emptySet(),
            canvasConfig = com.lavacrafter.notes.model.CanvasConfig(), canvasDimensions = Size(640, 100),
            pageLayout = layout, pageGapPx = 0f,
            viewportTransform = com.lavacrafter.notes.model.CanvasViewportTransform(1f, 0f, 0f),
            renderScaleBucket = 1f, viewportRect = RectF(0f, 0f, 640f, 100f), stableRenderScale = 1f,
            rasterTargetScale = 1f, contentRevision = 1L, noteId = 7L, activeBranchId = "main",
            noteContentFileStore = store, pageBackgroundRenderer = renderer)
        fun outcomes(): List<Map<*, *>> {
            val collector = com.lavacrafter.notes.performance.LayerQualityCollector("pdf",
                com.lavacrafter.notes.performance.QualityRect(0.0, 0.0, 640.0, 100.0), 1.0).apply { required(listOf(viewport)) }
            val frame = Bitmap.createBitmap(640, 100, Bitmap.Config.ARGB_8888)
            try {
                renderer.renderPage(android.graphics.Canvas(frame), 0, layout.pageRect(layout.pageSpec(0)!!),
                    state.viewportRect, state.copy().also { it.qualityCollector = collector })
            } finally { frame.recycle() }
            @Suppress("UNCHECKED_CAST")
            return collector.finish().capacity["pageOutcomes"] as List<Map<*, *>>
        }
        try {
            val before = outcomes().single()
            assertEquals("no-plan", before["outcome"])
            assertFalse("no BASE field after Phase 9", before.containsKey("baseDrawn"))
            assertNull(before["planMatchesViewport"])

            renderer.scheduleViewport(state)
            val after = outcomes().single()
            assertEquals("drawn", after["outcome"])
            assertEquals(true, after["planMatchesViewport"])
        } finally { renderer.close(); root.deleteRecursively() }
    }

    /**
     * Issue #129: "duplicate page" gives two document pages the same PDF source page. Both are
     * visible together, so the scheduler sees the same raster key twice. That must be one
     * request (the pages share the raster), not a crash on the main thread.
     */
    @Test
    fun duplicatedPdfPagesShareOneRasterRequestInsteadOfCrashing() {
        val context = RuntimeEnvironment.getApplication()
        val root = File(context.cacheDir, "pdf-duplicate-page").apply { deleteRecursively(); mkdirs() }
        val store = NoteContentFileStore(context, root)
        File(store.noteDir(7L), "pdf/source.pdf").apply { parentFile?.mkdirs(); writeText("source") }
        val coordinator = PdfRenderCoordinator(rasterizer = object : PdfRasterizer {
            override fun rasterize(request: PdfRasterRequest, isCanceled: () -> Boolean): PdfBackendRenderResult =
                PdfBackendRenderResult.Success(Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888))
        }, highCacheBytes = 16L * 1024 * 1024,
            scope = CoroutineScope(Dispatchers.Unconfined))
        val renderer = PageBackgroundRenderer(context) { _, _ -> coordinator }
        val original = PageContentData(pageIndex = 0, type = PageContentType.PDF,
            sourcePath = "pdf/source.pdf", sourcePageIndex = 0, sourcePageWidth = 640f, sourcePageHeight = 100f).let {
            it.copy(background = it.background.copy(pdfSourceMetricsVersion = 1))
        }
        val duplicate = original.copy(pageId = original.pageId + 1, pageIndex = 1)
        val layout = com.lavacrafter.notes.model.PageLayout.build(listOf(original, duplicate), 640f, 100f, 0f)
        val state = InkHistoryRenderState(drawingData = null, hiddenStrokeIds = emptySet(),
            canvasConfig = com.lavacrafter.notes.model.CanvasConfig(), canvasDimensions = Size(640, 200),
            pageLayout = layout, pageGapPx = 0f,
            viewportTransform = com.lavacrafter.notes.model.CanvasViewportTransform(1f, 0f, 0f),
            renderScaleBucket = 1f, viewportRect = RectF(0f, 0f, 640f, 200f), stableRenderScale = 1f,
            rasterTargetScale = 1f, contentRevision = 1L, noteId = 7L, activeBranchId = "main",
            noteContentFileStore = store, pageBackgroundRenderer = renderer)
        try {
            renderer.scheduleViewport(state)

            val identity = PdfPageIdentity(7L, "pdf/source.pdf", 0)
            assertTrue("the shared source page still gets its raster demand",
                coordinator.visibleHighKeys(identity).isNotEmpty())
            // Both document pages must have a draw plan: each draws from the shared raster.
            val drawn = (0..1).map { index ->
                val collector = com.lavacrafter.notes.performance.LayerQualityCollector("pdf",
                    com.lavacrafter.notes.performance.QualityRect(0.0, 0.0, 640.0, 200.0), 1.0).apply { required(listOf(viewport)) }
                val frame = Bitmap.createBitmap(640, 200, Bitmap.Config.ARGB_8888)
                try {
                    renderer.renderPage(android.graphics.Canvas(frame), index, layout.pageRect(layout.pageSpec(index)!!),
                        state.viewportRect, state.copy().also { it.qualityCollector = collector })
                } finally { frame.recycle() }
                @Suppress("UNCHECKED_CAST")
                (collector.finish().capacity["pageOutcomes"] as List<Map<*, *>>).single()["outcome"]
            }
            assertEquals(listOf<Any?>("drawn", "drawn"), drawn)
        } finally { renderer.close(); root.deleteRecursively() }
    }

    private fun lowerBucket(bucket: PdfScaleBucketId): PdfScaleBucketId {
        return PdfScaleBucketPolicy.DEFAULT_BUCKETS
            .last { it < bucket }
    }
}
