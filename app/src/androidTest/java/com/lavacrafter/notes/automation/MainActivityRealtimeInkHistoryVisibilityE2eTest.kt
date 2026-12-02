// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect as AndroidRect
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.NoteLastSessionEntity
import com.lavacrafter.notes.workspace.CanvasViewportSnapshot
import com.lavacrafter.notes.workspace.PaneDocumentViewState
import com.lavacrafter.notes.workspace.WorkspaceSnapshotCodec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import kotlin.math.hypot

/**
 * Phase 10 W1 (#113): while the pen writes at high zoom, history ink already on screen must
 * stay visible. Compares screenshots taken mid-stroke with one taken before the burst, and
 * counts pixels that were ink before and are paper now, away from the new strokes.
 */
@LargeTest
class MainActivityRealtimeInkHistoryVisibilityE2eTest {
    @get:Rule
    val composeRule = createFreshMainActivityComposeRule()

    @Test
    fun historyInkStaysVisibleWhileWritingQuicklyAtHighZoom() {
        val result = runBurst("P10-W1-BURST", pinches = 2, strokeGapsMs = listOf(20L, 40L, 60L, 90L, 140L, 220L, 20L, 20L, 40L, 60L))
        assertTrue("history ink lost while writing: ${result.summary}", result.worstMidStrokeLost < LOST_PIXEL_LIMIT)
        assertTrue("history ink still lost after pen up: ${result.summary}", result.afterLost < LOST_PIXEL_LIMIT)
    }

    @Test
    fun historyInkStaysVisibleWhileWritingQuicklyAtVeryHighZoom() {
        val result = runBurst("P10-W1-BURST-8X", pinches = 3, strokeGapsMs = listOf(20L, 40L, 60L, 90L, 140L, 220L, 20L, 20L, 40L, 60L))
        assertTrue("history ink lost while writing: ${result.summary}", result.worstMidStrokeLost < LOST_PIXEL_LIMIT)
        assertTrue("history ink still lost after pen up: ${result.summary}", result.afterLost < LOST_PIXEL_LIMIT)
    }

    /** Write right after the pinch, before HIGH tiles for the new scale finish, on a denser page. */
    @Test
    fun historyInkStaysVisibleWhenWritingRightAfterZoom() {
        val result = runBurst("P10-W1-AFTER-ZOOM", pinches = 2, settleAfterZoomMs = 150L, dense = true,
            strokeGapsMs = listOf(20L, 20L, 40L, 20L, 60L, 20L, 20L, 40L, 20L, 20L))
        assertTrue("history ink lost while writing: ${result.summary}", result.worstMidStrokeLost < LOST_PIXEL_LIMIT)
        assertTrue("history ink still lost after pen up: ${result.summary}", result.afterLost < LOST_PIXEL_LIMIT)
    }

    /** Long strokes spread across the whole screen, many tiles, 40 strokes, at two zoom levels. */
    @Test
    fun historyInkStaysVisibleDuringLongWritingSessionAcrossTiles() {
        listOf(1, 3).forEach { pinches ->
            val result = runBurst("P10-W1-LONG-P$pinches", pinches = pinches, strokeGapsMs = List(40) { listOf(15L, 30L, 60L, 120L)[it % 4] },
                spread = true)
            assertTrue("history ink lost while writing: ${result.summary}", result.worstMidStrokeLost < LOST_PIXEL_LIMIT)
            assertTrue("history ink still lost after pen up: ${result.summary}", result.afterLost < LOST_PIXEL_LIMIT)
        }
    }

