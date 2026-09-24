package com.lavacrafter.notes.ink.history

import android.graphics.RectF
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.HistoryCanvasView
import com.lavacrafter.notes.automation.DebugTestDiagnostics
import com.lavacrafter.notes.automation.DeviceTestFixture
import com.lavacrafter.notes.automation.TestRun
import com.lavacrafter.notes.automation.createFreshMainActivityComposeRule
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.BranchPageContentStore
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.StrokeBranchStore
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real Canvas/ink scene, cached-HIGH draw and recorded touch gestures; no B/C quality promise. */
@LargeTest
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalSerializationApi::class)
class HistoryCachedHighPanDeviceTest {
    @get:Rule val composeRule = createFreshMainActivityComposeRule()
    private var originalStylusOnly: Boolean? = null

    @After
    fun restoreStylusOnlyPreference() {
        originalStylusOnly?.let { previous ->
            runBlocking { AppPreferences(composeRule.activity).setStylusOnly(previous) }
        }
    }

    @Test
    fun cachedHighPersistsOnSlowCrossingAndFarStopConverges() {
        val fixture = DeviceTestFixture()
        val testId = "HISTORY-CACHED-HIGH-PAN-A-01"
        fixture.reset(TestRun.runId, testId)
        val preferences = AppPreferences(fixture.context)
        originalStylusOnly = runBlocking { preferences.isStylusOnly.first() }
        runBlocking { preferences.setStylusOnly(true) }
        val noteId = seedLongInkNote(fixture, testId)

        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty()
        }
        val surface = composeRule.onAllNodesWithTag("canvas-surface")[0]
        surface.assertIsDisplayed()

        // Some launches retain ZoomUnsettled after insets/load have stopped. One small setup
        // touch-stop publishes a settled demand before warming cache; it is outside the trace.
        val initialBaselineDeadline = SystemClock.elapsedRealtime() + 3_000L
        while (SystemClock.elapsedRealtime() < initialBaselineDeadline &&
            DebugTestDiagnostics.latestHistoryRenderSnapshot(noteId)?.viewportInteraction != "Settled") {
            SystemClock.sleep(100L)
        }
        if (DebugTestDiagnostics.latestHistoryRenderSnapshot(noteId)?.viewportInteraction != "Settled") {
            surface.performTouchInput {
                down(center)
                moveBy(Offset(0f, -110f), delayMillis = 180L)
                up()
            }
            composeRule.waitForIdle()
        }
        val initial = awaitExactHigh(noteId)
        val initialViewport = requireNotNull(actualViewport())
        assertTrue("Canvas was fitted to the entire document: $initialViewport", initialViewport.height() < 2_500f)
        // Give the settled ONE_RING prefetch time to warm before recording a new visible tile.
        SystemClock.sleep(550L)
        val rootLocation = IntArray(2)
        composeRule.runOnUiThread {
            composeRule.activity.findViewById<View>(android.R.id.content).getLocationOnScreen(rootLocation)
        }
        val bounds = surface.fetchSemanticsNode().boundsInRoot
        val screenLeft = rootLocation[0] + bounds.left
        val screenTop = rootLocation[1] + bounds.top

