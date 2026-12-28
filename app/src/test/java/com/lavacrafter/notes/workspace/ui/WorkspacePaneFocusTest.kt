// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.canvas.input.PalmInputConfiguration
import com.lavacrafter.notes.canvas.input.WindowStylusSignals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A press on a page focuses its pane and still reaches what was pressed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WorkspacePaneFocusTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aPressFocusesFirstAndStillReachesThePageUnderTheFrame() {
        val events = mutableListOf<String>()
        compose.setContent {
            Box(Modifier.size(200.dp)) {
                Box(Modifier.fillMaxSize().onPressWithin(PalmFilter(null)) { events += "focus" }) {
                    Box(Modifier.fillMaxSize().testTag("page").clickable { events += "page" })
                }
                PaneFocusFrame()
            }
        }
        compose.onNodeWithTag("page").performTouchInput { click(topLeft) }
        compose.runOnIdle { assertEquals(listOf("focus", "page"), events) }
        compose.onNodeWithTag("page").performMouseInput { click(center) }
        compose.runOnIdle { assertEquals(listOf("focus", "page", "focus", "page"), events) }
    }

    @Test
    fun aHandOnThePageWhileThePenWritesBesideItIsNoPress() {
        var presses = 0
        compose.setContent { Box(Modifier.size(200.dp).testTag("page").onPressWithin(rememberPalmFilter(true)) { presses++ }) }
        fun touch() = compose.onNodeWithTag("page").performTouchInput { click(center) }
        // As the activity passes them on.
        fun window(action: Int, tool: Int) = event(action, tool).let { compose.runOnIdle { WindowStylusSignals.dispatch(it) }; it.recycle() }
        fun pen(action: Int) = window(action, MotionEvent.TOOL_TYPE_STYLUS)

        pen(MotionEvent.ACTION_HOVER_ENTER)
        touch()
        pen(MotionEvent.ACTION_HOVER_EXIT)
        pen(MotionEvent.ACTION_DOWN)
        touch()
        // The hand's own stream ends; the pen still writes.
        window(MotionEvent.ACTION_CANCEL, MotionEvent.TOOL_TYPE_FINGER)
        touch()
        compose.runOnIdle { assertEquals(0, presses) }
        pen(MotionEvent.ACTION_UP)
        touch()
        compose.runOnIdle { assertEquals(1, presses) }
    }

    @Test
    fun aPenIsAlwaysMeantAndAPalmIsNot() {
        val filter = PalmFilter(PalmInputConfiguration())
        assertTrue(filter.accepts(event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_FINGER, major = 20f)))
        assertFalse(filter.accepts(event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_FINGER, major = 200f)))
        filter.onPenEvent(event(MotionEvent.ACTION_HOVER_ENTER, MotionEvent.TOOL_TYPE_STYLUS))
        assertFalse(filter.accepts(event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_FINGER, major = 20f)))
        assertTrue(filter.accepts(event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_STYLUS)))
    }

    @Test
    fun aHoverThatTheTouchItselfEndsStillCounts() {
        val filter = PalmFilter(null)
        filter.onPenEvent(event(MotionEvent.ACTION_HOVER_ENTER, MotionEvent.TOOL_TYPE_STYLUS, at = 10L))
        filter.onPenEvent(event(MotionEvent.ACTION_HOVER_EXIT, MotionEvent.TOOL_TYPE_STYLUS, at = 40L))
        assertFalse(filter.accepts(event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_FINGER, at = 40L)))
        assertTrue(filter.accepts(event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_FINGER, at = 90L)))
    }

    private fun event(action: Int, tool: Int, major: Float = 1f, at: Long = 0L): MotionEvent = MotionEvent.obtain(
        at, at, action, 1,
        arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool }),
        arrayOf(MotionEvent.PointerCoords().apply { touchMajor = major; touchMinor = major }),
        0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
    )
}
