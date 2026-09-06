package com.lavacrafter.notes.canvas.input

import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.viewport.PreciseViewport
import com.lavacrafter.notes.canvas.viewport.PreciseViewportPosition
import com.lavacrafter.notes.canvas.viewport.ViewportFlingOffsetBounds
import com.lavacrafter.notes.canvas.viewport.ViewportFlingTrajectory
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
    fun movementBelowTouchSlopDoesNotActivateOrMoveViewport() {
        val fixture = fixture()
        fixture.down(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))

        val result = fixture.move(motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(5f), floatArrayOf(4f)))

        assertTrue(result.handled)
        assertFalse(result.startedDragging)
        assertFalse(fixture.controller.isDragging())
        assertEquals(0.0, fixture.viewport.screenOriginDocumentY, 0.001)
    }

    @Test
    fun pendingGestureUpDoesNotMoveViewportOrReturnFlingVelocity() {
        val fixture = fixture()
        fixture.down(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.move(motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(4f), floatArrayOf(3f)))

        val velocity = fixture.controller.finishNavigation(
            motionEvent(32L, MotionEvent.ACTION_UP, floatArrayOf(4f), floatArrayOf(3f)),
            palmRejectionEnabled = true,
            isSamsungSpenLike = { false },
        )

        assertNull(velocity)
        assertFalse(fixture.strokeInputState.touchNavigationActive)
        assertEquals(0.0, fixture.viewport.screenOriginDocumentY, 0.001)
    }

    @Test
    fun firstDragFrameSubtractsTouchSlopWithoutJumping() {
        val fixture = fixture(touchSlopPx = 8f)
        fixture.down(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))

        val result = fixture.move(motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(10f)))

        assertTrue(result.startedDragging)
        assertTrue(fixture.controller.isDragging())
        assertEquals(-2.0, fixture.viewport.screenOriginDocumentY, 0.001)
    }

    @Test
    fun singleFingerGestureReturnsFlingVelocityOnFinalUp() {
        val fixture = fixture()
        fixture.down(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.move(motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(24f)))

        val velocity = fixture.controller.finishNavigation(
            motionEvent(32L, MotionEvent.ACTION_UP, floatArrayOf(0f), floatArrayOf(52f)),
            palmRejectionEnabled = true,
            isSamsungSpenLike = { false },
        )

        assertNotNull(velocity)
        assertFalse(fixture.strokeInputState.touchNavigationActive)
        assertEquals(0f, velocity?.x ?: 0f, 0.001f)
        assertTrue((velocity?.y ?: 0f) != 0f)
    }

    @Test
    fun controllerForwardsHistoricalMovementToFrameworkVelocityTracker() {
        val fixture = fixture()
        val down = motionEvent(
            0L,
            MotionEvent.ACTION_DOWN,
            floatArrayOf(0f),
            floatArrayOf(0f),
            pointerIds = intArrayOf(7),
        )
        val move = motionEvent(
            16L,
            MotionEvent.ACTION_MOVE,
            floatArrayOf(0f),
            floatArrayOf(12f),
            pointerIds = intArrayOf(7),
        ).apply {
            addBatch(32L, arrayOf(pointerCoords(0f, 28f)), 0)
            addBatch(48L, arrayOf(pointerCoords(0f, 48f)), 0)
        }
        val up = motionEvent(
            64L,
            MotionEvent.ACTION_UP,
            floatArrayOf(0f),
            floatArrayOf(72f),
            pointerIds = intArrayOf(7),
        )
        val tracker = android.view.VelocityTracker.obtain()
        val expectedVelocity = try {
            tracker.addMovement(down)
            tracker.addMovement(move)
            tracker.addMovement(up)
            tracker.computeCurrentVelocity(1_000)
            tracker.getYVelocity(7)
        } finally {
            tracker.recycle()
        }

        fixture.down(down)
        fixture.move(move)
        val velocity = fixture.controller.finishNavigation(
            up,
            palmRejectionEnabled = true,
            isSamsungSpenLike = { false },
        )

        assertNotNull(velocity)
        assertEquals(expectedVelocity, velocity?.y ?: 0f, 0.001f)
    }

    @Test
    fun flingUsesActionPointerIdRatherThanPointerIndex() {
        val fixture = fixture()
        fixture.down(
            motionEvent(
                0L,
                MotionEvent.ACTION_DOWN,
                floatArrayOf(0f),
                floatArrayOf(0f),
                pointerIds = intArrayOf(7),
            ),
        )
        fixture.move(
            motionEvent(
                16L,
                MotionEvent.ACTION_MOVE,
                floatArrayOf(0f),
                floatArrayOf(24f),
                pointerIds = intArrayOf(7),
            ),
        )

        val velocity = fixture.controller.finishNavigation(
            motionEvent(
                32L,
                MotionEvent.ACTION_UP,
                floatArrayOf(0f),
                floatArrayOf(52f),
                pointerIds = intArrayOf(7),
            ),
            palmRejectionEnabled = true,
            isSamsungSpenLike = { false },
        )

        assertNotNull(velocity)
        assertTrue((velocity?.y ?: 0f) > 0f)
    }

    @Test
    fun multiTouchGestureSuppressesFlingOnFinalUp() {
        val fixture = fixture()
        fixture.down(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(10f), floatArrayOf(10f)))
        fixture.down(
            motionEvent(
                eventTimeMs = 16L,
                action = MotionEvent.ACTION_POINTER_DOWN,
                xs = floatArrayOf(10f, 40f),
                ys = floatArrayOf(10f, 40f),
                actionIndex = 1,
            ),
        )

        val intermediateVelocity = fixture.controller.finishNavigation(
            motionEvent(32L, MotionEvent.ACTION_POINTER_UP, floatArrayOf(10f, 42f), floatArrayOf(18f, 42f), actionIndex = 1),
            excludeActionIndex = true,
            palmRejectionEnabled = true,
            isSamsungSpenLike = { false },
        )
        val finalVelocity = fixture.controller.finishNavigation(
            motionEvent(48L, MotionEvent.ACTION_UP, floatArrayOf(12f), floatArrayOf(24f)),
            palmRejectionEnabled = true,
            isSamsungSpenLike = { false },
        )

        assertNull(intermediateVelocity)
        assertNull(finalVelocity)
        assertFalse(fixture.strokeInputState.touchNavigationActive)
    }

    @Test
    fun multiTouchGestureAppliesZoom() {
        val fixture = fixture()
        fixture.down(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.down(
            motionEvent(
                eventTimeMs = 16L,
                action = MotionEvent.ACTION_POINTER_DOWN,
                xs = floatArrayOf(0f, 20f),
                ys = floatArrayOf(0f, 0f),
                actionIndex = 1,
            ),
        )

        fixture.move(motionEvent(32L, MotionEvent.ACTION_MOVE, floatArrayOf(0f, 40f), floatArrayOf(0f, 0f)))

        assertTrue(fixture.controller.isDragging())
        assertEquals(2f, fixture.viewport.scale, 0.001f)
    }

    @Test
    fun cancelClearsPendingAndDraggingState() {
        val fixture = fixture()
        fixture.down(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.move(motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(18f)))

        fixture.controller.cancelTouchNavigation()

        assertEquals(TouchNavigationState.Idle, fixture.controller.navigationState())
        assertFalse(fixture.strokeInputState.touchNavigationActive)
        assertFalse(fixture.controller.hasTouchNavigationStream())
    }

    @Test
    fun cancelledGestureDoesNotLeaveVelocityForTheNextGesture() {
        val fixture = fixture()
        fixture.down(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.move(motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(500f)))
        fixture.controller.cancelTouchNavigation()

        fixture.down(motionEvent(1_000L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.move(motionEvent(1_016L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(24f)))
        val velocity = fixture.controller.finishNavigation(
            motionEvent(1_032L, MotionEvent.ACTION_UP, floatArrayOf(0f), floatArrayOf(48f)),
            palmRejectionEnabled = true,
            isSamsungSpenLike = { false },
        )

        assertNotNull(velocity)
        assertTrue((velocity?.y ?: 0f) in 100f..2_000f)
    }

    @Test
    fun palmDownIsSuppressedWithoutActivatingNavigation() {
        val fixture = fixture()
        fixture.down(
            motionEvent(
                0L,
                MotionEvent.ACTION_DOWN,
                floatArrayOf(0f),
                floatArrayOf(0f),
                touchMajors = floatArrayOf(150f),
            ),
        )

        fixture.move(motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(30f)))

        assertEquals(TouchNavigationState.Suppressed, fixture.controller.navigationState())
        assertFalse(fixture.strokeInputState.touchNavigationActive)
        assertEquals(0.0, fixture.viewport.screenOriginDocumentY, 0.001)
    }

    @Test
    fun palmDetectedDuringDragCancelsNavigation() {
        val fixture = fixture()
        fixture.down(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.move(motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(20f)))

        val result = fixture.move(
            motionEvent(
                32L,
                MotionEvent.ACTION_MOVE,
                floatArrayOf(0f),
                floatArrayOf(40f),
                touchMajors = floatArrayOf(150f),
            ),
        )

        assertTrue(result.cancelledDragging)
        assertEquals(TouchNavigationState.Suppressed, fixture.controller.navigationState())
        assertFalse(fixture.strokeInputState.touchNavigationActive)
    }

    @Test
    fun suppressedGestureDoesNotReturnFlingVelocity() {
        val fixture = fixture()
        fixture.down(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.move(motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(24f)))
        fixture.move(
            motionEvent(
                32L,
                MotionEvent.ACTION_MOVE,
                floatArrayOf(0f),
                floatArrayOf(48f),
                touchMajors = floatArrayOf(150f),
            ),
        )

        val velocity = fixture.controller.finishNavigation(
            motionEvent(48L, MotionEvent.ACTION_UP, floatArrayOf(0f), floatArrayOf(72f)),
            palmRejectionEnabled = true,
            isSamsungSpenLike = { false },
        )

        assertNull(velocity)
        assertEquals(TouchNavigationState.Idle, fixture.controller.navigationState())
    }

    @Test
    fun releaseAfterIdleTimeoutDoesNotReturnFlingVelocity() {
        val fixture = fixture(minimumFlingVelocityPxPerSecond = 100f, releaseIdleTimeoutMs = 100L)
        fixture.down(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.move(motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(30f)))

        val velocity = fixture.controller.finishNavigation(
            motionEvent(200L, MotionEvent.ACTION_UP, floatArrayOf(0f), floatArrayOf(30f)),
            palmRejectionEnabled = true,
            isSamsungSpenLike = { false },
        )

        assertNull(velocity)
    }

    @Test
    fun midDocumentDragReleaseFeedsContinuousMonotonicFlingTrajectory() {
        val fixture = fixture(minimumFlingVelocityPxPerSecond = 100f)
        fixture.viewport = PreciseViewportPosition(1f, 100.0, 5_000.0)
        fixture.down(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(500f), floatArrayOf(500f)))
        fixture.move(motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(500f), floatArrayOf(450f)))
        fixture.move(motionEvent(32L, MotionEvent.ACTION_MOVE, floatArrayOf(500f), floatArrayOf(300f)))

        val releasePosition = fixture.viewport
        val velocity = requireNotNull(
            fixture.controller.finishNavigation(
                motionEvent(48L, MotionEvent.ACTION_UP, floatArrayOf(500f), floatArrayOf(200f)),
                palmRejectionEnabled = true,
                isSamsungSpenLike = { false },
            ),
        )
        val trajectory = ViewportFlingTrajectory(
            startPosition = releasePosition,
            bounds = ViewportFlingOffsetBounds(
                minX = -1_000f,
                maxX = 0f,
                minY = -19_000f,
                maxY = 100f,
            ),
            velocityX = velocity.x,
            velocityY = velocity.y,
        )

        val positions = listOf(0, -120, -900, -3_500).map { deltaY ->
            trajectory.sample(rawDeltaX = 0, rawDeltaY = deltaY).position
        }

        assertTrue(velocity.y < 0f)
        assertEquals(releasePosition, positions.first())
        assertTrue(positions.zipWithNext().all { (previous, next) ->
            next.screenOriginDocumentY >= previous.screenOriginDocumentY
        })
        assertTrue(positions.all { it.screenOriginDocumentY in -100.0..19_000.0 })
    }

    private data class Fixture(
        val controller: TouchNavigationController,
        val strokeInputState: StrokeInputState,
        var viewport: PreciseViewportPosition = PreciseViewportPosition(1f, 0.0, 0.0),
    ) {
        fun down(event: MotionEvent) {
            controller.onNavigationPointersChanged(event, palmRejectionEnabled = true, isSamsungSpenLike = { false })
        }

        fun move(event: MotionEvent): TouchNavigationMoveResult {
            return controller.applyTouchNavigationGesture(
                event = event,
                currentViewportPosition = viewport,
                minCanvasScale = 1f,
                viewportWidth = 1000f,
                viewportHeight = 1000f,
                normalizeViewportOffsets = { _, _, _, _, _ -> Offset.Zero },
                normalizeViewportPosition = { x, y, scale, _, _ -> PreciseViewportPosition(scale, x, y) },
                resolveDirectDragViewportPosition = { x, y, scale, _, _ -> PreciseViewportPosition(scale, x, y) },
                applyViewportPosition = { viewport = it },
                palmRejectionEnabled = true,
                isSamsungSpenLike = { false },
            )
        }
    }

    private fun fixture(
        touchSlopPx: Float = 8f,
        minimumFlingVelocityPxPerSecond: Float = 0f,
        releaseIdleTimeoutMs: Long = Long.MAX_VALUE,
    ): Fixture {
        val uiState = CanvasUiState(initialSavedCanvasPageHeight = null)
        val strokeInputState = StrokeInputState(uiState)
        return Fixture(
            controller = TouchNavigationController(
                strokeInputState,
                TouchNavigationConfiguration(
                    touchSlopPx = touchSlopPx,
                    minimumFlingVelocityPxPerSecond = minimumFlingVelocityPxPerSecond,
                    releaseIdleTimeoutMs = releaseIdleTimeoutMs,
                ),
            ),
            strokeInputState = strokeInputState,
        )
    }

    private fun motionEvent(
        eventTimeMs: Long,
        action: Int,
        xs: FloatArray,
        ys: FloatArray,
        toolTypes: IntArray = IntArray(xs.size) { MotionEvent.TOOL_TYPE_FINGER },
        touchMajors: FloatArray = FloatArray(xs.size),
        toolMajors: FloatArray = FloatArray(xs.size),
        sizes: FloatArray = FloatArray(xs.size) { 0.1f },
        pointerIds: IntArray = IntArray(xs.size) { it },
        actionIndex: Int = 0,
    ): MotionEvent {
        val pointerProperties = Array(xs.size) { index ->
            MotionEvent.PointerProperties().apply { id = pointerIds[index]; toolType = toolTypes[index] }
        }
        val pointerCoords = Array(xs.size) { index ->
            MotionEvent.PointerCoords().apply {
                x = xs[index]
                y = ys[index]
                pressure = 1f
                size = sizes[index]
                touchMajor = touchMajors[index]
                toolMajor = toolMajors[index]
            }
        }
        val actionWithIndex = when (action and MotionEvent.ACTION_MASK) {
            MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_POINTER_UP -> action or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            else -> action
        }
        return MotionEvent.obtain(0L, eventTimeMs, actionWithIndex, xs.size, pointerProperties, pointerCoords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    }

    private fun pointerCoords(x: Float, y: Float) = MotionEvent.PointerCoords().apply {
        this.x = x
        this.y = y
        pressure = 1f
        size = 0.1f
    }
}
