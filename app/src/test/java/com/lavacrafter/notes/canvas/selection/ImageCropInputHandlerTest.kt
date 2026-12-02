// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.selection

import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.data.ImageCropRect
import com.lavacrafter.notes.data.ImageObjectData
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ImageCropInputHandlerTest {
    private val session = ImageCropSession().apply {
        begin(ImageObjectData(1L, 0, 10L, "a.png", 100f, 200f, 400f, 200f, 400, 200))
    }
    private val input = ImageCropInputHandler(session)
    private val navigation = mutableListOf<Pair<Int, Int>>()

    @Test fun secondFingerRollsBackOnlyActiveDragAndStartsCompleteNavigationStream() {
        send(MotionEvent.ACTION_DOWN, Offset(100f, 300f))
        send(MotionEvent.ACTION_MOVE, Offset(200f, 300f))
        send(MotionEvent.ACTION_UP, Offset(200f, 300f))
        val earlier = session.draft!!.crop
        send(MotionEvent.ACTION_DOWN, Offset(300f, 400f))
        send(MotionEvent.ACTION_MOVE, Offset(300f, 350f))
        assertNotEquals(earlier, session.draft!!.crop)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), Offset(300f, 350f), Offset(450f, 500f))
        assertEquals(earlier, session.draft!!.crop)
        assertEquals(listOf(MotionEvent.ACTION_DOWN to 1, MotionEvent.ACTION_POINTER_DOWN to 2), navigation)
        send(MotionEvent.ACTION_MOVE, Offset(320f, 330f), Offset(470f, 480f))
        assertEquals(earlier, session.draft!!.crop)
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), Offset(320f, 330f), Offset(470f, 480f))
        send(MotionEvent.ACTION_UP, Offset(320f, 330f))
        assertEquals(MotionEvent.ACTION_UP to 1, navigation.last())
        assertNotNull(session.draft)
    }

    @Test fun cancelledReleaseRollsBackDraftGesture() {
        send(MotionEvent.ACTION_DOWN, Offset(100f, 300f), toolType = MotionEvent.TOOL_TYPE_STYLUS)
        send(MotionEvent.ACTION_MOVE, Offset(200f, 300f), toolType = MotionEvent.TOOL_TYPE_STYLUS)
        send(MotionEvent.ACTION_UP, Offset(200f, 300f), flags = MotionEvent.FLAG_CANCELED, toolType = MotionEvent.TOOL_TYPE_STYLUS)
        assertEquals(ImageCropRect(), session.draft!!.crop)
    }

    @Test fun rejectedPalmCannotChangeCropOrStartNavigation() {
        send(MotionEvent.ACTION_DOWN, Offset(100f, 300f))
        send(MotionEvent.ACTION_MOVE, Offset(200f, 300f), allowed = false)
        send(MotionEvent.ACTION_UP, Offset(200f, 300f))
        assertEquals(ImageCropRect(), session.draft!!.crop)
        assertTrue(navigation.isEmpty())
    }

    @Test fun palmArrivalAndCancelledPalmReleaseDoNotInterruptAcceptedStylusDrag() {
        send(MotionEvent.ACTION_DOWN, Offset(100f, 300f), toolType = MotionEvent.TOOL_TYPE_STYLUS)
        send(MotionEvent.ACTION_MOVE, Offset(200f, 300f), toolType = MotionEvent.TOOL_TYPE_STYLUS)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), Offset(200f, 300f), Offset(450f, 500f),
            allowed = false, toolType = MotionEvent.TOOL_TYPE_STYLUS, secondToolType = MotionEvent.TOOL_TYPE_FINGER)
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), Offset(200f, 300f), Offset(450f, 500f),
            allowed = false, flags = MotionEvent.FLAG_CANCELED, toolType = MotionEvent.TOOL_TYPE_STYLUS, secondToolType = MotionEvent.TOOL_TYPE_FINGER)
        send(MotionEvent.ACTION_MOVE, Offset(300f, 300f), toolType = MotionEvent.TOOL_TYPE_STYLUS)
        send(MotionEvent.ACTION_UP, Offset(300f, 300f), toolType = MotionEvent.TOOL_TYPE_STYLUS)
        assertEquals(ImageCropRect(left = 0.5f), session.draft!!.crop)
        assertTrue(navigation.isEmpty())
    }

    private fun send(action: Int, point: Offset, second: Offset? = null, allowed: Boolean = true, flags: Int = 0, toolType: Int = MotionEvent.TOOL_TYPE_FINGER, secondToolType: Int = toolType) {
        val points = listOfNotNull(point, second)
        val event = MotionEvent.obtain(
            1L, 2L, action, points.size,
            Array(points.size) { index -> MotionEvent.PointerProperties().apply { id = index; this.toolType = if (index == 0) toolType else secondToolType } },
            Array(points.size) { index -> MotionEvent.PointerCoords().apply { x = points[index].x; y = points[index].y; pressure = 0.5f } },
            0, 0, 1f, 1f, 0, 0, if (toolType == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN, flags,
        )
        try {
            input.onTouch(event, { it }, 5f, allowed, navigate = {
                navigation += it.actionMasked to it.pointerCount
                true
            })
        } finally { event.recycle() }
    }
}
