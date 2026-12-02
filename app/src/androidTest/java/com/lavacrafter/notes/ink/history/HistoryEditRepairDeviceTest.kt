// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.ink.PageBackgroundRenderer
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.ToolType
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** No persisted notes. Real Ink/software Canvas; this is not an input or frame-submit benchmark. */
@RunWith(AndroidJUnit4::class)
class HistoryEditRepairDeviceTest {
    @Test fun dense1000StrokeRepairKeepsFinePixels() = verifyRepair(1_000)
    @Test fun dense5000StrokeRepairKeepsFinePixels() = verifyRepair(5_000)

    private fun verifyRepair(count: Int) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val background = PageBackgroundRenderer(instrumentation.targetContext)
        val manager = StrokeManager()
        val brush = Brush(type = ToolType.PEN, color = Color.argb(128, 0, 80, 220), size = .7f)
        val survivorStrokes = (0 until count).map { id ->
            val x = 30f + (id % 270) * 2f
            val y = 35f + (id / 270) * 7f
            checkNotNull(manager.buildStrokeFromPoints(id, brush,
                listOf(StrokePoint(x, y, 1f, 0), StrokePoint(x + .8f, y + 4f, 1f, 8)), 0))
        }
        val overlap = checkNotNull(manager.buildStrokeFromPoints(count, brush.copy(color = Color.argb(128, 220, 0, 80)),
            listOf(StrokePoint(300f, 60f, 1f, 0), StrokePoint(540f, 160f, 1f, 20)), 0))
        val erased = checkNotNull(manager.buildStrokeFromPoints(count + 1, brush.copy(color = Color.RED, size = 1f),
            listOf(StrokePoint(20f, 20f, 1f, 0), StrokePoint(580f, 200f, 1f, 20)), 0))
        val data = DrawingData().apply { strokes.addAll(survivorStrokes + overlap + erased) }
        val first = InkHistoryRenderState(drawingData = data, hiddenStrokeIds = emptySet(), canvasConfig = CanvasConfig(),
            canvasDimensions = Size(600, 240), pageLayout = null, pageGapPx = 0f,
            viewportTransform = CanvasViewportTransform(1f, 0f, 0f), viewportRect = RectF(0f, 0f, 600f, 240f),
            stableRenderScale = 1f, sceneGeneration = 1, contentRevision = data.contentRevision,
            noteId = -113, activeBranchId = "isolated-phase2", pageBackgroundRenderer = background,
            renderPageBackgrounds = false)
        val initialRevision = first.contentRevision
        val blockedHigh = CountDownLatch(1)
        val currentBaseReady = CountDownLatch(1)
        val releaseHigh = CountDownLatch(1)
        val gateTimedOut = AtomicBoolean(false)
        val nativeRasterizer = AndroidHistoryRasterizer()
        val renderer = BaseHighInkHistoryRenderer(8_000_000, 8_000_000, rasterizer = object : HistoryRasterizer {
            override fun close() = nativeRasterizer.close()
            override fun rasterize(request: HistoryRasterRequest, cancel: () -> Boolean): HistoryRasterResult {
                if (request.key is HistoryHighKey && request.page.identity.content.contentRevision > initialRevision) {
                    blockedHigh.countDown()
                    if (!releaseHigh.await(90, TimeUnit.SECONDS)) {
                        gateTimedOut.set(true)
                        error("Repair measurement exceeded bounded HIGH gate")
                    }
                }
                return nativeRasterizer.rasterize(request, cancel).also { result ->
                    if (request.key is HistoryBaseKey && request.page.identity.content.contentRevision > initialRevision &&
                        result is HistoryRasterResult.Success) currentBaseReady.countDown()
                }
            }
        })
        val frame = Bitmap.createBitmap(600, 240, Bitmap.Config.ARGB_8888)
        var reference: Bitmap? = null
        try {
            instrumentation.runOnMainSync { renderer.prepare(first) }
            awaitIdle(renderer)
            val mutationLock = data.lock.writeLock()
            mutationLock.lock()
            try { data.strokes.remove(erased) } finally { mutationLock.unlock() }
            val edited = first.copy(contentRevision = data.contentRevision, sceneGeneration = 2,
                historyInvalidationScope = HistoryInvalidationScope.strokesRemoved(listOf(erased)))
            var prepareNanos = 0L
            instrumentation.runOnMainSync {
                val start = SystemClock.elapsedRealtimeNanos()
                renderer.prepare(edited)
                prepareNanos = SystemClock.elapsedRealtimeNanos() - start
            }
            assertTrue("HIGH must block only after current BASE completed", blockedHigh.await(20, TimeUnit.SECONDS))
            assertTrue("Current BASE raster must have succeeded", currentBaseReady.await(1, TimeUnit.SECONDS))
            // Independent full-resolution current scene, not a BASE-derived or cached reference.
            val scene = checkNotNull(HistorySceneSnapshotFactory.capture(edited))
            val page = scene.pages.single()
            val rect = page.identity.documentRect
            val request = HistoryRasterRequest(HistoryHighKey(page.identity, HistoryScaleBucketId(1_000), 0, 0),
                page, rect, rect, 600, 240, HistoryPixelRect(0, 0, 600, 240), 1f,
                HistoryRasterPriority.VISIBLE_HIGH, HistoryCompletionStamp(0, 2, edited.contentRevision,
                    edited.noteId, edited.activeBranchId, null))
            val referenceRasterizer = AndroidHistoryRasterizer()
            try {
                reference = checkNotNull((referenceRasterizer.rasterize(request) { false }
                    as HistoryRasterResult.Success).bitmap)
            } finally { referenceRasterizer.close() }
            val drawNanos = LongArray(30)
            instrumentation.runOnMainSync {
                val canvas = Canvas(frame)
                repeat(drawNanos.size) { sample ->
                    frame.eraseColor(Color.TRANSPARENT)
                    val start = SystemClock.elapsedRealtimeNanos()
                    renderer.render(canvas, edited)
                    drawNanos[sample] = SystemClock.elapsedRealtimeNanos() - start
                }
            }
            assertTrue("Measurement must finish while HIGH is still deliberately blocked", !gateTimedOut.get())
            var nonempty = 0
            for (y in 24 until 197) for (x in 24 until 577) {
                val expected = reference.getPixel(x, y)
                val actual = frame.getPixel(x, y)
                if (Color.alpha(expected) != 0) nonempty++
                assertTrue("Repair pixel mismatch count=$count x=$x y=$y expected=$expected actual=$actual",
                    abs(Color.alpha(expected) - Color.alpha(actual)) <= 2 &&
                        abs(Color.red(expected) - Color.red(actual)) <= 2 &&
                        abs(Color.green(expected) - Color.green(actual)) <= 2 &&
                        abs(Color.blue(expected) - Color.blue(actual)) <= 2)
            }
            assertTrue("Fine-ink comparison cannot pass on a blank fixture", nonempty > count)
            val sorted = drawNanos.sorted()
            Log.i("Phase2InkRepair", "fixture=dense-large-dirty-v1 strokes=${count + 1} samples=30 " +
                "prepareMs=${prepareNanos / 1e6} drawP50Ms=${sorted[14] / 1e6} " +
                "drawP95Ms=${sorted[28] / 1e6} drawMaxMs=${sorted.last() / 1e6} " +
                "scope=software-render-call-not-frame-submit high=blocked base=ready")
            // Real SDK rendering populated the vector cache above. Keep the Java owner
            // reachable after close and check deterministic reference release, not GC.
            instrumentation.runOnMainSync {
                fun field(name: String): Any? = renderer.javaClass.getDeclaredField(name).run {
                    isAccessible = true
                    get(renderer)
                }
                assertTrue("repair must have used the real SDK vector renderer", field("vectorRendererCache") != null)
                val nativeCache = nativeRasterizer.javaClass.getDeclaredField("strokeRendererCache").apply { isAccessible = true }
                assertTrue("BASE must populate the real SDK worker cache", nativeCache.get(nativeRasterizer) != null)
                renderer.close()
                assertTrue("closed worker retains its SDK native cache", nativeCache.get(nativeRasterizer) == null)
                for (name in listOf("scene", "mutationSourceScene", "demand", "vectorRendererCache")) {
                    assertTrue("closed renderer retains $name", field(name) == null)
                }
                renderer.prepare(edited)
                assertTrue("late prepare resurrected closed scene", field("scene") == null)
            }
        } finally {
            releaseHigh.countDown()
            instrumentation.runOnMainSync { renderer.close(); background.close() }
            reference?.recycle()
            frame.recycle()
        }
    }

    private fun awaitIdle(renderer: BaseHighInkHistoryRenderer) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (renderer.hasPendingPrefetchWork() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(10)
        assertTrue("Initial HIGH failed to settle", !renderer.hasPendingPrefetchWork())
    }
}
