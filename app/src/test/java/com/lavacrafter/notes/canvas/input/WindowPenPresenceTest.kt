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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WindowPenPresenceTest {
    private val pen = WindowPenPresence { false }

    @Test
    fun theWholeHandThatEndsTheHoverBelongsToThePen() {
        send(MotionEvent.ACTION_HOVER_ENTER, 10, PEN)
        send(MotionEvent.ACTION_HOVER_EXIT, 40, PEN)
        send(MotionEvent.ACTION_DOWN, 40, FINGER)
        assertTrue(pen.ownsFinger(40))
        // More of the hand, however late, while the first of it still lies there.
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 900, FINGER, FINGER)
        assertTrue(pen.ownsFinger(900))
        send(MotionEvent.ACTION_UP, 1_000, FINGER)
        send(MotionEvent.ACTION_DOWN, 1_200, FINGER)
        assertFalse(pen.ownsFinger(1_200))
    }

    @Test
    fun aHandThatLiftsAndLandsAgainAtOnceStillBelongsToThePen() {
        send(MotionEvent.ACTION_HOVER_ENTER, 10, PEN)
        send(MotionEvent.ACTION_HOVER_EXIT, 40, PEN)
        send(MotionEvent.ACTION_DOWN, 40, FINGER)
        send(MotionEvent.ACTION_CANCEL, 50, FINGER)
        assertTrue(pen.ownsFinger(60))
        assertFalse(pen.ownsFinger(200))
    }

    @Test
    fun theEndOfAFingersStreamIsNotThePens() {
        send(MotionEvent.ACTION_DOWN, 10, PEN)
        send(MotionEvent.ACTION_CANCEL, 20, FINGER)
        assertTrue(pen.ownsFinger(500))
        send(MotionEvent.ACTION_UP, 600, PEN)
        assertFalse(pen.ownsFinger(800))
    }

    @Test
    fun aCancelEndsThePenBehindAFingerInTheSameStream() {
        send(MotionEvent.ACTION_DOWN, 10, FINGER)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 20, FINGER, PEN)
        assertTrue(pen.ownsFinger(300))
        send(MotionEvent.ACTION_CANCEL, 400, FINGER, PEN)
        assertFalse(pen.ownsFinger(600))
    }

    private fun send(action: Int, at: Long, vararg tools: Int) {
        val event = MotionEvent.obtain(
            at, at, action, tools.size,
            Array(tools.size) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = tools[i] } },
            Array(tools.size) { MotionEvent.PointerCoords() },
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
        pen.onWindowEvent(event)
        event.recycle()
    }

    private companion object {
        const val PEN = MotionEvent.TOOL_TYPE_STYLUS
        const val FINGER = MotionEvent.TOOL_TYPE_FINGER
    }
}