    /**
     * Exploration for the W1 trigger (record §4.3): once triggered, every stroke hides blocks until
     * a zoom. After each random viewport/writing action a probe stroke checks for lost ink.
     * Seeded so a found sequence can be replayed. Not a regression test; run explicitly.
     */
    @Test
    fun explorationFindsPersistentWritingBlankState() {
        // Ten minutes of device time: runs only when asked for (-e w1Explore true).
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("w1Explore") == "true")
        val seed = InstrumentationRegistry.getArguments().getString("w1Seed")?.toLong() ?: 113L
        val budgetMs = InstrumentationRegistry.getArguments().getString("w1BudgetMs")?.toLong() ?: 600_000L
        val random = java.util.Random(seed)
        val fixture = DeviceTestFixture()
        val testId = "P10-W1-EXPLORE-$seed"
        fixture.reset(TestRun.runId, testId)
        runBlocking { com.lavacrafter.notes.data.AppPreferences(fixture.context).setStylusOnly(true) }
        val noteId = fixture.seedMultiPageNote(TestRun.runId, testId, "W1 exploration", pageCount = 3)
        fixture.seedStrokes(noteId, denseHistory(1))
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        SystemClock.sleep(2_000L)
        val surface = composeRule.onAllNodesWithTag("canvas-surface")[0].fetchSemanticsNode().boundsInRoot
        val toolbar = composeRule.onAllNodesWithTag("canvas-toolbar")[0].fetchSemanticsNode().boundsInRoot
        val origin = IntArray(2).also { composeRule.activity.window.decorView.getLocationOnScreen(it) }
        // Right 400 px hold the floating pen button and the page indicator bubble, which come and go.
        val rect = AndroidRect(20, (origin[1] + toolbar.bottom).toInt() + 120, (origin[0] + surface.right).toInt() - 400,
            (origin[1] + surface.bottom).toInt() - 20)
        val center = Offset(rect.exactCenterX(), rect.exactCenterY())
        val outDir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "p10-w1/$testId")
            .apply { mkdirs() }
        repeat(2) { injectPinch(center, 100f, 520f); SystemClock.sleep(1_200L) }
        val history = ArrayDeque<String>()
        val started = SystemClock.uptimeMillis()
        var step = 0
        var found: String? = null
        while (SystemClock.uptimeMillis() - started < budgetMs && found == null) {
            step++
            val action = when (random.nextInt(9)) {
                0 -> { injectPinch(center, 100f, 200f + random.nextInt(400)); "pinchOut" }
                1 -> { injectPinch(center, 300f + random.nextInt(300), 120f); "pinchIn" }
                2, 3 -> { val dy = (random.nextInt(600) - 300).toFloat(); val dx = (random.nextInt(400) - 200).toFloat()
                    injectFingerPan(center, Offset(dx, dy), fast = false); "panSlow($dx,$dy)" }
                4 -> { val dy = (random.nextInt(1200) - 600).toFloat(); injectFingerPan(center, Offset(0f, dy), fast = true); "fling($dy)" }
                5, 6, 7 -> { val n = 1 + random.nextInt(4)
                    repeat(n) { writeStroke(randomPoint(random, rect), random.nextInt(25) + 8) ; SystemClock.sleep(random.nextInt(150).toLong()) }
                    "write($n)" }
                else -> { val w = random.nextInt(2_500).toLong(); SystemClock.sleep(w); "wait($w)" }
            }
            val settle = listOf(0L, 150L, 600L, 1_500L)[random.nextInt(4)]
            SystemClock.sleep(settle)
            history.addLast("$step:$action+settle$settle")
            if (history.size > 15) history.removeFirst()
            // Probe: the persistent state hides blocks during every stroke.
            val probe = probeLost(randomPoint(random, rect), rect)
            if (probe.first >= LOST_PIXEL_LIMIT) {
                save(probe.second, File(outDir, "step$step-probe1-lost${probe.first}.png"))
                lastProbeBefore?.let { before ->
                    save(before, File(outDir, "step$step-probe1-before.png"))
                    save(lostDiff(before, probe.second, rect), File(outDir, "step$step-probe1-diff.png"))
                }
                SystemClock.sleep(1_500L)
                com.lavacrafter.notes.ink.history.HistoryRenderDebugDiagnostics.startShortTraceForNote(noteId, 20_000L)
                val again = probeLost(randomPoint(random, rect), rect)
                SystemClock.sleep(800L)
                com.lavacrafter.notes.ink.history.HistoryRenderDebugDiagnostics.shortTraceForNote(noteId).forEach { event ->
                    Log.i(TAG, "trace kind=${event.kind} t=${event.observedUptimeMs} motion=${event.motion} demand=${event.demandRevision} " +
                        "scene=${event.sceneGeneration} viewport=${event.actualViewport} planned=${event.plannedViewport}")
                    event.tiles.forEach { tile ->
                        Log.i(TAG, "trace   tile page=${tile.pageId} x=${tile.tileX} y=${tile.tileY} bucket=${tile.bucketPermille} " +
                            "rev=${tile.contentIdentity.contentRevision} cache=${tile.cachePresent} cur=${tile.inCurrent} " +
                            "fb=${tile.inFallback} drawn=${tile.drawnSource} inkCount=${tile.renderedInkStrokeCount}")
                    }
                }
                save(again.second, File(outDir, "step$step-probe2-lost${again.first}.png"))
                Log.i(TAG, "$testId transient step=$step lost=${probe.first} again=${again.first} history=$history")
                if (again.first >= LOST_PIXEL_LIMIT) {
                    lastProbeBefore?.let { save(lostDiff(it, again.second, rect), File(outDir, "step$step-probe2-diff.png")) }
                    // User report: a small zoom (maybe a pan) clears the state.
                    injectPinch(center, 300f, 330f)
                    SystemClock.sleep(1_500L)
                    val afterZoom = probeLost(randomPoint(random, rect), rect)
                    save(afterZoom.second, File(outDir, "step$step-probe3-afterZoom-lost${afterZoom.first}.png"))
                    found = "step=$step lost=${probe.first} again=${again.first} afterSmallZoom=${afterZoom.first} history=$history"
                }
            }
            probe.second.recycle()
        }
        Log.i(TAG, "$testId seed=$seed steps=$step found=$found")
        assertTrue("W1 state found: $found", found == null)
    }

    /** Copy of [now] with every lost-ink sample painted red. */
    private fun lostDiff(before: Bitmap, now: Bitmap, rect: AndroidRect): Bitmap {
        val out = now.copy(Bitmap.Config.ARGB_8888, true)
        var y = rect.top
        while (y < rect.bottom) {
            var x = rect.left
            while (x < rect.right) {
                if (luma(before.getPixel(x, y)) < DARK && luma(now.getPixel(x, y)) > LIGHT) {
                    for (dy in 0..1) for (dx in 0..1) out.setPixel(x + dx, y + dy, Color.RED)
                }
                x += 2
            }
            y += 2
        }
        return out
    }

    private fun randomPoint(random: java.util.Random, rect: AndroidRect) =
        Offset(rect.left + 100f + random.nextInt(rect.width() - 500), rect.top + 80f + random.nextInt(rect.height() - 300))

    private fun writeStroke(start: Offset, steps: Int) {
        val injector = StylusInjector()
        val points = (0..steps).map { start + Offset(it * 12f, (it % 3) * 9f) }
        injector.send(MotionEvent.ACTION_DOWN, points.first())
        points.drop(1).forEach { injector.send(MotionEvent.ACTION_MOVE, it) }
        injector.send(MotionEvent.ACTION_UP, points.last())
    }

    /** Lost ink while a probe stroke is held, compared with the frame just before it. */
    private var lastProbeBefore: Bitmap? = null

    private fun probeLost(start: Offset, rect: AndroidRect): Pair<Int, Bitmap> {
        val before = screenshot()
        val injector = StylusInjector()
        val points = (0..24).map { start + Offset(it * 12f, (it % 3) * 9f) }
        injector.send(MotionEvent.ACTION_DOWN, points.first())
        points.subList(1, 12).forEach { injector.send(MotionEvent.ACTION_MOVE, it) }
        SystemClock.sleep(120L)
        val mid = screenshot()
        val lost = lostInk(before, mid, rect, emptyList())
        points.subList(12, points.size).forEach { injector.send(MotionEvent.ACTION_MOVE, it) }
        injector.send(MotionEvent.ACTION_UP, points.last())
        lastProbeBefore?.recycle()
        lastProbeBefore = before
        return lost to mid
    }

    private fun injectPinch(center: Offset, fromHalf: Float, toHalf: Float) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val downTime = SystemClock.uptimeMillis()
        fun send(action: Int, half: Float, count: Int) {
            SystemClock.sleep(16L)
            val properties = Array(count) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val coords = Array(count) { i -> MotionEvent.PointerCoords().apply {
                x = center.x + if (i == 0) -half else half; y = center.y; pressure = 0.7f; size = 0.1f } }
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, count, properties, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { instrumentation.uiAutomation.injectInputEvent(event, true) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, fromHalf, 1)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), fromHalf, 2)
        for (i in 1..12) send(MotionEvent.ACTION_MOVE, fromHalf + (toHalf - fromHalf) * i / 12f, 2)
        send(MotionEvent.ACTION_MOVE, toHalf, 2)
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), toHalf, 2)
        send(MotionEvent.ACTION_UP, toHalf, 1)
        composeRule.waitForIdle()
    }

    private fun injectFingerPan(start: Offset, delta: Offset, fast: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val downTime = SystemClock.uptimeMillis()
        val steps = if (fast) 5 else 14
        fun send(action: Int, point: Offset) {
            SystemClock.sleep(if (fast) 8L else 16L)
            val properties = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
            val coords = arrayOf(MotionEvent.PointerCoords().apply { x = point.x; y = point.y; pressure = 0.7f; size = 0.1f })
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, properties, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { instrumentation.uiAutomation.injectInputEvent(event, true) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, start)
        for (i in 1..steps) send(MotionEvent.ACTION_MOVE, start + delta * (i / steps.toFloat()))
        send(MotionEvent.ACTION_UP, start + delta)
        composeRule.waitForIdle()
    }

    private data class BurstResult(val worstMidStrokeLost: Int, val afterLost: Int, val summary: String)

    private fun runBurst(testId: String, pinches: Int, strokeGapsMs: List<Long>, settleAfterZoomMs: Long = 3_000L, dense: Boolean = false, spread: Boolean = false): BurstResult {
        val scale = pinches
        val fixture = DeviceTestFixture()
        fixture.reset(TestRun.runId, testId)
        val preferences = com.lavacrafter.notes.data.AppPreferences(fixture.context)
        runBlocking { preferences.setStylusOnly(true) }
        val noteId = fixture.seedNote(TestRun.runId, testId, "Realtime ink history E2E")
        fixture.seedStrokes(noteId, denseHistory(if (dense) 4 else 1))
        val baseline = CanvasViewportSnapshot(scale = 1f, originX = 0.0, originY = 0.0)
        runBlocking {
            fixture.database.workspaceDao().upsertNoteLastSession(
                NoteLastSessionEntity(
                    noteId = noteId,
                    updatedAtUtcMillis = 1_700_000_000_000L,
                    stateBlob = WorkspaceSnapshotCodec.encodeTabViewState(
                        PaneDocumentViewState(branchInitialized = true, canvasViewport = baseline),
                    ),
                ),
            )
        }
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        SystemClock.sleep(3_000L)
        val surface = composeRule.onAllNodesWithTag("canvas-surface")[0].fetchSemanticsNode().boundsInRoot
        val toolbar = composeRule.onAllNodesWithTag("canvas-toolbar")[0].fetchSemanticsNode().boundsInRoot
        val origin = IntArray(2).also { composeRule.activity.window.decorView.getLocationOnScreen(it) }
        // Compare only below the toolbar and inside the canvas.
        val compareRect = AndroidRect(
            (origin[0] + surface.left).toInt() + 20,
            (origin[1] + maxOf(surface.top, toolbar.bottom)).toInt() + 120,
            (origin[0] + surface.right).toInt() - 260,
            (origin[1] + surface.bottom).toInt() - 20,
        )
        val inkCenter = Offset(origin[0] + surface.center.x, origin[1] + surface.center.y)
        repeat(pinches) {
            injectPinchOut(inkCenter)
            SystemClock.sleep(if (settleAfterZoomMs >= 1_000L) 1_500L else 300L)
        }
        SystemClock.sleep(settleAfterZoomMs)
        val outDir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "p10-w1/$testId")
            .apply { mkdirs() }
        val before = screenshot()
        save(before, File(outDir, "00-before.png"))
        Log.i(TAG, "$testId beforeDarkSamples=${darkSamples(before, compareRect)}")

        val written = mutableListOf<List<Offset>>()
        val lostPerStroke = mutableListOf<Int>()
        val cx = compareRect.exactCenterX()
        val cy = compareRect.exactCenterY()
        strokeGapsMs.forEachIndexed { index, gap ->
            val start = if (spread) {
                Offset(compareRect.left + 80f + (index % 8) * ((compareRect.width() - 600f) / 8f), compareRect.top + 60f + (index / 8) * ((compareRect.height() - 400f) / 5f))
            } else Offset(cx - 300f + (index % 5) * 120f, cy - 220f + (index / 5) * 200f)
            val points = (0..STROKE_STEPS).map { step -> start + Offset(step * 14f, step * 9f + if (step % 2 == 0) 0f else 26f) }
            written += points
            val injector = StylusInjector()
            injector.send(MotionEvent.ACTION_DOWN, points.first())
            points.subList(1, STROKE_STEPS / 2).forEach { injector.send(MotionEvent.ACTION_MOVE, it) }
            // Pen still down: capture what the user sees mid-stroke.
            val mid = screenshot()
            val lost = lostInk(before, mid, compareRect, written)
            lostPerStroke += lost
            if (lost > 0) save(mid, File(outDir, "%02d-mid-lost%d.png".format(index + 1, lost)))
            points.subList(STROKE_STEPS / 2, points.size).forEach { injector.send(MotionEvent.ACTION_MOVE, it) }
            injector.send(MotionEvent.ACTION_UP, points.last())
            SystemClock.sleep(gap)
        }
        SystemClock.sleep(2_500L)
        composeRule.waitForIdle()
        val after = screenshot()
        val afterLost = lostInk(before, after, compareRect, written)
        save(after, File(outDir, "99-after-lost$afterLost.png"))
        val summary = "pinches=$scale perStroke=$lostPerStroke after=$afterLost rect=$compareRect"
        Log.i(TAG, "$testId $summary")
        return BurstResult(lostPerStroke.maxOrNull() ?: 0, afterLost, summary)
    }

    private fun darkSamples(bitmap: Bitmap, rect: AndroidRect): Int {
        var dark = 0
        var y = rect.top
        while (y < rect.bottom) {
            var x = rect.left
            while (x < rect.right) {
                if (luma(bitmap.getPixel(x, y)) < DARK) dark++
                x += 2
            }
            y += 2
        }
        return dark
    }

    private fun injectPinchOut(center: Offset) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val downTime = SystemClock.uptimeMillis()
        fun send(action: Int, half: Float, count: Int) {
            SystemClock.sleep(16L)
            val properties = Array(count) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val coords = Array(count) { i -> MotionEvent.PointerCoords().apply {
                x = center.x + if (i == 0) -half else half; y = center.y; pressure = 0.7f; size = 0.1f } }
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, count, properties, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { instrumentation.uiAutomation.injectInputEvent(event, true) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, 100f, 1)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 100f, 2)
        for (step in 1..14) send(MotionEvent.ACTION_MOVE, 100f + step * 30f, 2)
        send(MotionEvent.ACTION_MOVE, 520f, 2)
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 520f, 2)
        send(MotionEvent.ACTION_UP, 520f, 1)
        composeRule.waitForIdle()
    }

    /** Dense zig-zag rows on page 0 covering the region the high-zoom viewport shows. */
    private fun denseHistory(factor: Int): List<List<Offset>> = buildList {
        var y = 200f
        while (y < 1_000f) {
            var x = 200f
            while (x < 1_100f) {
                add((0..8).map { step -> Offset(x + step * 9f, y + if (step % 2 == 0) 0f else 10f) })
                x += 95f / factor
            }
            y += 22f / factor
        }
    }

    /** Pixels dark in [before] and light in [now], excluding a band around the written strokes. */
    private fun lostInk(before: Bitmap, now: Bitmap, rect: AndroidRect, written: List<List<Offset>>): Int {
        val writtenPoints = written.flatten()
        var lost = 0
        var y = rect.top
        while (y < rect.bottom) {
            var x = rect.left
            while (x < rect.right) {
                if (luma(before.getPixel(x, y)) < DARK && luma(now.getPixel(x, y)) > LIGHT &&
                    (WRITTEN_EXCLUSION_PX <= 0f || writtenPoints.none { hypot(it.x - x, it.y - y) < WRITTEN_EXCLUSION_PX })
                ) lost++
                x += 2
            }
            y += 2
        }
        return lost
    }

    private fun luma(color: Int): Int =
        (Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114) / 1000

    private fun screenshot(): Bitmap =
        requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())

    private fun save(bitmap: Bitmap, file: File) {
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private class StylusInjector(
        private val instrumentation: Instrumentation = InstrumentationRegistry.getInstrumentation(),
    ) {
        private val downTime = SystemClock.uptimeMillis()

        fun send(action: Int, point: Offset) {
            SystemClock.sleep(8L)
            val properties = MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_STYLUS
            }
            val coordinates = MotionEvent.PointerCoords().apply {
                x = point.x
                y = point.y
                pressure = if (action == MotionEvent.ACTION_UP) 0f else 0.7f
                size = 0.1f
            }
            val event = MotionEvent.obtain(
                downTime, SystemClock.uptimeMillis(), action, 1, arrayOf(properties), arrayOf(coordinates),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0,
            )
            try {
                assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
    }

    private companion object {
        const val TAG = "P10RealtimeInkE2E"
        const val DARK = 90
        const val LIGHT = 200
        const val WRITTEN_EXCLUSION_PX = 0f
        const val LOST_PIXEL_LIMIT = 200
        const val STROKE_STEPS = 30
    }
}
