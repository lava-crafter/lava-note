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
class StylusPresenceTrackerTest {
    @Test fun hoverEnterAndMoveKeepStylusPresentUntilHoverExit() {
        val tracker = tracker()

        tracker.onMotionEvent(event(MotionEvent.ACTION_HOVER_ENTER, MotionEvent.TOOL_TYPE_STYLUS))
        assertTrue(tracker.stylusPresent)

        tracker.onMotionEvent(event(MotionEvent.ACTION_HOVER_MOVE, MotionEvent.TOOL_TYPE_STYLUS))
        assertTrue(tracker.stylusPresent)

        tracker.onMotionEvent(event(MotionEvent.ACTION_HOVER_EXIT, MotionEvent.TOOL_TYPE_STYLUS))
        assertFalse(tracker.stylusPresent)
    }

    @Test fun stylusContactIsRemovedOnUpAndCancel() {
        val tracker = tracker()

        tracker.onMotionEvent(event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_STYLUS))
        assertTrue(tracker.stylusPresent)

        tracker.onMotionEvent(event(MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_STYLUS))
        assertFalse(tracker.stylusPresent)

        tracker.onMotionEvent(event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_STYLUS))
        tracker.onMotionEvent(event(MotionEvent.ACTION_CANCEL, MotionEvent.TOOL_TYPE_STYLUS))
        assertFalse(tracker.stylusPresent)
    }

    @Test fun tipDownSupersedesMissingHoverExit() {
        val tracker = tracker()
        tracker.onMotionEvent(event(MotionEvent.ACTION_HOVER_ENTER, MotionEvent.TOOL_TYPE_STYLUS))
        tracker.onMotionEvent(event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_STYLUS))
        tracker.onMotionEvent(event(MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_STYLUS))

        assertFalse(tracker.stylusPresent)
    }

    @Test fun cancelClearsHoverAndContactPresence() {
        val tracker = tracker()
        tracker.onMotionEvent(event(MotionEvent.ACTION_HOVER_ENTER, MotionEvent.TOOL_TYPE_STYLUS))
        tracker.onMotionEvent(event(MotionEvent.ACTION_CANCEL, MotionEvent.TOOL_TYPE_STYLUS))

        assertFalse(tracker.stylusPresent)
    }

    @Test fun pointerUpRemovesOnlyTheLiftedStylusContact() {
        val tracker = tracker()

        tracker.onMotionEvent(event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_STYLUS, pointerIds = intArrayOf(3)))
        tracker.onMotionEvent(
            event(
                MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                MotionEvent.TOOL_TYPE_STYLUS,
                MotionEvent.TOOL_TYPE_STYLUS,
                pointerIds = intArrayOf(3, 5),
            ),
        )
        tracker.onMotionEvent(
            event(
                MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                MotionEvent.TOOL_TYPE_STYLUS,
                MotionEvent.TOOL_TYPE_STYLUS,
                pointerIds = intArrayOf(3, 5),
            ),
        )

        assertTrue(tracker.stylusPresent)

        tracker.onMotionEvent(event(MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_STYLUS, pointerIds = intArrayOf(3)))
        assertFalse(tracker.stylusPresent)
    }

    @Test fun eraserContactIsStylusPresence() {
        val tracker = tracker()

        tracker.onMotionEvent(event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_ERASER))

        assertTrue(tracker.stylusPresent)
    }

    @Test fun ordinaryFingerEventsDoNotChangeStylusPresence() {
        val tracker = tracker()

        tracker.onMotionEvent(event(MotionEvent.ACTION_HOVER_ENTER, MotionEvent.TOOL_TYPE_FINGER))
        tracker.onMotionEvent(event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_FINGER))
        tracker.onMotionEvent(event(MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_FINGER))

        assertFalse(tracker.stylusPresent)
    }

    @Test fun fingerToolWithStylusSourceIsStylusPresence() {
        val tracker = tracker()

        tracker.onMotionEvent(
            event(
                MotionEvent.ACTION_DOWN,
                MotionEvent.TOOL_TYPE_FINGER,
                source = InputDevice.SOURCE_STYLUS,
            ),
        )

        assertTrue(tracker.stylusPresent)
    }

    @Test fun samsungSpenHeuristicMarksFingerToolAsStylusPresence() {
        val tracker = StylusPresenceTracker { event -> event.deviceId == 42 }

        tracker.onMotionEvent(event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_FINGER, deviceId = 42))

        assertTrue(tracker.stylusPresent)
    }

    /** Phase 10 W2 mechanism 1: a declined DOWN never gets its UP (lasso or eraser off page). */
    @Test fun declinedStylusDownDoesNotLeaveStylusPresent() {
        val tracker = tracker()
        val down = event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_STYLUS, pointerIds = intArrayOf(2))

        tracker.onMotionEvent(down)
        tracker.onStreamDeclined(down)

        assertFalse(tracker.stylusPresent)
    }

    @Test fun declinedFingerDownKeepsAnotherStylusContact() {
        val tracker = tracker()
        tracker.onMotionEvent(event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_STYLUS, pointerIds = intArrayOf(0)))

        tracker.onStreamDeclined(event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_FINGER, pointerIds = intArrayOf(4)))

        assertTrue(tracker.stylusPresent)
    }

    @Test fun onlyFirstDownOfAStreamCanBeDeclined() {
        val tracker = tracker()
        tracker.onMotionEvent(event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_STYLUS, pointerIds = intArrayOf(0)))

        // A later event of an accepted stream returning false does not stop delivery of its UP.
        tracker.onStreamDeclined(event(MotionEvent.ACTION_MOVE, MotionEvent.TOOL_TYPE_STYLUS, pointerIds = intArrayOf(0)))

        assertTrue(tracker.stylusPresent)
    }

    /** Phase 10 W2 mechanism 2: the window got HOVER_EXIT before a toolbar tap; the ink view did not. */
    @Test fun windowHoverExitClearsHoverMissedByInkView() {
        val tracker = tracker()
        tracker.onMotionEvent(event(MotionEvent.ACTION_HOVER_ENTER, MotionEvent.TOOL_TYPE_STYLUS))
        tracker.onMotionEvent(event(MotionEvent.ACTION_HOVER_MOVE, MotionEvent.TOOL_TYPE_STYLUS))

        tracker.onWindowEvent(event(MotionEvent.ACTION_HOVER_EXIT, MotionEvent.TOOL_TYPE_STYLUS))

        assertFalse(tracker.stylusPresent)
    }

    @Test fun windowStylusDownElsewhereClearsHover() {
        val tracker = tracker()
        tracker.onMotionEvent(event(MotionEvent.ACTION_HOVER_ENTER, MotionEvent.TOOL_TYPE_STYLUS))

        tracker.onWindowEvent(event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_STYLUS, source = InputDevice.SOURCE_STYLUS))

        assertFalse(tracker.stylusPresent)
    }

    @Test fun windowEventsNeverClearACanvasStylusContact() {
        val tracker = tracker()
        tracker.onMotionEvent(event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_STYLUS, pointerIds = intArrayOf(0)))

        tracker.onWindowEvent(event(MotionEvent.ACTION_HOVER_EXIT, MotionEvent.TOOL_TYPE_STYLUS))
        tracker.onWindowEvent(
            event(
                MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                MotionEvent.TOOL_TYPE_STYLUS,
                MotionEvent.TOOL_TYPE_FINGER,
                pointerIds = intArrayOf(0, 1),
            ),
        )

        assertTrue(tracker.stylusPresent)
    }

    @Test fun windowFingerDownDoesNotClearHover() {
        val tracker = tracker()
        tracker.onMotionEvent(event(MotionEvent.ACTION_HOVER_ENTER, MotionEvent.TOOL_TYPE_STYLUS))

        tracker.onWindowEvent(event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_FINGER))

        assertTrue(tracker.stylusPresent)
    }

    private fun tracker() = StylusPresenceTracker { false }

    private fun event(
        action: Int,
        vararg toolTypes: Int,
        pointerIds: IntArray = IntArray(toolTypes.size) { it },
        source: Int = InputDevice.SOURCE_TOUCHSCREEN,
        deviceId: Int = 0,
    ): MotionEvent {
        val properties = Array(toolTypes.size) { index ->
            MotionEvent.PointerProperties().apply {
                id = pointerIds[index]
                toolType = toolTypes[index]
            }
        }
        val coords = Array(toolTypes.size) { index ->
            MotionEvent.PointerCoords().apply {
                x = index.toFloat()
                y = index.toFloat()
                pressure = 1f
                size = 0.1f
            }
        }
        return MotionEvent.obtain(
            0L,
            0L,
            action,
            toolTypes.size,
            properties,
            coords,
            0,
            0,
            1f,
            1f,
            deviceId,
            0,
            source,
            0,
        )
    }
}
