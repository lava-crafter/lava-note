// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.AppPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The eraser sweep and gesture undo on the real input path: one fast eraser stroke whose samples are far apart
 * crosses thin strokes between them. All must be erased, and one undo must bring all of them back (the gesture is one
 * step, although its hits are merged into that step only once).
 */
@LargeTest
class MainActivityEraserSweepE2eTest {
    @get:Rule
    val composeRule = createFreshMainActivityComposeRule()

    private var originalStylusOnly: Boolean? = null

    @After
    fun restoreStylusOnlyPreference() {
        originalStylusOnly?.let { original -> runBlocking { AppPreferences(composeRule.activity).setStylusOnly(original) } }
    }

    @Test
    fun aFastEraserStrokeErasesEveryThinStrokeItCrossesAndOneUndoRestoresThem() {
        val fixture = DeviceTestFixture()
        fixture.reset(TestRun.runId, "P10-W4-ERASER-SWEEP")
        val preferences = AppPreferences(fixture.context)
        originalStylusOnly = runBlocking { preferences.isStylusOnly.first() }
        runBlocking { preferences.setStylusOnly(true) }
        val noteId = fixture.seedMultiPageNote(TestRun.runId, "P10-W4-ERASER-SWEEP", "Eraser sweep", pageCount = 1)
        // Twelve thin vertical strokes, 50 units apart.
        fixture.seedStrokes(noteId, (0 until STROKES).map { i ->
            val x = 150f + i * 50f
            listOf(Offset(x, 300f), Offset(x, 500f), Offset(x, 700f))
        }, width = 3f)
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        SystemClock.sleep(2_000L)

        val before = screenshot()
        val (row, runs) = rowWithMostInkRuns(before)
        Log.i(TAG, "row=$row runs=${runs.size} at ${runs.map { it.first }}")
        assertEquals("all seeded strokes visible on one row", STROKES, runs.size)

        composeRule.onNodeWithTag("canvas-action-eraser").performScrollTo().performClick()
        composeRule.waitForIdle()
        // DOWN left of the first stroke, ONE move past the last, UP: the samples are far further apart than the eraser.
        val start = Offset(runs.first().first - 40f, row.toFloat())
        val end = Offset(runs.last().second + 40f, row.toFloat())
        val down = SystemClock.uptimeMillis()
        send(down, MotionEvent.ACTION_DOWN, start)
        send(down, MotionEvent.ACTION_MOVE, end)
        send(down, MotionEvent.ACTION_UP, end)
        composeRule.waitForIdle()
        SystemClock.sleep(1_500L)
        val erased = inkRuns(screenshot(), row)
        Log.i(TAG, "after sweep runs=${erased.size}")
        assertTrue("every stroke between the samples is erased: ${erased.map { it.first }}", erased.isEmpty())

        composeRule.onNodeWithTag("canvas-action-undo").performScrollTo().performClick()
        composeRule.waitForIdle()
        SystemClock.sleep(1_500L)
        val restored = inkRuns(screenshot(), row)
        Log.i(TAG, "after one undo runs=${restored.size}")
        assertEquals("one undo restores the whole gesture", STROKES, restored.size)
    }

    private fun send(downTime: Long, action: Int, point: Offset) {
        SystemClock.sleep(16L)
        val properties = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            x = point.x; y = point.y; pressure = if (action == MotionEvent.ACTION_UP) 0f else 0.7f; size = 0.1f
        })
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, properties, coords, 0, 0, 1f, 1f, 0, 0,
            InputDevice.SOURCE_STYLUS, 0)
        try {
            assertTrue(InstrumentationRegistry.getInstrumentation().uiAutomation.injectInputEvent(event, true))
        } finally {
            event.recycle()
        }
    }

    private fun screenshot(): Bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())

    /** The screen row (below the toolbar band) crossing the most dark runs, and those runs as [start, end] x. */
    private fun rowWithMostInkRuns(bitmap: Bitmap): Pair<Int, List<Pair<Int, Int>>> =
        (bitmap.height / 4 until bitmap.height * 3 / 4 step 8).map { y -> y to inkRuns(bitmap, y) }.maxBy { it.second.size }

    private fun inkRuns(bitmap: Bitmap, y: Int): List<Pair<Int, Int>> {
        val runs = mutableListOf<Pair<Int, Int>>()
        var start = -1
        // The right 400 px hold the floating pen button and page indicator.
        for (x in 0 until bitmap.width - 400) {
            val c = bitmap.getPixel(x, y)
            val dark = (android.graphics.Color.red(c) * 299 + android.graphics.Color.green(c) * 587 + android.graphics.Color.blue(c) * 114) / 1000 < 90
            if (dark && start < 0) start = x
            if (!dark && start >= 0) { runs += start to x; start = -1 }
        }
        return runs
    }

    private companion object {
        const val TAG = "P10EraserSweepE2E"
        const val STROKES = 12
    }
}
