// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.view.InputDevice
import android.view.MotionEvent
import android.view.VelocityTracker
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FrameworkVelocityTrackerDeviceTest {
    @Test
    fun batchedMonotonicMovementProducesForwardVelocity() {
        val tracker = VelocityTracker.obtain()
        try {
            tracker.addMovement(event(0L, MotionEvent.ACTION_DOWN, 0f))
            tracker.addMovement(batchedMove(16L to 16f, 32L to 32f, 48L to 48f))

            tracker.computeCurrentVelocity(1_000)

            assertTrue("Expected forward velocity, was ${tracker.xVelocity}", tracker.xVelocity > 0f)
        } finally {
            tracker.recycle()
        }
    }

    @Test
    fun sparseDeliveryWithHistoricalMovementDoesNotReverseFlingDirection() {
        val tracker = VelocityTracker.obtain()
        try {
            tracker.addMovement(event(0L, MotionEvent.ACTION_DOWN, 0f))
            tracker.addMovement(batchedMove(16L to 12f, 32L to 28f, 48L to 48f))
            tracker.addMovement(batchedMove(64L to 68f, 80L to 92f, 96L to 120f))

            tracker.computeCurrentVelocity(1_000)

            assertTrue("Monotonic movement must not reverse, was ${tracker.xVelocity}", tracker.xVelocity > 0f)
        } finally {
            tracker.recycle()
        }
    }

    @Test
    fun intentionalReversalProducesNewDirectionVelocity() {
        val tracker = VelocityTracker.obtain()
        try {
            tracker.addMovement(event(0L, MotionEvent.ACTION_DOWN, 0f))
            tracker.addMovement(batchedMove(16L to 48f, 32L to 96f, 48L to 144f))
            tracker.addMovement(batchedMove(64L to 112f, 80L to 64f, 96L to 0f))

            tracker.computeCurrentVelocity(1_000)

            assertTrue("Expected reversal velocity, was ${tracker.xVelocity}", tracker.xVelocity < 0f)
        } finally {
            tracker.recycle()
        }
    }

    private fun batchedMove(vararg samples: Pair<Long, Float>): MotionEvent {
        require(samples.isNotEmpty())
        val event = event(samples.first().first, MotionEvent.ACTION_MOVE, samples.first().second)
        samples.drop(1).forEach { (eventTime, x) ->
            event.addBatch(eventTime, arrayOf(pointerCoords(x)), 0)
        }
        return event
    }

    private fun event(eventTime: Long, action: Int, x: Float): MotionEvent = MotionEvent.obtain(
        0L,
        eventTime,
        action,
        1,
        arrayOf(MotionEvent.PointerProperties().apply { id = POINTER_ID; toolType = MotionEvent.TOOL_TYPE_FINGER }),
        arrayOf(pointerCoords(x)),
        0,
        0,
        1f,
        1f,
        0,
        0,
        InputDevice.SOURCE_TOUCHSCREEN,
        0,
    )

    private fun pointerCoords(x: Float) = MotionEvent.PointerCoords().apply {
        this.x = x
        pressure = 1f
        size = 0.1f
    }

    private companion object {
        const val POINTER_ID = 7
    }
}
