// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.view.MotionEvent
import android.view.InputDevice
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasInputTerminationTest {
    @Test
    fun cancelAndFlaggedReleasesAreCanceledTerminations() {
        assertTrue(event(MotionEvent.ACTION_CANCEL).isCanceledTermination())
        assertTrue(event(MotionEvent.ACTION_UP, MotionEvent.FLAG_CANCELED).isCanceledTermination())
        assertTrue(event(MotionEvent.ACTION_POINTER_UP, MotionEvent.FLAG_CANCELED).isCanceledTermination())
    }

    @Test
    fun ordinaryMovesAndReleasesAreNotCanceledTerminations() {
        assertFalse(event(MotionEvent.ACTION_MOVE).isCanceledTermination())
        assertFalse(event(MotionEvent.ACTION_UP).isCanceledTermination())
        assertFalse(event(MotionEvent.ACTION_POINTER_UP).isCanceledTermination())
    }

    private fun event(action: Int, flags: Int = 0): MotionEvent = MotionEvent.obtain(
        0L,
        1L,
        action,
        1,
        arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        }),
        arrayOf(MotionEvent.PointerCoords().apply {
            x = 0f
            y = 0f
            pressure = 1f
            size = 0.1f
        }),
        0,
        0,
        1f,
        1f,
        0,
        0,
        InputDevice.SOURCE_TOUCHSCREEN,
        flags,
    )
}
