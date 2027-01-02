// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.view.InputDevice
import android.view.MotionEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a canvas takes from a finger while the pen is on the page beside it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PenHandStreamTest {
    private val pen = WindowPenPresence { false }
    private val stream = PenHandStream(pen)

    @Test
    fun theHandOfAPenOnTheOtherPageIsRefusedToItsEnd() {
        window(MotionEvent.ACTION_HOVER_ENTER, 10, PEN)
        assertTrue(finger(MotionEvent.ACTION_DOWN, 20))
        window(MotionEvent.ACTION_HOVER_EXIT, 30, PEN)
        assertTrue(finger(MotionEvent.ACTION_MOVE, 900))
        assertTrue(finger(MotionEvent.ACTION_UP, 1_000))
        assertFalse("over with its end", stream.active)
        assertFalse(finger(MotionEvent.ACTION_DOWN, 1_200))
    }

    @Test
    fun aScrollThatBeganBeforeThePenCameGoesOn() {
        assertFalse(finger(MotionEvent.ACTION_DOWN, 10))
        window(MotionEvent.ACTION_HOVER_ENTER, 20, PEN)
        assertFalse(finger(MotionEvent.ACTION_MOVE, 30))
    }

    @Test
    fun aSinglePageAndThePenItselfAreLeftAlone() {
        window(MotionEvent.ACTION_HOVER_ENTER, 10, PEN)
        assertFalse(finger(MotionEvent.ACTION_DOWN, 20, split = false))
        stream.onEvent(event(MotionEvent.ACTION_DOWN, 30, PEN), besideAnotherPage = true, ofPen = true)
        assertFalse(stream.active)
    }

    /** As the activity and then the canvas get it; whether the canvas refuses it. */
    private fun finger(action: Int, at: Long, split: Boolean = true): Boolean {
        val event = event(action, at, MotionEvent.TOOL_TYPE_FINGER)
        pen.onWindowEvent(event)
        stream.onEvent(event, besideAnotherPage = split, ofPen = false)
        return stream.active.also { stream.afterEvent(event) }
    }

    private fun window(action: Int, at: Long, tool: Int) = pen.onWindowEvent(event(action, at, tool))

    private fun event(action: Int, at: Long, tool: Int): MotionEvent = MotionEvent.obtain(
        at, at, action, 1,
        arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool }),
        arrayOf(MotionEvent.PointerCoords()),
        0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
    )

    private companion object {
        const val PEN = MotionEvent.TOOL_TYPE_STYLUS
    }
}
