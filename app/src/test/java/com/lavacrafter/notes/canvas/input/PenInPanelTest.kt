// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PenInPanelTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private val pen = WindowPenPresence { false }
    private var open by mutableStateOf(true)

    @Test
    fun aPenOnThePanelCountsUntilItLeavesOrThePanelCloses() {
        compose.setContent { if (open) Box(Modifier.fillMaxSize().penCountsInWindowBelow(pen)) }
        send(MotionEvent.ACTION_DOWN, 10, MotionEvent.TOOL_TYPE_FINGER)
        send(MotionEvent.ACTION_UP, 20, MotionEvent.TOOL_TYPE_FINGER)
        compose.runOnIdle { assertFalse(pen.ownsFinger(30)) }

        send(MotionEvent.ACTION_DOWN, 1_000, MotionEvent.TOOL_TYPE_STYLUS)
        send(MotionEvent.ACTION_MOVE, 1_500, MotionEvent.TOOL_TYPE_STYLUS)
        compose.runOnIdle { assertTrue(pen.ownsFinger(1_500)) }
        send(MotionEvent.ACTION_UP, 1_600, MotionEvent.TOOL_TYPE_STYLUS)
        compose.runOnIdle { assertFalse(pen.ownsFinger(2_000)) }

        send(MotionEvent.ACTION_DOWN, 3_000, MotionEvent.TOOL_TYPE_STYLUS)
        compose.runOnIdle { assertTrue(pen.ownsFinger(3_500)) }
        compose.runOnIdle { open = false }
        compose.runOnIdle { assertFalse("not kept by a panel that is gone", pen.ownsFinger(3_500)) }
    }

    @Test
    fun aPanelThatClosesAfterThePenLeftItDoesNotForgetThePenOnThePage() {
        compose.setContent { if (open) Box(Modifier.fillMaxSize().penCountsInWindowBelow(pen)) }
        send(MotionEvent.ACTION_DOWN, 1_000, MotionEvent.TOOL_TYPE_STYLUS)
        send(MotionEvent.ACTION_UP, 1_100, MotionEvent.TOOL_TYPE_STYLUS)
        compose.runOnIdle {
            pen.onWindowEvent(event(MotionEvent.ACTION_DOWN, 1_200, MotionEvent.TOOL_TYPE_STYLUS))
            open = false
        }
        compose.runOnIdle { assertTrue(pen.ownsFinger(2_000)) }
    }

    private fun send(action: Int, at: Long, tool: Int) = compose.runOnIdle {
        compose.activity.window.decorView.dispatchTouchEvent(event(action, at, tool))
    }

    private fun event(action: Int, at: Long, tool: Int): MotionEvent = MotionEvent.obtain(
        at, at, action, 1,
        arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool }),
        arrayOf(MotionEvent.PointerCoords().apply { x = 100f; y = 200f; pressure = 1f; size = 0.1f }),
        0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
    )
}
