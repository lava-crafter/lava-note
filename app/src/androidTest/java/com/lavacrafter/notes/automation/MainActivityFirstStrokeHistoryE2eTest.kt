// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.ink.history.HistoryRenderDebugDiagnostics
import com.lavacrafter.notes.ink.history.HistoryRenderTraceEvent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The first stroke on a page that is not the last one makes the page demand re-read the saved page. That must not
 * drop the page's HIGH history tiles, least of all while the next stroke is already being written.
 *
 * No Compose rule: its test clock holds the page demand until the test idles, and this is a matter of timing.
 */
@LargeTest
class MainActivityFirstStrokeHistoryE2eTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun firstStrokeOnAnEarlierPageKeepsHistoryTiles() {
        val fixture = DeviceTestFixture()
        val preferences = AppPreferences(fixture.context)
        val stylusOnly = runBlocking { preferences.isStylusOnly.first() }
        runBlocking { preferences.setStylusOnly(true) }
        val evicted = try {
            PAUSES_MS.mapIndexed { index, pause -> evictedFrames(fixture, index, pause) }
        } finally {
            runBlocking { preferences.setStylusOnly(stylusOnly) }
        }
        Log.i(TAG, "evicted frames by pause ${PAUSES_MS.zip(evicted)}")
        assertEquals("frames without any HIGH tile, by pause before the second stroke", PAUSES_MS.map { it to 0 }, PAUSES_MS.zip(evicted))
    }

    /** A fresh note each time: only the first stroke on a page since the note opened triggers the re-read. */
    private fun evictedFrames(fixture: DeviceTestFixture, round: Int, pauseMs: Long): Int {
        val testId = "FIRST-STROKE-HISTORY-$round"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedMultiPageNote(TestRun.runId, testId, "First stroke $round", pageCount = 3)
        val rows = fixture.seedStrokes(noteId, zigzags(bottom = 900f))
        fixture.seedStrokes(noteId, zigzags(bottom = 400f), firstId = 7_101 + rows, pageIndex = 1)
        val intent = Intent(fixture.context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        return ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            tapTag(scenario, "library-entry:note:$noteId")
            SystemClock.sleep(5_000L)
            var center = Offset.Zero
            scenario.onActivity { activity ->
                val root = activity.window.decorView
                val at = IntArray(2).also(root::getLocationOnScreen)
                center = Offset(at[0] + root.width / 2f, at[1] + root.height / 2f)
            }
            HistoryRenderDebugDiagnostics.startShortTraceForNote(noteId)
            val start = SystemClock.uptimeMillis()
            stylusStroke(center, moves = 12)
            val firstUp = SystemClock.uptimeMillis() - start
            SystemClock.sleep(pauseMs)
            stylusStroke(center + Offset(0f, 40f), moves = 50)
            val secondUp = SystemClock.uptimeMillis() - start
            SystemClock.sleep(2_500L)
            val events = HistoryRenderDebugDiagnostics.shortTraceForNote(noteId)
            val frames = events.filter { it.kind == "FRAME_CHANGE" && it.tiles.isNotEmpty() }
            Log.i(TAG, "round=$round pause=$pauseMs firstUp=$firstUp secondUp=$secondUp frames=${frames.size}")
            frames.forEach { event ->
                Log.i(TAG, "round=$round t=${event.observedUptimeMs - start} evicted=${event.evicted()} " +
                    "current=${event.tiles.count { it.inCurrent }} src=${event.tiles.groupingBy { it.drawnSource }.eachCount()} " +
                    "rev=${event.tiles.map { it.contentIdentity.contentRevision }.distinct()}")
            }
            assertTrue("the trace is full and may have dropped frames", events.size < 128)
            assertTrue("the note never showed HIGH tiles", frames.any { !it.evicted() })
            assertEquals("both strokes were written", rows + zigzags(bottom = 400f).size + 2, fixture.strokeCount(noteId))
            frames.count { it.evicted() }
        }
    }

    private fun HistoryRenderTraceEvent.evicted(): Boolean =
        tiles.none { it.inCurrent || it.drawnSource.contains("HIGH") }

    private fun zigzags(bottom: Float): List<List<Offset>> = buildList {
        var y = 120f
        while (y < bottom) {
            var x = 80f
            while (x < 700f) {
                add((0..8).map { step -> Offset(x + step * 9f, y + if (step % 2 == 0) 0f else 10f) })
                x += 95f
            }
            y += 22f
        }
    }

    private fun tapTag(scenario: ActivityScenario<MainActivity>, tag: String) {
        val deadline = SystemClock.uptimeMillis() + 20_000L
        while (SystemClock.uptimeMillis() < deadline) {
            var point: Offset? = null
            scenario.onActivity { point = centerOf(it.window.decorView, tag) }
            point?.let { target ->
                val down = SystemClock.uptimeMillis()
                send(down, MotionEvent.ACTION_DOWN, target, MotionEvent.TOOL_TYPE_FINGER)
                SystemClock.sleep(50L)
                send(down, MotionEvent.ACTION_UP, target, MotionEvent.TOOL_TYPE_FINGER)
                return
            }
            SystemClock.sleep(250L)
        }
        throw AssertionError("$tag is not on screen")
    }

    private fun centerOf(view: View, tag: String): Offset? {
        if (view is ViewRootForTest) {
            val node = view.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
                .firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
            if (node != null) {
                val at = IntArray(2).also(view::getLocationOnScreen)
                return node.boundsInRoot.center + Offset(at[0].toFloat(), at[1].toFloat())
            }
        }
        return (view as? ViewGroup)?.let { group ->
            (0 until group.childCount).firstNotNullOfOrNull { centerOf(group.getChildAt(it), tag) }
        }
    }

    private fun stylusStroke(from: Offset, moves: Int) {
        val down = SystemClock.uptimeMillis()
        send(down, MotionEvent.ACTION_DOWN, from, MotionEvent.TOOL_TYPE_STYLUS)
        for (step in 1..moves) {
            SystemClock.sleep(12L)
            send(down, MotionEvent.ACTION_MOVE, from + Offset(step * 3f, 0f), MotionEvent.TOOL_TYPE_STYLUS)
        }
        send(down, MotionEvent.ACTION_UP, from + Offset(moves * 3f, 0f), MotionEvent.TOOL_TYPE_STYLUS)
    }

    private fun send(downTime: Long, action: Int, point: Offset, tool: Int) {
        val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = tool }
        val coordinates = MotionEvent.PointerCoords().apply {
            x = point.x
            y = point.y
            pressure = if (action == MotionEvent.ACTION_UP) 0f else 0.7f
            size = 0.1f
        }
        val source = if (tool == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, arrayOf(properties),
            arrayOf(coordinates), 0, 0, 1f, 1f, 0, 0, source, 0)
        try {
            assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true))
        } finally {
            event.recycle()
        }
    }

    private companion object {
        const val TAG = "FirstStrokeHistoryE2e"
        val PAUSES_MS = listOf(40L, 80L, 120L, 200L, 400L, 40L, 80L, 120L)
    }
}