        try {
            DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "history-a", "trace-ready", mapOf(
                "noteId" to noteId, "initialViewport" to initialViewport.toShortString(),
                "screenLeft" to screenLeft, "screenTop" to screenTop,
                "surfaceWidth" to bounds.width, "surfaceHeight" to bounds.height,
                "strokeCount" to fixture.strokeCount(noteId),
            ))
            // Host screenrecord starts on trace-ready; preserve two seconds of lead-in.
            SystemClock.sleep(2_000L)
            DebugTestDiagnostics.armHistoryShortTrace(noteId)
            // Compose gestures can advance virtual event time without producing an actual draw.
            // Real-time finger input lets the trace and screenrecord observe the same frames.
            injectSlowPanAndReturn(
                screenLeft + bounds.width / 2f,
                screenTop + bounds.height * 0.76f,
                165f,
                onCrossing = {
                    composeRule.waitForIdle()
                    DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "history-a", "slow-crossing", mapOf(
                        "viewport" to actualViewport()?.toShortString(),
                        "traceEvents" to DebugTestDiagnostics.historyShortTrace(noteId).size,
                    ))
                    assertTrue("Slow drag did not cross a tile row", requireNotNull(actualViewport()).top -
                        initialViewport.top > 250f)
                },
            )
            composeRule.waitForIdle()
            DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "history-a", "slow-finished", mapOf(
                "viewport" to actualViewport()?.toShortString(),
                "frameCount" to DebugTestDiagnostics.historyShortTrace(noteId).size,
                "historySnapshotCount" to DebugTestDiagnostics.historyRenderSnapshotHistory(noteId).size,
                "latestSnapshot" to DebugTestDiagnostics.latestHistoryRenderSnapshot(noteId).toString(),
                "strokeCount" to fixture.strokeCount(noteId),
            ))
            assertEquals("Finger pan changed note ink", 36, fixture.strokeCount(noteId))

            val slowFrames = DebugTestDiagnostics.historyShortTrace(noteId)
                .filter { it.motion == "Pan" && it.tiles.isNotEmpty() }
            assertTrue("No moving History frame was recorded: $slowFrames", slowFrames.isNotEmpty())
            assertTrue("The slow drag never showed resident HIGH: $slowFrames", slowFrames.any { frame ->
                frame.tiles.any { it.cachePresent && it.drawnSource.endsWith("HIGH") }
            })
            // Cached guard tiles are deliberately not presented until their demand is current,
            // unless draw-time viewport is ahead of the plan; only current hits must be HIGH.
            assertTrue("Current cached HIGH fell back to BASE: $slowFrames", slowFrames.none { frame ->
                frame.tiles.any { it.cachePresent && it.inCurrent && it.drawnSource != "CURRENT_HIGH" }
            })

            // The scrollbar jumps >3 screenfuls while DOWN remains pressed; the last MOVE is
            // deliberately followed by a hold without UP, then the genuine terminal release.
            composeRule.waitUntil(5_000L) { DebugTestDiagnostics.latestCanvasFastScrollSnapshot(noteId) != null }
            val thumb = requireNotNull(DebugTestDiagnostics.latestCanvasFastScrollSnapshot(noteId))
            val trackTravel = thumb.trackBottom - thumb.trackTop - thumb.thumbHeight
            assertTrue("No usable fast-scroll track: $thumb", trackTravel > 200f)
            val downX = screenLeft + thumb.thumbCenterX
            val downY = screenTop + thumb.thumbCenterY
            val targetY = screenTop + thumb.trackTop + trackTravel * 0.82f + thumb.thumbHeight / 2f
            injectFarThumbDragAndHold(downX, downY, targetY)
            var farViewport: RectF? = null
            composeRule.waitUntil(5_000L) {
                farViewport = actualViewport()
                farViewport?.top?.let { it - initialViewport.top > initialViewport.height() * 3f } == true
            }
            assertTrue("Far gesture did not cross three screenfuls: $initialViewport → $farViewport",
                requireNotNull(farViewport).top - initialViewport.top > initialViewport.height() * 3f)

            val final = awaitExactHigh(noteId, afterRevision = initial.demandRevision)
            assertTrue("STOP did not publish fresh History demand: $initial → $final",
                final.demandRevision > initial.demandRevision && final.viewportGeneration > initial.viewportGeneration)
            val trace = DebugTestDiagnostics.historyShortTrace(noteId)
            assertTrue("Short trace has no real-frame evidence", trace.any { it.tiles.isNotEmpty() })
            assertTrue("Missing far viewport state from trace", trace.any { event ->
                event.actualViewport?.top?.let { it - initialViewport.top > initialViewport.height() * 3f } == true
            })
            assertTrue("Trace contains a different note or branch: $trace", trace.all { event ->
                event.noteId == noteId && event.branchId == DEFAULT_NOTE_BRANCH_ID && event.tiles.all { tile ->
                    tile.contentIdentity.noteId == noteId && tile.contentIdentity.branchId == DEFAULT_NOTE_BRANCH_ID
                }
            })
            val aheadFrames = trace.filter { it.kind == "FRAME_CHANGE" && it.actualViewport != it.plannedViewport }
            DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "history-a", "quality-confirmed", mapOf(
                "noteId" to noteId, "demandRevision" to final.demandRevision,
                "visibleHigh" to final.visibleHighDemandCount, "committedHigh" to final.committedVisibleHighCount,
                "traceEvents" to trace.size, "aheadFrames" to aheadFrames.size,
                "sampledCacheAheadHits" to aheadFrames.sumOf { frame ->
                    frame.tiles.count { it.drawnSource == "CACHE_HIGH" }
                },
            ))
            // Leave the settled, exact-HIGH state on-screen long enough to finish a 10–20s video.
            SystemClock.sleep(8_000L)
        } finally {
            DebugTestDiagnostics.exportHistoryShortTrace(fixture.context, TestRun.runId, testId, noteId)
            fixture.writeStateSnapshot(TestRun.runId, testId, "history-cached-high-pan")
        }
    }

    private fun awaitExactHigh(noteId: Long, afterRevision: Long = Long.MIN_VALUE): HistoryRenderDebugSnapshot {
        var snapshot: HistoryRenderDebugSnapshot? = null
        try {
            composeRule.waitUntil(30_000L) {
                snapshot = DebugTestDiagnostics.latestHistoryRenderSnapshot(noteId)
                snapshot?.let { value ->
                    value.demandRevision > afterRevision && value.viewportInteraction == "Settled" &&
                        value.visibleHighDemandCount > 0 && value.missingVisibleHighCount == 0 &&
                        value.committedVisibleHighCount == value.visibleHighDemandCount &&
                        value.presentationMode == "BASE+HIGH" &&
                        value.budgetBlockedVisibleHighCount == 0 && !value.presentationBarrierActive &&
                        value.currentCoverageComplete && value.pendingExactComplete
                } == true
            }
        } catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("No exact HIGH after 30s. Last snapshot=$snapshot; recent=" +
                DebugTestDiagnostics.historyRenderSnapshotHistory(noteId).takeLast(5), error)
        }
        return requireNotNull(snapshot)
    }

    private fun actualViewport(): RectF? {
        var result: RectF? = null
        composeRule.runOnUiThread {
            fun find(view: View): HistoryCanvasView? = when (view) {
                is HistoryCanvasView -> view
                is ViewGroup -> (view.childCount - 1 downTo 0).firstNotNullOfOrNull { find(view.getChildAt(it)) }
                else -> null
            }
            result = find(composeRule.activity.findViewById(android.R.id.content))
                ?.snapshotRenderState()?.viewportRect?.let(::RectF)
        }
        return result
    }

    private fun injectFarThumbDragAndHold(downX: Float, downY: Float, targetY: Float) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val downTime = SystemClock.uptimeMillis()
        var released = false
        fun send(action: Int, x: Float, y: Float) {
            val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val coords = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 0.1f }
            val event = MotionEvent.obtain(
                downTime, SystemClock.uptimeMillis(), action, 1, arrayOf(properties), arrayOf(coords),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            try { assertTrue("Input $action was rejected", automation.injectInputEvent(event, true)) }
            finally { event.recycle() }
        }
        try {
            send(MotionEvent.ACTION_DOWN, downX, downY)
            val slop = ViewConfiguration.get(composeRule.activity).scaledTouchSlop.toFloat()
            SystemClock.sleep(95L)
            send(MotionEvent.ACTION_MOVE, downX, downY + 2f * slop)
            SystemClock.sleep(95L)
            send(MotionEvent.ACTION_MOVE, downX, downY + 4f * slop)
            SystemClock.sleep(95L)
            send(MotionEvent.ACTION_MOVE, downX, targetY)
            SystemClock.sleep(115L)
            send(MotionEvent.ACTION_MOVE, downX, targetY - 2f)
            SystemClock.sleep(115L)
            send(MotionEvent.ACTION_MOVE, downX, targetY)
            SystemClock.sleep(650L)
            send(MotionEvent.ACTION_UP, downX, targetY)
            released = true
        } finally {
            // A failed assertion must not leave an active pointer for subsequent device tests.
            if (!released) runCatching { send(MotionEvent.ACTION_CANCEL, downX, targetY) }
        }
    }

    private fun injectSlowPanAndReturn(x: Float, y: Float, step: Float, onCrossing: () -> Unit) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val downTime = SystemClock.uptimeMillis()
        var released = false
        fun send(action: Int, screenY: Float) {
            val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val coords = MotionEvent.PointerCoords().apply { this.x = x; this.y = screenY; pressure = 1f; size = 0.1f }
            val event = MotionEvent.obtain(
                downTime, SystemClock.uptimeMillis(), action, 1, arrayOf(props), arrayOf(coords),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            try { assertTrue("Slow pan input $action rejected", automation.injectInputEvent(event, true)) }
            finally { event.recycle() }
        }
        try {
            send(MotionEvent.ACTION_DOWN, y)
            for (i in 1..8) { SystemClock.sleep(240L); send(MotionEvent.ACTION_MOVE, y - i * step) }
            SystemClock.sleep(130L)
            onCrossing()
            for (i in 7 downTo 0) { SystemClock.sleep(240L); send(MotionEvent.ACTION_MOVE, y - i * step) }
            SystemClock.sleep(120L)
            send(MotionEvent.ACTION_UP, y)
            released = true
        } finally {
            if (!released) runCatching { send(MotionEvent.ACTION_CANCEL, y) }
        }
    }

    private fun seedLongInkNote(fixture: DeviceTestFixture, testId: String): Long {
        val noteId = fixture.seedMultiPageNote(TestRun.runId, testId, "History A cached HIGH trace", 12)
        val pages = BranchPageContentStore(
            fixture.context, fixture.fileStore, PageMetadataStore(fixture.fileStore, ProtoBuf), ProtoBuf,
        )
        val pageContents = pages.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        val strokes = (0 until 36).map { index ->
            val page = pageContents[index / 3]
            val y = 180f + (index % 3) * 300f
            StrokeData(
                id = index + 1,
                points = listOf(PointData(120f, y, 1f, 0L), PointData(680f, y + 50f, 1f, 120L)),
                color = 0x880000C0.toInt(), width = 9f, toolType = 0,
                pageIndex = page.pageIndex, pageId = page.pageId,
                coordinateSpace = StrokeCoordinateSpace.PageLocal,
            )
        }
        StrokeBranchStore(fixture.fileStore, StrokeManager(), ProtoBuf)
            .writeSnapshot(noteId, DEFAULT_NOTE_BRANCH_ID, strokes)
        assertEquals(36, fixture.strokeCount(noteId))
        return noteId
    }
}
