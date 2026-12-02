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
class PalmInputPolicyTest {
    @Test fun stylusAndEraserAreNeverPalmLike() {
        assertFalse(PalmInputPolicy.isPalmLike(event(MotionEvent.TOOL_TYPE_STYLUS, 160f, 160f, 1f), 0, isSamsungSpenLike = { false }))
        assertFalse(PalmInputPolicy.isPalmLike(event(MotionEvent.TOOL_TYPE_ERASER, 160f, 160f, 1f), 0, isSamsungSpenLike = { false }))
    }

    @Test fun invalidPointerIndexIsNotPalmLike() {
        assertFalse(PalmInputPolicy.isPalmLike(event(), 1, isSamsungSpenLike = { false }))
    }

    @Test fun largeContactMetricsArePalmLike() {
        assertTrue(PalmInputPolicy.isPalmLike(event(touchMajor = 140f), 0, isSamsungSpenLike = { false }))
        assertTrue(PalmInputPolicy.isPalmLike(event(toolMajor = 140f), 0, isSamsungSpenLike = { false }))
        assertTrue(PalmInputPolicy.isPalmLike(event(touchMajor = 40f, size = 0.13f), 0, isSamsungSpenLike = { false }))
    }

    @Test fun ordinaryFingerIsNotPalmLikeAndThresholdsAreInclusive() {
        assertFalse(PalmInputPolicy.isPalmLike(event(touchMajor = 39f, size = 0.129f), 0, isSamsungSpenLike = { false }))
        assertTrue(PalmInputPolicy.isPalmLike(event(size = 0.8f), 0, isSamsungSpenLike = { false }))
    }

    @Test fun elongatedHandEdgeIsRejectedButMissingMinorAxisIsAllowed() {
        assertTrue(PalmInputPolicy.isPalmLike(event(touchMajor = 48f, touchMinor = 10f), 0, { false }))
        assertFalse(PalmInputPolicy.isPalmLike(event(touchMajor = 48f, touchMinor = 28f), 0, { false }))
        assertFalse(PalmInputPolicy.isPalmLike(event(touchMajor = 48f, touchMinor = 0f), 0, { false }))
    }

    private fun event(
        toolType: Int = MotionEvent.TOOL_TYPE_FINGER,
        touchMajor: Float = 0f,
        toolMajor: Float = 0f,
        size: Float = 0.1f,
        touchMinor: Float = 0f,
    ): MotionEvent {
        val properties = arrayOf(MotionEvent.PointerProperties().apply { id = 0; this.toolType = toolType })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            x = 0f
            y = 0f
            pressure = 1f
            this.size = size
            this.touchMajor = touchMajor
            this.touchMinor = touchMinor
            this.toolMajor = toolMajor
        })
        return MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 1, properties, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    }
}
