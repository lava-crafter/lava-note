package com.lavacrafter.notes.canvas.input

import android.view.InputDevice
import android.view.MotionEvent
import com.lavacrafter.notes.canvas.CanvasUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TouchNavigationControllerTest {
    @Test
    fun singleFingerGestureReturnsFlingVelocityOnFinalUp() {
        val fixture = fixture()
        val controller = fixture.controller

        controller.onNavigationPointersChanged(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        controller.recordNavigationMotion(motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(24f)))

        val velocity = controller.finishNavigation(
            motionEvent(32L, MotionEvent.ACTION_UP, floatArrayOf(0f), floatArrayOf(52f))
        )

        assertNotNull(velocity)
        assertFalse(fixture.strokeInputState.touchNavigationActive)
        assertEquals(0f, velocity?.x ?: 0f, 0.001f)
        assertTrue((velocity?.y ?: 0f) != 0f)
    }

    @Test
    fun multiTouchGestureSuppressesFlingOnFinalUp() {
        val fixture = fixture()
        val controller = fixture.controller

        controller.onNavigationPointersChanged(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(10f), floatArrayOf(10f)))
        controller.onNavigationPointersChanged(
            motionEvent(
                eventTimeMs = 16L,
                action = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                xs = floatArrayOf(10f, 40f),
                ys = floatArrayOf(10f, 40f),
                toolTypes = intArrayOf(MotionEvent.TOOL_TYPE_FINGER, MotionEvent.TOOL_TYPE_FINGER),
                actionIndex = 1,
            )
        )

        val intermediateVelocity = controller.finishNavigation(
            motionEvent(32L, MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), floatArrayOf(10f, 42f), floatArrayOf(18f, 42f), actionIndex = 1),
            excludeActionIndex = true,
        )

        assertNull(intermediateVelocity)
        assertEquals(1, fixture.strokeInputState.touchNavigationPointerCount)

        val finalVelocity = controller.finishNavigation(
            motionEvent(48L, MotionEvent.ACTION_UP, floatArrayOf(12f), floatArrayOf(24f))
        )

        assertNull(finalVelocity)
        assertFalse(fixture.strokeInputState.touchNavigationActive)
        assertEquals(0, fixture.strokeInputState.touchNavigationPointerCount)
    }

    @Test
    fun cancelTouchNavigationClearsStateAndSamples() {
        val fixture = fixture()
        val controller = fixture.controller

        controller.onNavigationPointersChanged(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        controller.recordNavigationMotion(motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(18f)))

        controller.cancelTouchNavigation()

        assertFalse(fixture.strokeInputState.touchNavigationActive)
        assertNull(
            controller.finishNavigation(
                motionEvent(32L, MotionEvent.ACTION_UP, floatArrayOf(0f), floatArrayOf(30f))
            )
        )
    }

    private data class Fixture(
        val controller: TouchNavigationController,
        val strokeInputState: StrokeInputState,
    )

    private fun fixture(): Fixture {
        val uiState = CanvasUiState(initialSavedCanvasPageHeight = null)
        val strokeInputState = StrokeInputState(uiState)
        return Fixture(
            controller = TouchNavigationController(strokeInputState),
            strokeInputState = strokeInputState,
        )
    }

    private fun motionEvent(
        eventTimeMs: Long,
        action: Int,
        xs: FloatArray,
        ys: FloatArray,
        toolTypes: IntArray = IntArray(xs.size) { MotionEvent.TOOL_TYPE_FINGER },
        actionIndex: Int = 0,
    ): MotionEvent {
        val pointerProperties = Array(xs.size) { index ->
            MotionEvent.PointerProperties().apply {
                id = index
                toolType = toolTypes[index]
            }
        }
        val pointerCoords = Array(xs.size) { index ->
            MotionEvent.PointerCoords().apply {
                x = xs[index]
                y = ys[index]
                pressure = 1f
                size = 1f
            }
        }
        val actionWithIndex = when (action and MotionEvent.ACTION_MASK) {
            MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_POINTER_UP -> (action and MotionEvent.ACTION_MASK) or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            else -> action
        }
        return MotionEvent.obtain(
            0L,
            eventTimeMs,
            actionWithIndex,
            xs.size,
            pointerProperties,
            pointerCoords,
            0,
            0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0,
        )
    }
}
