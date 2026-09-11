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
