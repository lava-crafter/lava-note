// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.graphics.Matrix
import android.view.InputDevice
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LowLatencyTouchDispatcherTest {
    @Test
    fun mapsSelectedPointerLikeLegacyTransformWithoutMutatingRawEvent() {
        val event = multiPointerEvent()
        val legacyEvent = multiPointerEvent()
        val matrixValues = floatArrayOf(2f, 0f, 100f, 0f, -3f, 200f, 0f, 0f, 1f)
        val outPoint = FloatArray(2)

        try {
            legacyEvent.transform(Matrix().apply { setValues(matrixValues) })
            val matrix = Matrix().apply { setValues(matrixValues) }

            val result = requireNotNull(
                mapMotionEventPointerToDocumentPoint(event, 1, matrix, outPoint),
            )

            assertEquals(legacyEvent.getX(1), result.x, 0f)
            assertEquals(legacyEvent.getY(1), result.y, 0f)
            assertEquals(30f, event.getX(1), 0f)
            assertEquals(40f, event.getY(1), 0f)
        } finally {
            legacyEvent.recycle()
            event.recycle()
        }
    }

    @Test
    fun returnsNullWhenTheSelectedPointerIsAbsent() {
        val event = multiPointerEvent()
        try {
            assertNull(mapMotionEventPointerToDocumentPoint(event, -1, Matrix(), FloatArray(2)))
            assertNull(mapMotionEventPointerToDocumentPoint(event, 2, Matrix(), FloatArray(2)))
        } finally {
            event.recycle()
        }
    }

    @Test
    fun realtimeActivityNotificationsAreThrottledButBoundariesAreImmediate() {
        val throttler = RealtimeInputActivityThrottler(intervalMs = 48L)

        assertTrue(throttler.shouldNotify(eventTimeMs = 1_000L, force = true))
        assertFalse(throttler.shouldNotify(eventTimeMs = 1_004L))
        assertFalse(throttler.shouldNotify(eventTimeMs = 1_047L))
        assertTrue(throttler.shouldNotify(eventTimeMs = 1_048L))
        assertTrue(throttler.shouldNotify(eventTimeMs = 1_050L, force = true))

        throttler.reset()
        assertTrue(throttler.shouldNotify(eventTimeMs = 1_051L))
    }

    @Test
    fun activeStylusMoveHotPathRequiresAnUnmodifiedInkStream() {
        assertTrue(
            shouldUseActiveStylusMoveHotPath(
                MotionEvent.ACTION_MOVE,
                activePointerId = 7,
                activeStylusStroke = true,
                buttonState = 0,
            ),
        )
        assertFalse(
            shouldUseActiveStylusMoveHotPath(
                MotionEvent.ACTION_UP,
                activePointerId = 7,
                activeStylusStroke = true,
                buttonState = 0,
            ),
        )
        assertFalse(
            shouldUseActiveStylusMoveHotPath(
                MotionEvent.ACTION_MOVE,
                activePointerId = MotionEvent.INVALID_POINTER_ID,
                activeStylusStroke = true,
                buttonState = 0,
            ),
        )
        assertFalse(
            shouldUseActiveStylusMoveHotPath(
                MotionEvent.ACTION_MOVE,
                activePointerId = 7,
                activeStylusStroke = true,
                buttonState = MotionEvent.BUTTON_STYLUS_PRIMARY,
            ),
        )
    }

    @Test
    fun aNewPrimaryDownReplacesAnUnfinishedInputStream() {
        assertTrue(
            shouldCancelActiveInputBeforeDispatch(
                actionMasked = MotionEvent.ACTION_DOWN,
                activePointerId = 7,
                hasActiveInkStroke = true,
            ),
        )
        assertTrue(
            shouldCancelActiveInputBeforeDispatch(
                actionMasked = MotionEvent.ACTION_DOWN,
                activePointerId = MotionEvent.INVALID_POINTER_ID,
                hasActiveInkStroke = true,
            ),
        )
        assertFalse(
            shouldCancelActiveInputBeforeDispatch(
                actionMasked = MotionEvent.ACTION_POINTER_DOWN,
                activePointerId = 7,
                hasActiveInkStroke = true,
            ),
        )
    }

    @Test
    fun aSecondaryPointerCannotTakeOverAnActiveDrawingStream() {
        assertFalse(
            shouldStartDrawingInput(
                actionMasked = MotionEvent.ACTION_POINTER_DOWN,
                activePointerId = 7,
            ),
        )
        assertTrue(
            shouldStartDrawingInput(
                actionMasked = MotionEvent.ACTION_POINTER_DOWN,
                activePointerId = MotionEvent.INVALID_POINTER_ID,
            ),
        )
        assertTrue(
            shouldStartDrawingInput(
                actionMasked = MotionEvent.ACTION_DOWN,
                activePointerId = MotionEvent.INVALID_POINTER_ID,
            ),
        )
    }

    private fun multiPointerEvent(): MotionEvent {
        val pointerProperties = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 3
                toolType = MotionEvent.TOOL_TYPE_STYLUS
            },
            MotionEvent.PointerProperties().apply {
                id = 7
                toolType = MotionEvent.TOOL_TYPE_STYLUS
            },
        )
        val pointerCoords = arrayOf(
            MotionEvent.PointerCoords().apply {
                x = 10f
                y = 20f
                pressure = 1f
            },
            MotionEvent.PointerCoords().apply {
                x = 30f
                y = 40f
                pressure = 1f
            },
        )
        return MotionEvent.obtain(
            0L,
            10L,
            MotionEvent.ACTION_MOVE,
            2,
            pointerProperties,
            pointerCoords,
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
}
