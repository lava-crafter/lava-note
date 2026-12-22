// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * With a tool settings panel open, the first stroke on the page is drawn and closes the panel. The touches are
 * injected through the window manager, so they meet the panel's popup window the way a real pen does; Compose
 * test input would bypass it. Also checks that undo and redo follow the history on the real canvas.
 */
@LargeTest
class MainActivityToolPanelFirstStrokeE2eTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @org.junit.Before fun prepareRequestedOrientation() {
        com.lavacrafter.notes.prepareUiPhase2Orientation()
        composeRule.waitForIdle()
        com.lavacrafter.notes.assertUiPhase2Orientation()
    }

    @org.junit.After fun verifyRequestedOrientation() {
        com.lavacrafter.notes.assertUiPhase2Orientation()
    }

    @Test
    fun firstStrokeWithThePenPanelOpenIsDrawnAndClosesThePanel() {
        val fixture = DeviceTestFixture()
        val testId = "TOOL-PANEL-FIRST-STROKE-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Tool panel first stroke note")
        val surface = openNote(noteId)

        composeRule.onNodeWithTag(AutomationTags.canvasActionUndo).assertIsNotEnabled()
        composeRule.onNodeWithTag(AutomationTags.canvasActionRedo).assertIsNotEnabled()

        // The pen is already selected, so one tap opens its panel.
        composeRule.onNodeWithTag(AutomationTags.canvasActionPen).performScrollTo().performClick()
        composeRule.waitUntil(5_000L) { penPanelShown() }

        // Clear of the panel: a card under the toolbar, or below 600dp a sheet along the bottom edge.
        val sheet = composeRule.activity.resources.configuration.screenWidthDp < 600
        val y = surface.top + surface.height * (if (sheet) 0.4f else 0.8f)
        injectStylusPath(
            listOf(
                screenPoint(Offset(surface.center.x - 80f, y)),
                screenPoint(Offset(surface.center.x, y + 20f)),
                screenPoint(Offset(surface.center.x + 80f, y)),
            ),
        )

        composeRule.waitUntil(5_000L) { !penPanelShown() }
        composeRule.waitUntil(15_000L) { runCatching { fixture.strokeCount(noteId) }.getOrDefault(0) == 1 }
        assertEquals(1, fixture.strokeCount(noteId))

        composeRule.waitUntil(5_000L) { enabled(AutomationTags.canvasActionUndo) }
        composeRule.onNodeWithTag(AutomationTags.canvasActionRedo).assertIsNotEnabled()

        composeRule.onNodeWithTag(AutomationTags.canvasActionUndo).performScrollTo().performClick()
        composeRule.waitUntil(5_000L) { enabled(AutomationTags.canvasActionRedo) }
        composeRule.onNodeWithTag(AutomationTags.canvasActionUndo).assertIsNotEnabled()
        composeRule.waitUntil(15_000L) { runCatching { fixture.strokeCount(noteId) }.getOrDefault(-1) == 0 }

        composeRule.onNodeWithTag(AutomationTags.canvasActionRedo).performScrollTo().performClick()
        composeRule.waitUntil(5_000L) { enabled(AutomationTags.canvasActionUndo) }
        composeRule.onNodeWithTag(AutomationTags.canvasActionRedo).assertIsNotEnabled()
        composeRule.waitUntil(15_000L) { runCatching { fixture.strokeCount(noteId) }.getOrDefault(0) == 1 }
    }

    private fun openNote(noteId: Long): Rect {
        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(text(R.string.canvas_note_loading)).fetchSemanticsNodes().isEmpty()
        }
        return composeRule.onAllNodesWithTag("canvas-surface")[0].fetchSemanticsNode().boundsInRoot
    }

    private fun penPanelShown(): Boolean =
        composeRule.onAllNodesWithTag("pen-preset-add").fetchSemanticsNodes().isNotEmpty()

    private fun enabled(tag: String): Boolean = runCatching {
        composeRule.onNodeWithTag(tag).assertIsEnabled()
    }.isSuccess

    private fun injectStylusPath(points: List<Offset>) {
        require(points.size >= 2)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val downTime = SystemClock.uptimeMillis()
        points.forEachIndexed { index, point ->
            val action = when (index) {
                0 -> MotionEvent.ACTION_DOWN
                points.lastIndex -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val event = stylusEvent(downTime, downTime + index * 16L, action, point)
            try {
                assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
        composeRule.waitForIdle()
    }

    private fun stylusEvent(downTime: Long, eventTime: Long, action: Int, point: Offset): MotionEvent {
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
        return MotionEvent.obtain(
            downTime, eventTime, action, 1, arrayOf(properties), arrayOf(coordinates),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0,
        )
    }

    private fun screenPoint(pointInRoot: Offset): Offset {
        val location = IntArray(2)
        composeRule.activity.window.decorView.getLocationOnScreen(location)
        return Offset(location[0] + pointInRoot.x, location[1] + pointInRoot.y)
    }

    private fun text(resourceId: Int): String = composeRule.activity.getString(resourceId)
}
