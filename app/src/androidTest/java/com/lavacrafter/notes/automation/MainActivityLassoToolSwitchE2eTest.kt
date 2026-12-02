// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.performClick
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.R
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.SelectionOverlayView
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@LargeTest
class MainActivityLassoToolSwitchE2eTest {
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
    fun firstStylusStrokeIsPersistedAfterUsingLassoAndSwitchingToPen() {
        val fixture = DeviceTestFixture()
        val testId = "LASSO-TO-PEN-FIRST-STROKE-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Lasso tool switch note")

        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(text(R.string.canvas_note_loading)).fetchSemanticsNodes().isEmpty()
        }
        val center = composeRule.onAllNodesWithTag("canvas-surface")[0]
            .fetchSemanticsNode().boundsInRoot.center
            .let(::screenPoint)

        composeRule.onNodeWithContentDescription(text(R.string.canvas_tool_lasso)).performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.runOnUiThread {
                findSelectionOverlayView(composeRule.activity.window.decorView) != null
            }
        }
        injectStylusPath(
            listOf(
                Offset(center.x - 90f, center.y - 70f),
                Offset(center.x + 90f, center.y - 70f),
                Offset(center.x + 90f, center.y + 70f),
                Offset(center.x - 90f, center.y + 70f),
                Offset(center.x - 90f, center.y - 70f),
            )
        )

        // A real S Pen emits hover events between gestures. Keep that hover stream
        // active across the tool change so the test catches stale lasso ownership.
        injectStylusHover(center, MotionEvent.ACTION_HOVER_ENTER)
        injectStylusHover(Offset(center.x + 8f, center.y + 4f), MotionEvent.ACTION_HOVER_MOVE)

        composeRule.onNodeWithTag("canvas-action-pen")
            .performClick()
            .assertIsSelected()
        composeRule.runOnUiThread {
            val overlay = findSelectionOverlayView(composeRule.activity.window.decorView)
            assertTrue(
                "Lasso overlay must not be able to intercept the first pen DOWN",
                overlay == null || (!overlay.isShown && !overlay.isClickable),
            )
        }
        injectStylusHover(Offset(center.x + 12f, center.y + 8f), MotionEvent.ACTION_HOVER_MOVE)
        injectStylusHover(Offset(center.x + 12f, center.y + 8f), MotionEvent.ACTION_HOVER_EXIT)
        injectStylusPath(
            listOf(
                Offset(center.x - 60f, center.y),
                Offset(center.x, center.y + 20f),
                Offset(center.x + 60f, center.y),
            )
        )

        composeRule.waitUntil(15_000L) {
            runCatching { fixture.strokeCount(noteId) }.getOrDefault(0) == 1
        }
        assertTrue(fixture.strokeCount(noteId) == 1)
    }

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

    private fun injectStylusHover(point: Offset, action: Int) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val eventTime = SystemClock.uptimeMillis()
        val event = stylusEvent(eventTime, eventTime, action, point)
        try {
            assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true))
        } finally {
            event.recycle()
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
            downTime,
            eventTime,
            action,
            1,
            arrayOf(properties),
            arrayOf(coordinates),
            0,
            0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_STYLUS,
            0,
        )
    }

    private fun screenPoint(pointInRoot: Offset): Offset {
        val location = IntArray(2)
        composeRule.activity.window.decorView.getLocationOnScreen(location)
        return Offset(location[0] + pointInRoot.x, location[1] + pointInRoot.y)
    }

    private fun findSelectionOverlayView(root: View): SelectionOverlayView? {
        if (root is SelectionOverlayView) return root
        if (root !is ViewGroup) return null
        for (index in 0 until root.childCount) {
            findSelectionOverlayView(root.getChildAt(index))?.let { return it }
        }
        return null
    }

    private fun text(resourceId: Int): String = composeRule.activity.getString(resourceId)
}
