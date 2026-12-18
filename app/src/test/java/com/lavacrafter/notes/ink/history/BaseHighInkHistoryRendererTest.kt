// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.Size
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.performance.LayerQuality
import com.lavacrafter.notes.performance.LayerQualityCollector
import com.lavacrafter.notes.performance.QualityRect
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
    fun closeDropsImmutableInkScenesEvenWhenTheRendererRemainsReachable() {
        val background = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val data = DrawingData().apply { strokes.add(testStroke(1)) }
        val renderer = BaseHighInkHistoryRenderer(4_000_000, 4_000_000,
            rasterizer = HistoryRasterizer { _, _ -> HistoryRasterResult.Success(null, emptySet()) })
        fun field(name: String): Any? = renderer.javaClass.getDeclaredField(name).run {
            isAccessible = true
            get(renderer)
        }
        val original = state(data, background)
        try {
            renderer.prepare(original)
            assertTrue(field("scene") != null)
            data.strokes.add(testStroke(2))
            val lateCompletion = renderer.prepareDemand(original.copy(contentRevision = data.contentRevision, sceneGeneration = 2))
            renderer.close()
            renderer.close() // Idempotent; Bitmap retirement remains coordinator-owned.
            lateCompletion?.invoke() // An already prepared tail cannot resurrect closed state.
            for (name in listOf("scene", "mutationSourceScene", "sourceMutationAnalysis", "demand",
                "preparedViewport", "preparedStableScale", "vectorRendererCache", "readyCallback")) {
                assertEquals("closed renderer retains $name", null, field(name))
            }
            assertTrue((field("preparedVectors") as Map<*, *>).isEmpty())
            assertTrue((field("provenMutationIdentities") as Set<*>).isEmpty())
            assertTrue((field("measuredBoundsByPage") as Map<*, *>).isEmpty())
            assertFalse(renderer.needsSynchronousContentPreparation(original))
            assertEquals(null, renderer.prepareDemand(original))
            renderer.prepare(original)
            assertEquals(null, field("scene"))
            val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            try {
                renderer.render(Canvas(bitmap), original) { error("closed renderer must never draw old Ink") }
                assertEquals(Color.TRANSPARENT, bitmap.getPixel(20, 20))
            } finally { bitmap.recycle() }
        } finally {
            renderer.close()
            background.close()
        }
    }

    @Test
    fun firstActuallyPresentedRepairTileShrinksCandidatesBeforeTheSecondTileIsReady() {
        val background = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val deleted = testStroke(1, RectF(0f, 0f, 600f, 100f))
        val survivors = listOf(testStroke(2, RectF(20f, 20f, 40f, 40f)),
            testStroke(3, RectF(550f, 20f, 570f, 40f)))
        val data = DrawingData().apply { strokes.addAll(listOf(deleted) + survivors) }
        val originalRevision = data.contentRevision
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        fun paint(canvas: Canvas, stroke: Stroke) = canvas.drawRect(checkNotNull(stroke.bounds), Paint().apply {
            color = if (stroke.id == 1) Color.RED else Color.argb(128, 0, 0, 255)
        })
        val rasterizer = HistoryRasterizer { request, canceled ->
            val key = request.key
            if (key is HistoryHighKey && key.pageIdentity.content.contentRevision != originalRevision) {
                if (key.tileX == 0) { firstStarted.countDown(); check(releaseFirst.await(10, TimeUnit.SECONDS)) }
                else { secondStarted.countDown(); check(releaseSecond.await(10, TimeUnit.SECONDS)) }
            }
            if (canceled()) HistoryRasterResult.StaleOrCanceled else {
                val bitmap = Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888)
                Canvas(bitmap).apply {
                    scale(request.renderScale, request.renderScale)
                    translate(-request.renderDocumentRect.left, -request.renderDocumentRect.top)
                    request.page.strokeSequence().forEach { paint(this, it.stroke) }
                }
                HistoryRasterResult.Success(bitmap, request.page.strokesById.keys)
            }
        }
        val probe = HistoryEditCostProbe()
        val renderer = BaseHighInkHistoryRenderer(4_000_000, 4_000_000, rasterizer = rasterizer, costProbe = probe)
        var current = state(data, background).copy(canvasDimensions = Size(600, 100),
            viewportRect = RectF(0f, 0f, 600f, 100f))
        val bitmap = Bitmap.createBitmap(600, 100, Bitmap.Config.ARGB_8888)
        fun frame(): HistoryEditCostProbe.Sample {
            bitmap.eraseColor(Color.TRANSPARENT)
            val canvas = Canvas(bitmap)
            renderer.render(canvas, current) { ink -> paint(canvas, data.strokes.first { it.inkStroke === ink }) }
            for (x in listOf(25, 555)) assertEquals(128, Color.alpha(bitmap.getPixel(x, 25)))
            assertEquals("deleted ink never reappears", Color.TRANSPARENT, bitmap.getPixel(100, 50))
            return checkNotNull(probe.latest())
        }
        try {
            renderer.prepare(current)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            data.strokes.remove(deleted)
            current = current.copy(contentRevision = data.contentRevision, sceneGeneration = 2,
                historyInvalidationScope = HistoryInvalidationScope.strokesRemoved(listOf(deleted)))
            renderer.prepare(current)
            assertTrue(firstStarted.await(2, TimeUnit.SECONDS))
            val before = frame()
            assertEquals(2, before.candidateCount)
            assertEquals(2, before.drawnStrokeCount)
            releaseFirst.countDown()
            assertTrue(secondStarted.await(2, TimeUnit.SECONDS))
            renderer.prepare(current) // Raster arrival alone is not a presentation acknowledgement.
            assertEquals(1, frame().drawnStrokeCount)
            renderer.prepare(current) // The first successful draw now releases its region plan.
            val partial = frame()
            assertEquals("only the right region still needs candidates", 1, partial.candidateCount)
            assertEquals(1, partial.drawnStrokeCount)
            assertTrue(partial.remainingRepairArea > 0 && partial.remainingRepairArea < before.remainingRepairArea)
            assertTrue("second HIGH is still in flight", renderer.hasPendingPrefetchWork())
            releaseSecond.countDown()
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            renderer.prepare(current)
            assertEquals(0, frame().drawnStrokeCount)
            renderer.prepare(current)
            assertEquals(0, frame().candidateCount)
        } finally {
            releaseFirst.countDown(); releaseSecond.countDown()
            renderer.close(); bitmap.recycle(); background.close()
        }
    }

    @Test
    fun oneFrameAcknowledgesEveryDrawnHighTileSoRemovalTransitionFinishes() {
        val background = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val deleted = testStroke(1, RectF(0f, 0f, 600f, 100f))
        val data = DrawingData().apply {
            strokes.addAll(listOf(deleted, testStroke(2, RectF(20f, 20f, 40f, 40f)),
                testStroke(3, RectF(550f, 20f, 570f, 40f))))
        }
        val renderer = BaseHighInkHistoryRenderer(4_000_000, 4_000_000, rasterizer = HistoryRasterizer { request, canceled ->
            if (canceled()) HistoryRasterResult.StaleOrCanceled else HistoryRasterResult.Success(
                Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888),
                request.page.strokesById.keys)
        })
        val coordinator = renderer.javaClass.getDeclaredField("coordinator").run {
            isAccessible = true
            get(renderer) as HistoryRenderCoordinator
        }
        var current = state(data, background).copy(canvasDimensions = Size(600, 100),
            viewportRect = RectF(0f, 0f, 600f, 100f))
        val bitmap = Bitmap.createBitmap(600, 100, Bitmap.Config.ARGB_8888)
        try {
            renderer.prepare(current)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            data.strokes.remove(deleted)
            current = current.copy(contentRevision = data.contentRevision, sceneGeneration = 2,
                historyInvalidationScope = HistoryInvalidationScope.strokesRemoved(listOf(deleted)))
            renderer.prepare(current)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            renderer.prepare(current)
            assertTrue("fixture must present several HIGH tiles in one page draw",
                coordinator.committedHighKeys().size >= 2)
            assertEquals(HistoryMutationKind.REMOVE, coordinator.highPresentation().mutationKind)
            // A single draw of all current tiles is the replacement proof. Acknowledging only the
            // first tile of the page leaves the transition (and its fallbacks) pinned forever.
            renderer.render(Canvas(bitmap), current) {}
            assertEquals(HistoryMutationKind.NONE, coordinator.highPresentation().mutationKind)
        } finally {
            renderer.close(); bitmap.recycle(); background.close()
        }
    }

    @Test
    fun regionalReuseAcrossBucketsComposesOnlyTheAppendedInkAgainstCurrentSceneReference() {
        val background = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val oldStroke = testStroke(42, RectF(0f, 0f, 640f, 100f))
        val appendedStroke = testStroke(43, RectF(200f, 0f, 500f, 100f))
        val data = DrawingData().apply { strokes.add(oldStroke) }
        val gate = CountDownLatch(1)
        val started = CountDownLatch(1)
        val renderer = BaseHighInkHistoryRenderer(16L * 1024 * 1024, 16L * 1024 * 1024,
            rasterizer = HistoryRasterizer { request, isCanceled ->
                if (request.page.strokes.any { it.stroke.id == 43 }) {
                    started.countDown()
                    check(gate.await(10, TimeUnit.SECONDS))
                }
                if (isCanceled()) HistoryRasterResult.StaleOrCanceled else {
                    val bitmap = Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.argb(128, 255, 0, 0))
                    if (request.page.strokes.any { it.stroke.id == 43 }) {
                        Canvas(bitmap).apply {
                            scale(request.renderScale, request.renderScale)
                            translate(-request.renderDocumentRect.left, -request.renderDocumentRect.top)
                            drawRect(200f, 0f, 500f, 100f, Paint().apply { color = Color.argb(96, 0, 0, 255) })
                        }
                    }
                    HistoryRasterResult.Success(bitmap, request.page.strokes.mapTo(linkedSetOf()) { it.stroke.id })
                }
            })
        val first = state(data, background).copy(canvasDimensions = Size(640, 100),
            viewportRect = RectF(0f, 0f, 640f, 100f), rasterTargetScale = 1.25f, stableRenderScale = 1.25f)
        val frame = Bitmap.createBitmap(640, 100, Bitmap.Config.ARGB_8888)
        val reference = Bitmap.createBitmap(640, 100, Bitmap.Config.ARGB_8888)
        try {
            renderer.prepare(first)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            val low = first.copy(rasterTargetScale = 1f, stableRenderScale = 1f)
            renderer.prepare(low)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            data.strokes.add(appendedStroke)
            val current = low.copy(contentRevision = data.contentRevision, sceneGeneration = 2L,
                historyInvalidationScope = HistoryInvalidationScope.handoffStrokeAdded(appendedStroke))
            renderer.prepare(current)
            assertTrue(started.await(2, TimeUnit.SECONDS))
            val canvas = Canvas(frame)
            renderer.render(canvas, current) { ink ->
                assertTrue("only the appended stroke may be vector-composited", ink === appendedStroke.inkStroke)
                canvas.drawRect(200f, 0f, 500f, 100f, Paint().apply { color = Color.argb(96, 0, 0, 255) })
            }
            reference.eraseColor(Color.argb(128, 255, 0, 0))
            Canvas(reference).drawRect(200f, 0f, 500f, 100f, Paint().apply { color = Color.argb(96, 0, 0, 255) })
            for (y in 2 until 98) for (x in 2 until 638) {
                assertEquals("current append scene pixel=($x,$y)", reference.getPixel(x, y), frame.getPixel(x, y))
            }
            gate.countDown()
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            frame.eraseColor(Color.TRANSPARENT)
            renderer.render(Canvas(frame), current) { throw AssertionError("current raster must replace the append tail") }
            for (y in 2 until 98) for (x in 2 until 638) {
                assertEquals("completed append scene pixel=($x,$y)", reference.getPixel(x, y), frame.getPixel(x, y))
            }
        } finally { gate.countDown(); renderer.close(); frame.recycle(); reference.recycle(); background.close() }
    }

    @Test
    fun mixedAlphaPixelsUseClosestResidentCoverageAtOrAboveTargetAndRejectStaleContent() {
        val background = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val data = DrawingData().apply { strokes.add(testStroke(42, RectF(0f, 0f, 640f, 100f))) }
        var changed = false
        val requests = java.util.Collections.synchronizedList(mutableListOf<HistoryRasterRequest>())
        fun scene(canvas: Canvas) {
            val paint = Paint()
            paint.color = if (changed) Color.argb(128, 0, 255, 0) else Color.argb(128, 255, 0, 0)
            canvas.drawRect(0f, 0f, 384f, 100f, paint)
            paint.color = Color.argb(96, 0, 0, 255)
            canvas.drawRect(128f, 0f, 640f, 100f, paint)
        }
        val renderer = BaseHighInkHistoryRenderer(16L * 1024 * 1024, 16L * 1024 * 1024,
            rasterizer = HistoryRasterizer { request, _ ->
                requests += request
                val bitmap = Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888)
                if (request.renderScale < 1.25f && !changed) bitmap.eraseColor(Color.argb(128, 80, 80, 80))
                else {
                    val canvas = Canvas(bitmap)
                    canvas.scale(request.renderScale, request.renderScale)
                    canvas.translate(-request.renderDocumentRect.left, -request.renderDocumentRect.top)
                    scene(canvas)
                }
                HistoryRasterResult.Success(bitmap, setOf(42))
            })
        val first = state(data, background).copy(canvasDimensions = Size(640, 100),
            viewportRect = RectF(0f, 0f, 640f, 100f), stableRenderScale = 1.25f, rasterTargetScale = 1.25f)
        // Below 1.25x the target bucket meets the contract and owns the pixels; this
        // rasterizer paints those tiles flat gray, so any finer 1.25x pixel would show.
        fun assertTargetBucketDrawn(current: InkHistoryRenderState) {
            val scale = current.viewportTransform.safeScale
            val frame = Bitmap.createBitmap((640 * scale).toInt(), (100 * scale).toInt(), Bitmap.Config.ARGB_8888)
            try {
                renderer.render(Canvas(frame), current) { throw AssertionError("warm raster should cover the scene") }
                for (y in 2 until frame.height - 2) for (x in 2 until frame.width - 2) {
                    val pixel = frame.getPixel(x, y)
                    assertTrue("scale=$scale pixel=($x,$y) ${Integer.toHexString(pixel)}", Color.alpha(pixel) in 127..129 &&
                        listOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel)).all { it in 79..81 })
                }
            } finally { frame.recycle() }
        }
        fun assertCurrentScene(current: InkHistoryRenderState) {
            val scale = current.viewportTransform.safeScale
            val frame = Bitmap.createBitmap((640 * scale).toInt(), (100 * scale).toInt(), Bitmap.Config.ARGB_8888)
            val reference = Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888)
            val sceneReference = Bitmap.createBitmap(800, 125, Bitmap.Config.ARGB_8888)
            try {
                renderer.render(Canvas(frame), current) { throw AssertionError("warm raster should cover the scene") }
                // Reference the current scene independently as one 1.25x image; no tile planner,
                // cache identity or production draw helper participates in this reference.
                Canvas(sceneReference).apply { scale(1.25f, 1.25f); scene(this) }
                Canvas(reference).apply {
                    scale(scale, scale)
                    drawBitmap(sceneReference, null, RectF(0f, 0f, 640f, 100f), Paint(Paint.FILTER_BITMAP_FLAG))
                }
                // Includes both the 1.25x/1x grid seams and the mixed-alpha overlap.
                for (y in 2 until frame.height - 2) for (x in 2 until frame.width - 2) {
                    assertEquals("scale=$scale pixel=($x,$y)", reference.getPixel(x, y), frame.getPixel(x, y))
                }
            } finally { frame.recycle(); reference.recycle(); sceneReference.recycle() }
        }
        try {
            for (scale in listOf(1.25f, 1f, 0.75f, 0.9f, 1.25f)) {
                val current = first.copy(stableRenderScale = scale, rasterTargetScale = scale,
                    viewportTransform = CanvasViewportTransform(scale, 0f, 0f))
                renderer.prepare(current)
                assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
                if (scale >= 1.25f) assertCurrentScene(current) else assertTargetBucketDrawn(current)
            }
            assertEquals("released finer tiles stay resident; returning to them reuses the original grid", 2,
                requests.count { it.key is HistoryHighKey && it.renderScale == 1.25f })
            changed = true
            data.strokes.clear()
            data.strokes.add(testStroke(43, RectF(0f, 0f, 640f, 100f)))
            val replacement = first.copy(contentRevision = data.contentRevision,
                historyInvalidationScope = HistoryInvalidationScope.Full,
                viewportTransform = CanvasViewportTransform(1.25f, 0f, 0f))
            renderer.prepare(replacement)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            assertCurrentScene(replacement)
        } finally { renderer.close(); background.close() }
    }

    @Test
    fun terminalDemandPublishesBeforeDrawPreparationButFinishesProtectedVectorsBeforeDraw() {
        val gate = CountDownLatch(1)
        val background = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val allocator = RenderMemoryAllocator(capBytes = 1_048_576L)
        val data = DrawingData().apply { strokes.add(testStroke(42)) }
        val renderer = BaseHighInkHistoryRenderer(allocator.capBytes, allocator.capBytes,
            memoryAllocator = allocator, rasterizer = HistoryRasterizer { _, _ ->
                check(gate.await(10, TimeUnit.SECONDS))
                HistoryRasterResult.StaleOrCanceled
            })
        var consumed = 0
        val confirmations = mutableListOf<RenderedStrokeConfirmation>()
        val state = state(data, background).copy(
            onHistoryInvalidationConsumed = { consumed++ }, onRenderedStrokeIds = confirmations::add,
        )
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        try {
            val complete = requireNotNull(renderer.prepareDemand(state))
            assertTrue("actual demand must already be owned", renderer.measurementDemandRevision() > 0L)
            assertEquals("content handoff is not consumed until safe draw preparation", 0, consumed)
            assertTrue(confirmations.isEmpty())
            assertTrue(allocator.snapshot().grantedBytes <= allocator.capBytes)
            complete()
            assertEquals(1, consumed)
            assertTrue("demand publication alone cannot confirm a stroke", confirmations.isEmpty())
            renderer.render(Canvas(bitmap), state) { }
            assertTrue("cold vector handoff remains available after synchronous completion", confirmations.any { 42 in it.strokeIds })
        } finally { gate.countDown(); renderer.close(); bitmap.recycle(); background.close() }
    }

    @Test
    fun sdkFailureKeepsMatchedTimingButNeverConfirmsFailedVectorStroke() {
        val gate = CountDownLatch(1)
        val background = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val data = DrawingData().apply { strokes.add(testStroke(42)) }
        val probe = HistoryEditCostProbe()
        val renderer = BaseHighInkHistoryRenderer(1_000_000, 1_000_000, costProbe = probe,
            rasterizer = HistoryRasterizer { _, _ ->
                check(gate.await(10, TimeUnit.SECONDS))
                HistoryRasterResult.StaleOrCanceled
            })
        val confirmations = mutableListOf<RenderedStrokeConfirmation>()
        val state = state(data, background).copy(onRenderedStrokeIds = confirmations::add)
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        try {
            renderer.prepare(state)
            renderer.render(Canvas(bitmap), state) { throw IllegalStateException("test SDK failure") }
            val sample = requireNotNull(probe.latest())
            assertEquals(1, sample.sdkFailedStrokeCount)
            assertEquals(1, sample.sampledCandidateCount)
            assertEquals(1, sample.sdkTimedStrokeCount)
            assertTrue(sample.sampledIterationNanos >= sample.sampledSdkNanos)
            assertEquals(0, sample.drawnStrokeCount)
            assertTrue(confirmations.none { 42 in it.strokeIds })
        } finally { gate.countDown(); renderer.close(); bitmap.recycle(); background.close() }
    }

    @Test
    fun measuredContentBoundsRebuildOnlyReplacedChunksAndKeepTheExactUnion() {
        // An edit must not rebuild every stroke's measurement bounds, and the
        // per-chunk union must equal the page's union.
        val renderer = BaseHighInkHistoryRenderer(4_000_000, 4_000_000, rasterizer = ColorRasterizer(blockCall = null))
        val background = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val ink = (0 until 400).map { index ->
            val x = (index % 20) * 10f + 2f; val y = (index / 20) * 10f + 2f
            testStroke(1_000 + index, RectF(x, y, x + 2f, y + 2f))
        }
        val data = DrawingData().apply { strokes.addAll(ink) }
        val first = state(data, background).copy(canvasDimensions = Size(200, 200),
            viewportRect = RectF(0f, 0f, 200f, 200f))
        fun measure(state: InkHistoryRenderState): LayerQuality {
            val collector = LayerQualityCollector("ink", QualityRect(0.0, 0.0, 200.0, 200.0), 1.0)
            state.qualityCollector = collector
            val bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
            try { renderer.render(Canvas(bitmap), state) } finally { bitmap.recycle() }
            return collector.finish()
        }
        @Suppress("UNCHECKED_CAST")
        fun chunkRects(): List<Any?> {
            val byPage = renderer.javaClass.getDeclaredField("measuredBoundsByPage").apply { isAccessible = true }
                .get(renderer) as Map<Long, Any>
            val entry = byPage.values.single()
            return entry.javaClass.getDeclaredField("chunkRects").apply { isAccessible = true }.get(entry) as List<Any?>
        }
        try {
            renderer.prepare(first)
            val before = measure(first)
            assertTrue(before.requiredArea > 0.0)
            val chunksBefore = chunkRects()
            assertTrue("fixture spans several chunks", chunksBefore.size > 2)

            val erased = ink.last()
            data.strokes.remove(erased)
            val edited = first.copy(contentRevision = data.contentRevision, sceneGeneration = 2L,
                historyInvalidationScope = HistoryInvalidationScope.strokesRemoved(listOf(erased)))
            renderer.prepare(edited)
            val after = measure(edited)
            // The marks never overlap, so removing one of 400 removes exactly 1/400 of the union.
            assertEquals(before.requiredArea * 399.0 / 400.0, after.requiredArea, 1e-6)
            val chunksAfter = chunkRects()
            assertEquals(chunksBefore.size, chunksAfter.size)
            assertTrue("chunks the edit did not replace are reused, not rebuilt",
                chunksAfter.dropLast(1).indices.all { chunksAfter[it] === chunksBefore[it] })
            assertTrue("the replaced chunk is rebuilt", chunksAfter.last() !== chunksBefore.last())
        } finally {
            renderer.close(); background.close()
        }
    }

    @Test
    fun drawPathConfirmationPlanMissesAreCountedOnlyWhenPrepareDidNotBuildThePlan() {
        // The probe must tell a prepared draw from one that
        // rebuilds confirmation plans while drawing.
        val probe = HistoryEditCostProbe()
        val renderer = BaseHighInkHistoryRenderer(1_000_000, 1_000_000,
            rasterizer = ColorRasterizer(blockCall = null, renderedStrokeIds = setOf(42)), costProbe = probe)
        val background = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val data = DrawingData().apply { strokes.add(testStroke(42, RectF(610f, 10f, 630f, 30f))) }
        val first = state(data, background).copy(canvasDimensions = Size(2_000, 100),
            viewportRect = RectF(0f, 0f, 100f, 100f))
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        try {
            renderer.prepare(first)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            val settled = first.copy(viewportRect = RectF(600f, 0f, 700f, 100f),
                viewportTransform = CanvasViewportTransform(1f, -600f, 0f))
            renderer.prepare(settled)
            renderer.render(Canvas(bitmap), settled)
            renderer.render(Canvas(bitmap), settled)
            assertEquals("a repeated prepared frame reuses every plan", 0, probe.latest()!!.confirmationPlanDrawMissCount)

            val rendered = linkedSetOf<Int>()
            // A pan over the same tiles draws ahead of the event-driven plan on
            // most frames. The plans are not scoped to a viewport, so those frames reuse them.
            val panned = settled.copy(viewportRect = RectF(620f, 0f, 720f, 100f),
                viewportTransform = CanvasViewportTransform(1f, -620f, 0f),
                viewportInteraction = HistoryViewportInteraction.Pan, isInteracting = true,
                onRenderedStrokeIds = { rendered.addAll(it.strokeIds) })
            renderer.render(Canvas(bitmap), panned) // No prepare for this viewport.
            assertEquals("a pan over the same tiles reuses every plan", 0, probe.latest()!!.confirmationPlanDrawMissCount)
            // PR-9B review: a prepare for a viewport-only change keeps the plans it already built.
            val beforePrepare = renderer.confirmationPlansForTest()
            assertTrue(beforePrepare.isNotEmpty())
            renderer.prepare(panned)
            val afterPrepare = renderer.confirmationPlansForTest()
            assertTrue("a viewport-only prepare does not discard confirmation plans",
                beforePrepare.all { old -> afterPrepare.any { it === old } })
            assertEquals("the bitmap still confirms the stroke it shows", setOf(42), rendered)
            val pannedAway = settled.copy(viewportRect = RectF(640f, 0f, 740f, 100f),
                viewportTransform = CanvasViewportTransform(1f, -640f, 0f),
                viewportInteraction = HistoryViewportInteraction.Pan, isInteracting = true,
                onRenderedStrokeIds = { rendered.addAll(it.strokeIds) })
            rendered.clear()
            renderer.render(Canvas(bitmap), pannedAway)
            assertEquals("a stroke outside the viewport is not confirmed", emptySet<Int>(), rendered)

            val drawOnly = settled.copy(viewportRect = RectF(500f, 0f, 600f, 100f),
                viewportTransform = CanvasViewportTransform(1f, -500f, 0f),
                viewportInteraction = HistoryViewportInteraction.Pan, isInteracting = true)
            renderer.render(Canvas(bitmap), drawOnly) // No prepare for this viewport.
            assertTrue("a draw in an unprepared viewport rebuilds plans while drawing",
                probe.latest()!!.confirmationPlanDrawMissCount > 0)
        } finally {
            bitmap.recycle(); renderer.close(); background.close()
        }
    }

    @Test
    fun vectorCandidatePlansCoverOnlyVisiblePagesAcrossEditAndTransitionMoves() {
        // A plan rebuild per page in the document would make each edit and each transition-time viewport change
        // scale with document length.
        val probe = HistoryEditCostProbe()
        val renderer = BaseHighInkHistoryRenderer(1_000_000, 1_000_000, rasterizer = ColorRasterizer(blockCall = null),
            costProbe = probe)
        val background = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val pageInk = (0 until 3).map { index -> testStroke(50 + index).copy(pageId = index + 1L, pageIndex = index) }
        val data = DrawingData().apply { strokes.addAll(pageInk) }
        val pages = (1L..3L).mapIndexed { index, pageId ->
            PageSpec(index, pageId, index * 110f, index * 110f + 100f, 100f, 100f,
                PageContentData(pageId = pageId, pageIndex = index))
        }
        val first = state(data, background).copy(pageLayout = PageLayout(pages, 10f))
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        try {
            renderer.prepare(first)
            renderer.render(Canvas(bitmap), first) { }
            assertEquals("open plans the visible page only", 1, probe.latest()!!.planRebuildCount)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })

            val erased = pageInk.first()
            data.strokes.remove(erased)
            val edited = first.copy(contentRevision = data.contentRevision, sceneGeneration = 2L,
                historyInvalidationScope = HistoryInvalidationScope.strokesRemoved(listOf(erased)))
            assertTrue(renderer.needsSynchronousContentPreparation(edited))
            renderer.prepare(edited)
            renderer.render(Canvas(bitmap), edited) { }
            assertEquals("an edit plans the visible page only", 1, probe.latest()!!.planRebuildCount)

            val moved = edited.copy(viewportRect = RectF(0f, 220f, 100f, 320f),
                viewportTransform = CanvasViewportTransform(1f, 0f, -220f))
            renderer.prepare(moved)
            renderer.render(Canvas(bitmap), moved) { }
            assertEquals("a move plans the newly visible page only", 1, probe.latest()!!.planRebuildCount)
        } finally {
            bitmap.recycle(); renderer.close(); background.close()
        }
    }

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

    /**
     * A page demand can finish right after pen-up, while raster work is still deferred for writing. The visible
     * tiles then still carry the content from before the stroke.
     */
    @Test
    fun pageMaterializationRightAfterAStrokeKeepsTheHighTilesTheStrokeDidNotTouch() {
        // Room for the whole page at full scale: a lower bucket would cover it with one tile.
        val renderer = BaseHighInkHistoryRenderer(
            baseCacheBytes = 32L * 1024L * 1024L,
            highCacheBytes = 32L * 1024L * 1024L,
            rasterizer = ColorRasterizer(blockCall = null),
        )
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val firstInk = testStroke(42).copy(pageId = 1L)
        val secondInk = testStroke(43).copy(pageId = 2L, pageIndex = 1)
        val data = DrawingData().apply { strokes.addAll(listOf(firstInk, secondInk)) }
        val pages = (1L..2L).mapIndexed { index, pageId ->
            PageSpec(index, pageId, index * 1010f, index * 1010f + 1000f, 1000f, 1000f,
                PageContentData(pageId = pageId, pageIndex = index))
        }
        val first = state(data, backgroundRenderer).copy(
            pageLayout = PageLayout(pages, 10f), viewportRect = RectF(0f, 0f, 1000f, 1000f))
        fun pixel(state: InkHistoryRenderState, at: Int = 900): Int {
            val bitmap = Bitmap.createBitmap(1000, 1000, Bitmap.Config.ARGB_8888)
            return try {
                renderer.render(Canvas(bitmap), state) { }
                bitmap.getPixel(at, at)
            } finally {
                bitmap.recycle()
            }
        }
        try {
            renderer.prepare(first)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            assertTrue("settled page shows HIGH", Color.blue(pixel(first)) > 240)

            val written = testStroke(44).copy(pageId = 1L)
            synchronized(data.lock) { data.strokes.add(written) }
            val appended = first.copy(
                sceneGeneration = 2L, contentRevision = data.contentRevision, deferCacheMisses = true,
                historyInvalidationScope = HistoryInvalidationScope.handoffStrokeAdded(written))
            renderer.prepare(appended)
            assertTrue("the stroke keeps HIGH elsewhere", Color.blue(pixel(appended)) > 240)

            synchronized(data.lock) { data.strokes.replaceAll(listOf(firstInk, written, secondInk)) }
            val materialized = appended.copy(
                sceneGeneration = 3L, contentRevision = data.contentRevision,
                historyInvalidationScope = HistoryInvalidationScope.PageMaterialization)
            renderer.prepare(materialized)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            assertTrue("materialization keeps HIGH elsewhere", Color.blue(pixel(materialized)) > 240)
            // The tile under the stroke lacks it, so the old one must not come back as current content.
            assertFalse("the written tile is not current", Color.blue(pixel(materialized, at = 20)) > 240)
        } finally {
            renderer.close()
            backgroundRenderer.close()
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
    fun removalNeverLetsLowDensityBaseTakeOverDirtyPixels() {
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

            assertEquals(Color.TRANSPARENT, frame.getPixel(20, 20))
            assertTrue(Color.blue(frame.getPixel(50, 50)) > 240)
            frame.recycle()
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            renderer.close()
            backgroundRenderer.close()
        }
    }

    @Test
    fun fineCrossTileRepairRemainsPixelSharpThroughBaseCompletionAndMixedEdits() {
        val background = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val deleted = testStroke(41, RectF(10f, 10f, 580f, 80f))
        val lines = testStroke(42, RectF(20f, 40f, 580f, 70f))
        val overlap = testStroke(43, RectF(250f, 40f, 560f, 70f))
        val added = testStroke(44, RectF(120f, 40f, 300f, 70f))
        val data = DrawingData().apply { strokes.addAll(listOf(deleted, lines, overlap)) }
        val initialRevision = data.contentRevision
        val highStarted = CountDownLatch(1)
        val releaseHigh = CountDownLatch(1)
        fun paint(canvas: Canvas, id: Int) {
            val p = Paint().apply { color = when (id) {
                41 -> Color.RED
                42 -> Color.argb(128, 0, 255, 0)
                43 -> Color.argb(128, 0, 0, 255)
                else -> Color.argb(128, 255, 0, 255)
            } }
            if (id == 41) canvas.drawRect(10f, 15f, 580f, 16f, p)
            else {
                val range = when (id) { 42 -> 20 until 580; 43 -> 250 until 560; else -> 120 until 300 }
                for (x in range step 2) canvas.drawRect(x.toFloat(), 40f, x + 1f, 70f, p)
            }
        }
        val rasterizer = object : HistoryRasterizer {
            override fun rasterize(request: HistoryRasterRequest, isCanceled: () -> Boolean): HistoryRasterResult {
                if (request.key is HistoryHighKey && request.page.identity.content.contentRevision > initialRevision) {
                    highStarted.countDown()
                    check(releaseHigh.await(10, TimeUnit.SECONDS))
                }
                if (isCanceled()) return HistoryRasterResult.StaleOrCanceled
                val bitmap = Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                canvas.scale(request.renderScale, request.renderScale)
                canvas.translate(-request.renderDocumentRect.left, -request.renderDocumentRect.top)
                request.page.strokeSequence().forEach { paint(canvas, it.stroke.id) }
                return HistoryRasterResult.Success(bitmap, request.page.strokesById.keys)
            }
        }
        val probe = HistoryEditCostProbe()
        val renderer = BaseHighInkHistoryRenderer(4_000_000, 4_000_000, rasterizer = rasterizer, costProbe = probe)
        var current = state(data, background).copy(canvasDimensions = Size(600, 100), viewportRect = RectF(0f, 0f, 600f, 100f))
        val confirmations = mutableListOf<RenderedStrokeConfirmation>()
        current = current.copy(onRenderedStrokeIds = confirmations::add)
        fun verifyFrame() {
            val frame = Bitmap.createBitmap(600, 100, Bitmap.Config.ARGB_8888)
            val expected = Bitmap.createBitmap(600, 100, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(frame)
                renderer.render(canvas, current) { ink ->
                    val stroke = data.strokes.first { it.inkStroke === ink }
                    paint(canvas, stroke.id)
                }
                val expectedCanvas = Canvas(expected)
                data.strokes.forEach { paint(expectedCanvas, it.id) }
                for (x in 20 until 580) {
                    assertEquals("fine/alpha x=$x", expected.getPixel(x, 50), frame.getPixel(x, 50))
                }
                assertEquals("deleted path must not resurrect", Color.TRANSPARENT, frame.getPixel(100, 15))
            } finally { frame.recycle(); expected.recycle() }
        }
        fun edit(scope: HistoryInvalidationScope) {
            current = current.copy(contentRevision = data.contentRevision, sceneGeneration = current.sceneGeneration + 1,
                historyInvalidationScope = scope)
            renderer.prepare(current)
            verifyFrame()
        }
        try {
            renderer.prepare(current)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            data.strokes.remove(deleted)
            current = current.copy(contentRevision = data.contentRevision, sceneGeneration = 2,
                historyInvalidationScope = HistoryInvalidationScope.strokesRemoved(listOf(deleted)))
            renderer.prepare(current)
            assertTrue(highStarted.await(2, TimeUnit.SECONDS)) // Current BASE completed first.
            verifyFrame()
            assertEquals(2, probe.latest()!!.drawnStrokeCount)
            assertEquals("matrix shared by page coordinate space", 1, probe.latest()!!.matrixBuildCount)
            assertTrue(probe.latest()!!.planRebuildCount > 0)
            verifyFrame()
            assertEquals("unchanged repeated frame reuses candidate plan", 0, probe.latest()!!.planRebuildCount)
            val ahead = current.copy(viewportRect = RectF(500f, 0f, 600f, 100f),
                viewportTransform = CanvasViewportTransform(1f, -500f, 0f))
            assertTrue("Edit repair must refresh viewport-scoped candidates before draw",
                renderer.needsSynchronousContentPreparation(ahead))
            renderer.prepare(ahead)
            val aheadFrame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(aheadFrame)
                renderer.render(canvas, ahead) { ink -> paint(canvas, data.strokes.first { it.inkStroke === ink }.id) }
                assertEquals(192, Color.alpha(aheadFrame.getPixel(10, 50)))
                assertEquals(Color.TRANSPARENT, aheadFrame.getPixel(11, 50))
            } finally { aheadFrame.recycle() }
            renderer.prepare(current)
            data.strokes.remove(overlap)
            edit(HistoryInvalidationScope.strokesRemoved(listOf(overlap)))
            data.strokes.add(added)
            edit(HistoryInvalidationScope.handoffStrokeAdded(added))
            assertTrue(confirmations.any { 44 in it.strokeIds })
            data.strokes.remove(added)
            confirmations.clear()
            edit(HistoryInvalidationScope.strokesRemoved(listOf(added)))
            assertTrue(confirmations.none { 44 in it.strokeIds })
            data.strokes.add(overlap) // Undo deletion then redo, without waiting for HIGH.
            edit(HistoryInvalidationScope.strokesAdded(listOf(overlap)))
            data.strokes.remove(overlap)
            edit(HistoryInvalidationScope.strokesRemoved(listOf(overlap)))
            releaseHigh.countDown()
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            renderer.prepare(current)
            verifyFrame()
            assertEquals("clear replacements remove all vector work", 0, probe.latest()!!.drawnStrokeCount)
        } finally { releaseHigh.countDown(); renderer.close(); background.close() }
    }

    @Test
    fun distantContinuousDeletesKeepSparseRepairAndDoNotRedrawMiddleInk() {
        val background = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val left = testStroke(1, RectF(10f, 10f, 40f, 30f))
        val right = testStroke(2, RectF(540f, 10f, 570f, 30f))
        val survivors = listOf(testStroke(3, RectF(20f, 20f, 50f, 50f)),
            testStroke(4, RectF(280f, 20f, 300f, 50f)), testStroke(5, RectF(530f, 20f, 560f, 50f)))
        val data = DrawingData().apply { strokes.addAll(listOf(left, right) + survivors) }
        val initialRevision = data.contentRevision
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        fun paint(canvas: Canvas, stroke: Stroke) = canvas.drawRect(checkNotNull(stroke.bounds), Paint().apply {
            color = if (stroke.id <= 2) Color.RED else Color.argb(128, 0, 0, 255)
        })
        val rasterizer = HistoryRasterizer { request, canceled ->
            if (request.key is HistoryHighKey && request.page.identity.content.contentRevision > initialRevision) {
                started.countDown(); check(release.await(10, TimeUnit.SECONDS))
            }
            if (canceled()) HistoryRasterResult.StaleOrCanceled else {
                val bitmap = Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                canvas.scale(request.renderScale, request.renderScale)
                canvas.translate(-request.renderDocumentRect.left, -request.renderDocumentRect.top)
                request.page.strokeSequence().forEach { paint(canvas, it.stroke) }
                HistoryRasterResult.Success(bitmap, request.page.strokesById.keys)
            }
        }
        val probe = HistoryEditCostProbe()
        val renderer = BaseHighInkHistoryRenderer(4_000_000, 4_000_000, rasterizer = rasterizer, costProbe = probe)
        var current = state(data, background).copy(canvasDimensions = Size(600, 100), viewportRect = RectF(0f, 0f, 600f, 100f))
        try {
            renderer.prepare(current)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            for (deleted in listOf(left, right)) {
                data.strokes.remove(deleted)
                current = current.copy(contentRevision = data.contentRevision, sceneGeneration = current.sceneGeneration + 1,
                    historyInvalidationScope = HistoryInvalidationScope.strokesRemoved(listOf(deleted)))
                renderer.prepare(current)
                assertTrue(started.await(2, TimeUnit.SECONDS))
            }
            val bitmap = Bitmap.createBitmap(600, 100, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bitmap)
                renderer.render(canvas, current) { ink -> paint(canvas, data.strokes.first { it.inkStroke === ink }) }
                assertEquals(2, probe.latest()!!.dirtyRegionCount)
                assertEquals("middle survivor must remain on safe HIGH, not vector repair", 2, probe.latest()!!.candidateCount)
                assertEquals(2, probe.latest()!!.drawnStrokeCount)
                for (x in listOf(25, 290, 550)) for (y in listOf(25, 40)) {
                    assertEquals(128, Color.alpha(bitmap.getPixel(x, y)))
                    assertTrue(Color.blue(bitmap.getPixel(x, y)) > 240)
                }
                for (x in listOf(15, 565)) assertEquals(Color.TRANSPARENT, bitmap.getPixel(x, 15))
            } finally { bitmap.recycle() }
        } finally { release.countDown(); renderer.close(); background.close() }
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
    fun sharedRasterTargetDrivesHistoryHighDemandAboveStableScale() {
        val requests = java.util.Collections.synchronizedList(mutableListOf<HistoryRasterRequest>())
        val rasterizer = HistoryRasterizer { request, canceled ->
            requests += request
            if (canceled()) HistoryRasterResult.StaleOrCanceled else {
                val bitmap = Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888)
                HistoryRasterResult.Success(bitmap, emptySet())
            }
        }
        // A padded 512px tile alone exceeds the generic 1MiB fixture's local cap. This case
        // checks a feasible physical 100px viewport; separate tests retain capacity rejection.
        val renderer = BaseHighInkHistoryRenderer(baseCacheBytes = 1024L * 1024L,
            highCacheBytes = 8L * 1024L * 1024L, rasterizer = rasterizer)
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val state = state(DrawingData(), backgroundRenderer).copy(
            stableRenderScale = 1f,
            viewportTransform = CanvasViewportTransform(10f, 0f, 0f),
            viewportRect = RectF(0f, 0f, 10f, 10f),
            rasterTargetScale = 10f,
        )
        try {
            renderer.prepare(state)
            assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
            val high = requests.filter { it.key is HistoryHighKey }
            assertTrue("must raster visible HIGH at shared 10x demand; requests=$requests", high.isNotEmpty())
            assertTrue("actual HIGH scales: ${high.map { it.renderScale }}", high.all { it.renderScale == 10f })
            assertEquals("no duplicate density demand", high.map { it.key }.distinct().size, high.size)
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
            val confirmations = mutableListOf<RenderedStrokeConfirmation>()
            val adjacent = first.copy(
                viewportRect = RectF(600f, 0f, 700f, 100f),
                viewportTransform = CanvasViewportTransform(1f, -600f, 0f),
                viewportInteraction = HistoryViewportInteraction.Pan,
                isInteracting = true,
                onHistoryTileFrameDiagnostics = { diagnostics = it },
                onRenderedStrokeIds = confirmations::add,
            )
            // No prepare(adjacent): the presentation index still names the previous viewport.
            val highFrame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            renderer.render(Canvas(highFrame), adjacent)
            assertEquals(128, Color.alpha(highFrame.getPixel(50, 50)))
            assertTrue(Color.blue(highFrame.getPixel(50, 50)) > 240)
            assertEquals("BASE+HIGH", diagnostics?.presentationMode)
            assertEquals(0, diagnostics?.visibleExactMissTileCount)
            assertTrue(requireNotNull(diagnostics).visibleInkTileCount > 0)
            assertTrue("draw-only navigation must confirm ink in the actual, not prepared viewport",
                confirmations.any { 42 in it.strokeIds })
            highFrame.recycle()
            assertEquals(3, rasterizer.callCount.get())

            val cold = adjacent.copy(
                viewportRect = RectF(1_600f, 0f, 1_700f, 100f),
                viewportTransform = CanvasViewportTransform(1f, -1_600f, 0f),
            )
            val baseFrame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            confirmations.clear()
            renderer.render(Canvas(baseFrame), cold)
            assertEquals(128, Color.alpha(baseFrame.getPixel(50, 50)))
            assertTrue(Color.red(baseFrame.getPixel(50, 50)) > 240)
            assertTrue(requireNotNull(diagnostics).visibleExactMissTileCount > 0)
            assertTrue("offscreen bitmap IDs must not complete handoff", confirmations.none { 42 in it.strokeIds })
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
            // Demand/scale changes must not discard content-valid resident higher density.
            assertTrue(Color.blue(scaleFrame.getPixel(50, 50)) > 240)
            scaleFrame.recycle()

            val zoomFrame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            renderer.render(Canvas(zoomFrame), adjacent.copy(
                viewportInteraction = HistoryViewportInteraction.Zoom,
                viewportScaleUnsettled = true,
            ))
            assertEquals(128, Color.alpha(zoomFrame.getPixel(50, 50)))
            assertTrue(Color.blue(zoomFrame.getPixel(50, 50)) > 240)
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
    fun nonTailSafeAdditionUsesMutuallyExclusiveRegionalRepair() {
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
            val canvas = Canvas(frame)
            var draws = 0
            renderer.render(canvas, appended) {
                draws++
                canvas.drawRect(0f, 0f, 100f, 100f, Paint().apply { color = Color.argb(128, 0, 255, 0) })
            }

            assertEquals(1, draws)
            assertEquals(1, diagnostics?.continuityBasePageCount)
            assertEquals(128, Color.alpha(frame.getPixel(20, 20)))
            assertTrue(Color.green(frame.getPixel(20, 20)) > 240)
            assertTrue(Color.blue(frame.getPixel(50, 50)) > 240)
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

    /**
     * A stroke written after a zoom-out must stay visible while the next
     * stroke is written. On device, strokes written since a finer, older HIGH tile was rasterized
     * vanished in that tile's area during every later stroke.
     */
    @Test
    fun strokesWrittenAfterZoomOutStayVisibleWhileWritingTheNextStroke() {
        val failures = mutableListOf<String>()
        listOf("settled", "oneFrame", "noFrame", "rasterPending").forEach { bSettle ->
            listOf(true, false).forEach { zoomOut ->
                runCatching { writeAfterZoomOut(bSettle, zoomOut) }.onFailure { failures += "B=$bSettle zoomOut=$zoomOut: ${it.message}" }
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    private fun writeAfterZoomOut(bSettle: String, zoomOut: Boolean) {
        val background = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val strokeA = testStroke(42, RectF(20f, 20f, 60f, 60f))
        val strokeB = testStroke(43, RectF(300f, 40f, 340f, 60f))
        val strokeC = testStroke(44, RectF(500f, 40f, 540f, 60f))
        val rects = mapOf(strokeA.inkStroke to strokeA.bounds, strokeB.inkStroke to strokeB.bounds,
            strokeC.inkStroke to strokeC.bounds)
        val data = DrawingData().apply { strokes.add(strokeA) }
        val black = Paint().apply { color = Color.BLACK }
        val gate = CountDownLatch(1)
        val renderer = BaseHighInkHistoryRenderer(16L * 1024 * 1024, 16L * 1024 * 1024,
            rasterizer = HistoryRasterizer { request, isCanceled ->
                if (bSettle == "rasterPending" && request.page.strokes.any { it.stroke.id == 43 }) gate.await(5, TimeUnit.SECONDS)
                if (isCanceled()) HistoryRasterResult.StaleOrCanceled else {
                    val bitmap = Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888)
                    Canvas(bitmap).apply {
                        scale(request.renderScale, request.renderScale)
                        translate(-request.renderDocumentRect.left, -request.renderDocumentRect.top)
                        request.page.strokes.forEach { it.stroke.bounds?.let { bounds -> drawRect(bounds, black) } }
                    }
                    HistoryRasterResult.Success(bitmap, request.page.strokes.mapTo(linkedSetOf()) { it.stroke.id })
                }
            })
        val frame = Bitmap.createBitmap(640, 100, Bitmap.Config.ARGB_8888)
        fun draw(state: InkHistoryRenderState): Bitmap {
            frame.eraseColor(Color.WHITE)
            val canvas = Canvas(frame)
            renderer.render(canvas, state) { ink -> rects[ink]?.let { canvas.drawRect(it, black) } }
            return frame
        }
        fun settle(state: InkHistoryRenderState) {
            repeat(4) {
                renderer.prepare(state)
                assertTrue(eventually { !renderer.hasPendingPrefetchWork() })
                draw(state)
            }
        }
        var scale = 1f
        fun assertInk(label: String, bitmap: Bitmap, stroke: Stroke) {
            val x = (checkNotNull(stroke.bounds).centerX() * scale).toInt()
            val y = (checkNotNull(stroke.bounds).centerY() * scale).toInt()
            if (x >= bitmap.width || y >= bitmap.height) return
            assertEquals("$label: stroke ${stroke.id} at ($x,$y)", Color.BLACK, bitmap.getPixel(x, y))
        }
        try {
            val base = state(data, background).copy(canvasDimensions = Size(640, 100))
            val fine = base.copy(viewportRect = RectF(0f, 0f, 512f, 80f),
                viewportTransform = CanvasViewportTransform(1.25f, 0f, 0f), renderScaleBucket = 1.25f,
                historyRenderScaleBucket = 1.25f, rasterTargetScale = 1.25f, stableRenderScale = 1.25f)
            settle(fine)
            val coarse = if (zoomOut) base.copy(viewportRect = RectF(0f, 0f, 640f, 100f),
                rasterTargetScale = 1f, stableRenderScale = 1f, sceneGeneration = 2L)
                else fine.copy(sceneGeneration = 2L)
            settle(coarse)
            scale = coarse.viewportTransform.safeScale
            data.strokes.add(strokeB)
            val withB = coarse.copy(sceneGeneration = 3L, contentRevision = data.contentRevision,
                historyInvalidationScope = HistoryInvalidationScope.handoffStrokeAdded(strokeB))
            when (bSettle) {
                "settled" -> settle(withB)
                "oneFrame" -> { renderer.prepare(withB); draw(withB) }
                "noFrame" -> renderer.prepare(withB)
                "rasterPending" -> { renderer.prepare(withB); draw(withB) }
            }
            data.strokes.add(strokeC)
            val writingC = withB.copy(sceneGeneration = 4L, contentRevision = data.contentRevision,
                historyInvalidationScope = HistoryInvalidationScope.handoffStrokeAdded(strokeC),
                deferCacheMisses = true)
            renderer.prepare(writingC)
            val writing = draw(writingC)
            assertInk("writing C", writing, strokeA)
            assertInk("writing C", writing, strokeB)
            assertInk("writing C", writing, strokeC)
            // A second stroke while the pen keeps writing (the state persisted on device).
            val strokeD = testStroke(45, RectF(560f, 40f, 600f, 60f))
            data.strokes.add(strokeD)
            val writingD = writingC.copy(sceneGeneration = 5L, contentRevision = data.contentRevision,
                historyInvalidationScope = HistoryInvalidationScope.handoffStrokeAdded(strokeD))
            renderer.prepare(writingD)
            val writing2 = draw(writingD)
            assertInk("writing D", writing2, strokeB)
            assertInk("writing D", writing2, strokeC)
        } finally {
            gate.countDown(); renderer.close(); frame.recycle(); background.close()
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
