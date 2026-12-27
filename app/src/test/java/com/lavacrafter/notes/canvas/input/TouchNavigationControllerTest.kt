// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.view.InputDevice
import android.view.MotionEvent
import android.view.VelocityTracker
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.ui.CanvasRouteMetrics
import com.lavacrafter.notes.canvas.viewport.PreciseViewport
import com.lavacrafter.notes.canvas.viewport.PreciseViewportPosition
import com.lavacrafter.notes.canvas.viewport.ViewportFlingOffsetBounds
import com.lavacrafter.notes.canvas.viewport.ViewportFlingTrajectory
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.model.PageLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TouchNavigationControllerTest {
    @Before
    fun isolateFrameworkVelocityTrackerPool() {
        // Robolectric 4.15's Movement.clear() leaves coordinates/timestamps in its ring,
        // and hasPointer() still sees them. A pooled tracker from a previous test with
        // later timestamps can therefore contaminate this test despite clear(). Keep
        // pooling within each test (including the cancellation regression) intact.
        val pool = ReflectionHelpers.getStaticField<Any>(VelocityTracker::class.java, "sPool")
        val emptyPool = pool.javaClass.getConstructor(Int::class.javaPrimitiveType).newInstance(2)
        ReflectionHelpers.setStaticField(VelocityTracker::class.java, "sPool", emptyPool)
    }

    @Test
    fun fastSingleFingerSwipeReleasedBeforeConfirmationStillFlingsWithoutReplayingMotion() {
        val fixture = fixture(palmConfirmationTimeMs = 32L)
        fixture.down(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(100f), floatArrayOf(100f), pointerIds = intArrayOf(7)))
        fixture.move(motionEvent(16, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(180f), pointerIds = intArrayOf(7)))
        assertFalse(fixture.controller.isDragging())
        val velocity = fixture.controller.finishNavigation(
            motionEvent(24, MotionEvent.ACTION_UP, floatArrayOf(100f), floatArrayOf(240f), pointerIds = intArrayOf(7)),
            palmRejectionEnabled = true, isSamsungSpenLike = { false },
        )
        assertNotNull(velocity)
        assertTrue(requireNotNull(velocity).y > 0f)
        assertEquals(PreciseViewportPosition(1f, 0.0, 0.0), fixture.viewport)
        assertEquals(TouchNavigationState.Idle, fixture.controller.navigationState())
    }

    @Test
    fun swipeReleasedJustAfterAcceptanceStillFlings() {
        val fixture = fixture(palmConfirmationTimeMs = 32L)
        fixture.down(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(100f), floatArrayOf(100f)))
        fixture.move(motionEvent(8, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(150f)))
        assertTrue(fixture.move(motionEvent(40, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(250f))).startedDragging)
        assertNotNull(fixture.controller.finishNavigation(
            motionEvent(48, MotionEvent.ACTION_UP, floatArrayOf(100f), floatArrayOf(300f)),
            palmRejectionEnabled = true, isSamsungSpenLike = { false },
        ))
        assertEquals(PreciseViewportPosition(1f, 0.0, 0.0), fixture.viewport)
    }

    @Test
    fun broadOrSpreadingContactCannotUseFastSwipeShortcut() {
        for (broad in listOf(true, false)) {
            val fixture = fixture(palmConfirmationTimeMs = 32L)
            fixture.down(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(100f), floatArrayOf(100f),
                touchMajors = floatArrayOf(if (broad) 32f else 10f), sizes = floatArrayOf(if (broad) 0.11f else 0.035f)))
            fixture.move(motionEvent(16, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(180f),
                touchMajors = floatArrayOf(if (broad) 32f else 14f), sizes = floatArrayOf(if (broad) 0.11f else 0.055f)))
            assertNull(fixture.controller.finishNavigation(
                motionEvent(24, MotionEvent.ACTION_UP, floatArrayOf(100f), floatArrayOf(240f)),
                palmRejectionEnabled = true, isSamsungSpenLike = { false },
            ))
        }
    }

    @Test
    fun canceledFastSwipeCannotStartFling() {
        val fixture = fixture(palmConfirmationTimeMs = 32L)
        fixture.down(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(100f), floatArrayOf(100f)))
        fixture.move(motionEvent(16, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(180f)))
        assertNull(fixture.controller.finishNavigation(
            motionEvent(24, MotionEvent.ACTION_UP, floatArrayOf(100f), floatArrayOf(240f), flags = MotionEvent.FLAG_CANCELED),
            palmRejectionEnabled = true, isSamsungSpenLike = { false },
        ))
        assertTrue(fixture.controller.latestNavigationFinishWasRejected())
    }

    @Test
    fun shortJitterSlowGestureAndReleaseWithoutMoveCannotStartFling() {
        for ((moveTime, releaseTime, distance) in listOf(Triple(8L, 16L, 20f), Triple(100L, 120L, 60f), Triple(800L, 816L, 100f))) {
            val fixture = fixture(palmConfirmationTimeMs = 32L)
            fixture.down(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(100f), floatArrayOf(100f)))
            fixture.move(motionEvent(moveTime, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(100f + distance / 2)))
            assertNull(fixture.controller.finishNavigation(
                motionEvent(releaseTime, MotionEvent.ACTION_UP, floatArrayOf(100f), floatArrayOf(100f + distance)),
                palmRejectionEnabled = true, isSamsungSpenLike = { false },
            ))
        }
        val fixture = fixture(palmConfirmationTimeMs = 32L)
        fixture.down(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(100f), floatArrayOf(100f)))
        assertNull(fixture.controller.finishNavigation(
            motionEvent(16, MotionEvent.ACTION_UP, floatArrayOf(100f), floatArrayOf(300f)),
            palmRejectionEnabled = true, isSamsungSpenLike = { false },
        ))
    }

    @Test
    fun historicalReversalCannotMasqueradeAsStraightFastSwipe() {
        val fixture = fixture(palmConfirmationTimeMs = 32L)
        fixture.down(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(100f), floatArrayOf(100f)))
        val move = motionEvent(8, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(200f)).apply {
            addBatch(16, arrayOf(pointerCoords(100f, 80f)), 0)
            addBatch(24, arrayOf(pointerCoords(100f, 280f)), 0)
        }
        fixture.move(move)
        assertNull(fixture.controller.finishNavigation(
            motionEvent(32, MotionEvent.ACTION_UP, floatArrayOf(100f), floatArrayOf(300f)),
            palmRejectionEnabled = true, isSamsungSpenLike = { false },
        ))
    }

    @Test
    fun twoFingerOnlyModeStillRejectsFastSingleSwipe() {
        val fixture = fixture(palmConfirmationTimeMs = 32L)
        fixture.down(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(100f), floatArrayOf(100f)), twoFingerScrollOnly = true)
        fixture.move(motionEvent(16, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(180f)), twoFingerScrollOnly = true)
        assertNull(fixture.controller.finishNavigation(
            motionEvent(24, MotionEvent.ACTION_UP, floatArrayOf(100f), floatArrayOf(240f)),
            palmRejectionEnabled = true, isSamsungSpenLike = { false }, twoFingerScrollOnly = true,
        ))
    }

    @Test
    fun twoFingerOnlyModeSuppressesPalmBeforeItCanJoinCentroid() {
        val fixture = fixture()
        fixture.down(
            motionEvent(
                0L,
                MotionEvent.ACTION_DOWN,
                floatArrayOf(100f),
                floatArrayOf(100f),
                touchMajors = floatArrayOf(140f),
            ),
            twoFingerScrollOnly = true,
        )
        fixture.down(
            motionEvent(
                8L,
                MotionEvent.ACTION_POINTER_DOWN,
                floatArrayOf(100f, 200f),
                floatArrayOf(100f, 100f),
                touchMajors = floatArrayOf(140f, 10f),
                actionIndex = 1,
            ),
            twoFingerScrollOnly = true,
        )

        val move = fixture.move(
            motionEvent(
                16L,
                MotionEvent.ACTION_MOVE,
                floatArrayOf(100f, 200f),
                floatArrayOf(180f, 180f),
                touchMajors = floatArrayOf(140f, 10f),
            ),
            twoFingerScrollOnly = true,
        )

        assertTrue(move.handled)
        assertEquals(TouchNavigationState.Suppressed, fixture.controller.navigationState())
        assertEquals(PreciseViewportPosition(1f, 0.0, 0.0), fixture.viewport)
    }

    @Test
    fun twoFingerOnlyModeSuppressesThreeFingerStream() {
        val fixture = fixture()
        fixture.down(
            motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)),
            twoFingerScrollOnly = true,
        )
        fixture.down(
            motionEvent(
                8L,
                MotionEvent.ACTION_POINTER_DOWN,
                floatArrayOf(0f, 20f),
                floatArrayOf(0f, 0f),
                actionIndex = 1,
            ),
            twoFingerScrollOnly = true,
        )
        fixture.down(
            motionEvent(
                16L,
                MotionEvent.ACTION_POINTER_DOWN,
                floatArrayOf(0f, 20f, 40f),
                floatArrayOf(0f, 0f, 0f),
                actionIndex = 2,
            ),
            twoFingerScrollOnly = true,
        )

        assertEquals(TouchNavigationState.Suppressed, fixture.controller.navigationState())
        assertFalse(fixture.strokeInputState.touchNavigationActive)
    }

    @Test
    fun rejectedScrollbarStreamCannotReviveWhenItsPrimaryPointerLifts() {
        val fixture = fixture(palmConfirmationTimeMs = 48L)
        // The scrollbar owned DOWN, so there is no existing navigation stream.
        fixture.controller.cancelTouchNavigation(suppressUntilAllPointersUp = true)
        fixture.controller.finishNavigation(
            motionEvent(32, MotionEvent.ACTION_POINTER_UP, floatArrayOf(100f, 200f), floatArrayOf(100f, 100f)),
            palmRejectionEnabled = true, isSamsungSpenLike = { false },
        )
        fixture.down(motionEvent(48, MotionEvent.ACTION_POINTER_DOWN, floatArrayOf(200f, 300f),
            floatArrayOf(100f, 100f), pointerIds = intArrayOf(1, 2), actionIndex = 1))
        fixture.move(motionEvent(200, MotionEvent.ACTION_MOVE, floatArrayOf(200f, 350f),
            floatArrayOf(200f, 200f), pointerIds = intArrayOf(1, 2)))
        assertEquals(TouchNavigationState.Suppressed, fixture.controller.navigationState())
        assertEquals(PreciseViewportPosition(1f, 0.0, 0.0), fixture.viewport)
    }

    @Test
    fun knuckleExpandsBeforeNavigationWithoutAnyViewportUpdate() {
        val fixture = fixture(palmConfirmationTimeMs = 48L)
        fixture.down(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(100f), floatArrayOf(100f),
            touchMajors = floatArrayOf(10f), sizes = floatArrayOf(0.035f)))
        val initial = fixture.viewport
        fixture.move(motionEvent(16, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(130f),
            touchMajors = floatArrayOf(14f), sizes = floatArrayOf(0.05f)))
        assertEquals(initial, fixture.viewport)
        assertFalse(fixture.controller.isDragging())
        fixture.move(motionEvent(48, MotionEvent.ACTION_MOVE, floatArrayOf(110f), floatArrayOf(160f),
            touchMajors = floatArrayOf(29f), sizes = floatArrayOf(0.10f)))
        assertEquals(TouchNavigationState.Suppressed, fixture.controller.navigationState())
        assertEquals(initial, fixture.viewport)
        fixture.move(motionEvent(200, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(250f)))
        assertEquals(initial, fixture.viewport)
    }

    @Test
    fun acceptedSingleFingerDoesNotReplayHeldMotionAndCanFling() {
        val fixture = fixture(palmConfirmationTimeMs = 48L)
        fixture.down(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(100f), floatArrayOf(100f)))
        fixture.move(motionEvent(16, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(120f)))
        val accepted = fixture.move(motionEvent(64, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(180f)))
        assertTrue(accepted.startedDragging)
        assertEquals(0.0, fixture.viewport.screenOriginDocumentY, 0.001)
        fixture.move(motionEvent(80, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(200f)))
        assertEquals(-20.0, fixture.viewport.screenOriginDocumentY, 0.001)
        assertNotNull(fixture.controller.finishNavigation(
            motionEvent(96, MotionEvent.ACTION_UP, floatArrayOf(100f), floatArrayOf(220f)),
            palmRejectionEnabled = true, isSamsungSpenLike = { false },
        ))
    }

    @Test
    fun acceptedSingleFingerPanIsLatchedAgainstLateShapeGrowth() {
        val fixture = fixture(palmConfirmationTimeMs = 48L)
        fixture.down(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(100f), floatArrayOf(100f),
            touchMajors = floatArrayOf(10f), sizes = floatArrayOf(0.035f)))
        fixture.move(motionEvent(16, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(140f),
            touchMajors = floatArrayOf(11f), sizes = floatArrayOf(0.04f)))
        assertTrue(fixture.move(motionEvent(64, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(180f),
            touchMajors = floatArrayOf(12f), sizes = floatArrayOf(0.045f))).startedDragging)
        fixture.move(motionEvent(80, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(220f),
            touchMajors = floatArrayOf(12f), sizes = floatArrayOf(0.045f)))
        val acceptedViewport = fixture.viewport

        val lateGrowth = fixture.move(motionEvent(2_080, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(240f),
            touchMajors = floatArrayOf(150f), sizes = floatArrayOf(0.2f)))

        assertTrue(lateGrowth.handled)
        assertEquals(TouchNavigationState.Dragging, fixture.controller.navigationState())
        assertTrue(fixture.viewport.screenOriginDocumentY < acceptedViewport.screenOriginDocumentY)
    }

    @Test
    fun acceptedPinchIsLatchedAgainstLateShapeGrowth() {
        val fixture = fixture(palmConfirmationTimeMs = 48L)
        fixture.down(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(100f), floatArrayOf(100f), pointerIds = intArrayOf(7)))
        fixture.down(motionEvent(8, MotionEvent.ACTION_POINTER_DOWN, floatArrayOf(100f, 200f), floatArrayOf(100f, 100f),
            pointerIds = intArrayOf(7, 3), actionIndex = 1))
        fixture.move(motionEvent(24, MotionEvent.ACTION_MOVE, floatArrayOf(90f, 230f), floatArrayOf(100f, 100f),
            pointerIds = intArrayOf(7, 3)))
        assertTrue(fixture.move(motionEvent(72, MotionEvent.ACTION_MOVE, floatArrayOf(90f, 230f), floatArrayOf(100f, 100f),
            pointerIds = intArrayOf(7, 3))).startedDragging)
        fixture.move(motionEvent(88, MotionEvent.ACTION_MOVE, floatArrayOf(70f, 250f), floatArrayOf(100f, 100f),
            pointerIds = intArrayOf(7, 3)))
        val acceptedScale = fixture.viewport.scale

        fixture.move(motionEvent(2_088, MotionEvent.ACTION_MOVE, floatArrayOf(60f, 270f), floatArrayOf(100f, 100f),
            pointerIds = intArrayOf(7, 3), touchMajors = floatArrayOf(12f, 150f), sizes = floatArrayOf(0.04f, 0.2f)))

        assertEquals(TouchNavigationState.Dragging, fixture.controller.navigationState())
        assertTrue(fixture.viewport.scale > acceptedScale)
    }

    @Test
    fun rejectedThirdPointerDoesNotSuppressAcceptedPinch() {
        val fixture = fixture()
        fixture.down(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f), pointerIds = intArrayOf(7)))
        fixture.down(motionEvent(4, MotionEvent.ACTION_POINTER_DOWN, floatArrayOf(0f, 20f), floatArrayOf(0f, 0f),
            pointerIds = intArrayOf(7, 3), actionIndex = 1))
        fixture.move(motionEvent(8, MotionEvent.ACTION_MOVE, floatArrayOf(0f, 40f), floatArrayOf(0f, 0f),
            pointerIds = intArrayOf(7, 3)))
        fixture.move(motionEvent(12, MotionEvent.ACTION_MOVE, floatArrayOf(0f, 60f), floatArrayOf(0f, 0f),
            pointerIds = intArrayOf(7, 3)))
        val acceptedViewport = fixture.viewport

        fixture.down(motionEvent(16, MotionEvent.ACTION_POINTER_DOWN, floatArrayOf(0f, 60f, 80f), floatArrayOf(0f, 0f, 0f),
            pointerIds = intArrayOf(7, 3, 9), actionIndex = 2, touchMajors = floatArrayOf(10f, 10f, 150f)))

        assertEquals(TouchNavigationState.Dragging, fixture.controller.navigationState())
        assertEquals(acceptedViewport, fixture.viewport)
        fixture.move(motionEvent(20, MotionEvent.ACTION_MOVE, floatArrayOf(-10f, 70f, 80f), floatArrayOf(0f, 0f, 0f),
            pointerIds = intArrayOf(7, 3, 9), touchMajors = floatArrayOf(10f, 10f, 150f)))
        assertTrue(fixture.viewport.scale > acceptedViewport.scale)
    }

    @Test
    fun systemCanceledAcceptedPointerPreservesViewportAndRebaselinesRemainingPointer() {
        val fixture = fixture()
        fixture.down(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f), pointerIds = intArrayOf(7)))
        fixture.down(motionEvent(4, MotionEvent.ACTION_POINTER_DOWN, floatArrayOf(0f, 20f), floatArrayOf(0f, 0f),
            pointerIds = intArrayOf(7, 3), actionIndex = 1))
        fixture.move(motionEvent(8, MotionEvent.ACTION_MOVE, floatArrayOf(0f, 40f), floatArrayOf(0f, 0f),
            pointerIds = intArrayOf(7, 3)))
        fixture.move(motionEvent(12, MotionEvent.ACTION_MOVE, floatArrayOf(0f, 60f), floatArrayOf(0f, 0f),
            pointerIds = intArrayOf(7, 3)))
        val acceptedViewport = fixture.viewport

        assertNull(fixture.controller.finishNavigation(
            motionEvent(16, MotionEvent.ACTION_POINTER_UP, floatArrayOf(0f, 60f), floatArrayOf(0f, 0f),
                pointerIds = intArrayOf(7, 3), actionIndex = 1, flags = MotionEvent.FLAG_CANCELED),
            palmRejectionEnabled = true,
            isSamsungSpenLike = { false },
        ))

        assertEquals(TouchNavigationState.Dragging, fixture.controller.navigationState())
        assertEquals(acceptedViewport, fixture.viewport)
        fixture.move(motionEvent(20, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(20f), pointerIds = intArrayOf(7)))
        assertTrue(fixture.viewport.screenOriginDocumentY < acceptedViewport.screenOriginDocumentY)
    }

    @Test
    fun acceptedPointerUpKeepsRemainingPendingMembershipAlive() {
        val fixture = fixture(palmConfirmationTimeMs = 48L)
        fixture.down(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f), pointerIds = intArrayOf(7)))
        fixture.move(motionEvent(8, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(20f), pointerIds = intArrayOf(7)))
        fixture.move(motionEvent(64, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(60f), pointerIds = intArrayOf(7)))
        assertTrue(fixture.controller.isDragging())
        fixture.down(motionEvent(72, MotionEvent.ACTION_POINTER_DOWN, floatArrayOf(0f, 30f), floatArrayOf(60f, 60f),
            pointerIds = intArrayOf(7, 3), actionIndex = 1))
        assertTrue(fixture.controller.hasPendingContactAdmission())

        assertNull(fixture.controller.finishNavigation(
            motionEvent(80, MotionEvent.ACTION_POINTER_UP, floatArrayOf(0f, 30f), floatArrayOf(60f, 60f),
                pointerIds = intArrayOf(7, 3), actionIndex = 0),
            palmRejectionEnabled = true,
            isSamsungSpenLike = { false },
        ))

        assertEquals(TouchNavigationState.Pending, fixture.controller.navigationState())
        assertTrue(fixture.controller.hasPendingContactAdmission())
        fixture.move(motionEvent(144, MotionEvent.ACTION_MOVE, floatArrayOf(30f), floatArrayOf(80f), pointerIds = intArrayOf(3)))
        val accepted = fixture.move(motionEvent(200, MotionEvent.ACTION_MOVE, floatArrayOf(30f), floatArrayOf(100f), pointerIds = intArrayOf(3)))
        assertTrue(accepted.acceptedPendingInput)
        assertEquals(TouchNavigationState.Dragging, fixture.controller.navigationState())
    }

    @Test
    fun tapAndLongPressRemainPendingWithoutMovingViewport() {
        for (releaseTime in listOf(32L, 800L)) {
            val fixture = fixture(palmConfirmationTimeMs = 48L)
            fixture.down(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(100f), floatArrayOf(100f)))
            fixture.move(motionEvent(releaseTime - 1, MotionEvent.ACTION_MOVE, floatArrayOf(101f), floatArrayOf(100f)))
            assertEquals(TouchNavigationState.Pending, fixture.controller.navigationState())
            assertNull(fixture.controller.finishNavigation(
                motionEvent(releaseTime, MotionEvent.ACTION_UP, floatArrayOf(101f), floatArrayOf(100f)),
                palmRejectionEnabled = true, isSamsungSpenLike = { false },
            ))
            assertFalse(fixture.controller.latestNavigationFinishWasRejected())
            assertEquals(0.0, fixture.viewport.screenOriginDocumentY, 0.001)
        }
    }

    @Test
    fun normalTwoFingerPanAndAnchoredPinchSurviveConfirmation() {
        for (pan in listOf(false, true)) {
            val fixture = fixture(palmConfirmationTimeMs = 48L)
            fixture.down(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(100f), floatArrayOf(100f),
                pointerIds = intArrayOf(7)))
            fixture.down(motionEvent(8, MotionEvent.ACTION_POINTER_DOWN, floatArrayOf(100f, 200f),
                floatArrayOf(100f, 100f), pointerIds = intArrayOf(7, 3), actionIndex = 1))
            val xs = if (pan) floatArrayOf(100f, 200f) else floatArrayOf(100f, 240f)
            val ys = if (pan) floatArrayOf(130f, 130f) else floatArrayOf(100f, 100f)
            fixture.move(motionEvent(24, MotionEvent.ACTION_MOVE, xs, ys, pointerIds = intArrayOf(7, 3)))
            val result = fixture.move(motionEvent(72, MotionEvent.ACTION_MOVE, xs, ys, pointerIds = intArrayOf(7, 3)))
            assertTrue(result.startedDragging)
            assertEquals(PreciseViewportPosition(1f, 0.0, 0.0), fixture.viewport)
            // Reorder indices while retaining pointer IDs; one finger may anchor a pinch.
            fixture.move(motionEvent(88, MotionEvent.ACTION_MOVE,
                if (pan) floatArrayOf(200f, 100f) else floatArrayOf(280f, 100f),
                if (pan) floatArrayOf(150f, 150f) else floatArrayOf(100f, 100f),
                pointerIds = intArrayOf(3, 7)))
            if (pan) {
                assertEquals(-20.0, fixture.viewport.screenOriginDocumentY, 0.001)
                assertEquals(1f, fixture.viewport.scale)
            } else assertTrue(fixture.viewport.scale > 1f)
        }
    }

    @Test
    fun palmInHistoricalBatchVetoesEvenWhenLatestSampleLooksLikeFinger() {
        val fixture = fixture(palmConfirmationTimeMs = 48L)
        fixture.down(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(100f), floatArrayOf(100f)))
        val move = motionEvent(16, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(130f),
            touchMajors = floatArrayOf(150f)).apply {
            addBatch(80, arrayOf(pointerCoords(100f, 200f)), 0)
        }
        fixture.move(move)
        assertEquals(TouchNavigationState.Suppressed, fixture.controller.navigationState())
        assertEquals(PreciseViewportPosition(1f, 0.0, 0.0), fixture.viewport)
    }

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

        assertEquals(TouchNavigationState.Pending, fixture.controller.navigationState())
        assertEquals(1f, fixture.viewport.scale, 0.001f)

        val activation = fixture.move(
            motionEvent(32L, MotionEvent.ACTION_MOVE, floatArrayOf(0f, 40f), floatArrayOf(0f, 0f)),
        )
        assertTrue(activation.startedDragging)
        assertEquals(1f, fixture.viewport.scale, 0.001f)

        fixture.move(motionEvent(48L, MotionEvent.ACTION_MOVE, floatArrayOf(0f, 80f), floatArrayOf(0f, 0f)))

        assertTrue(fixture.controller.isDragging())
        assertEquals(2f, fixture.viewport.scale, 0.001f)
    }

    @Test
    fun twoFingerPanWaitsForIntentAndDoesNotReplayPendingMovement() {
        val fixture = fixture()
        fixture.down(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.down(
            motionEvent(
                4L,
                MotionEvent.ACTION_POINTER_DOWN,
                floatArrayOf(0f, 20f),
                floatArrayOf(0f, 0f),
                actionIndex = 1,
            ),
        )

        val belowSlop = fixture.move(
            motionEvent(8L, MotionEvent.ACTION_MOVE, floatArrayOf(0f, 20f), floatArrayOf(6f, 6f)),
        )
        assertFalse(belowSlop.startedDragging)
        assertEquals(TouchNavigationState.Pending, fixture.controller.navigationState())
        assertEquals(0.0, fixture.viewport.screenOriginDocumentY, 0.001)

        val activation = fixture.move(
            motionEvent(12L, MotionEvent.ACTION_MOVE, floatArrayOf(0f, 20f), floatArrayOf(10f, 10f)),
        )
        assertTrue(activation.startedDragging)
        assertEquals(0.0, fixture.viewport.screenOriginDocumentY, 0.001)

        fixture.move(motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(0f, 20f), floatArrayOf(18f, 18f)))
        assertEquals(-8.0, fixture.viewport.screenOriginDocumentY, 0.001)
    }

    @Test
    fun twoToOneTransitionRebuildsAcceptedBaselineAndNeverProducesSingleFingerFling() {
        val fixture = fixture()
        fixture.down(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.down(
            motionEvent(
                4L,
                MotionEvent.ACTION_POINTER_DOWN,
                floatArrayOf(0f, 20f),
                floatArrayOf(0f, 0f),
                actionIndex = 1,
            ),
        )
        fixture.move(motionEvent(8L, MotionEvent.ACTION_MOVE, floatArrayOf(0f, 40f), floatArrayOf(0f, 0f)))
        assertTrue(fixture.controller.isDragging())

        val pointerUpVelocity = fixture.controller.finishNavigation(
            motionEvent(
                12L,
                MotionEvent.ACTION_POINTER_UP,
                floatArrayOf(0f, 40f),
                floatArrayOf(0f, 0f),
                actionIndex = 1,
            ),
            palmRejectionEnabled = true,
            isSamsungSpenLike = { false },
        )
        assertNull(pointerUpVelocity)
        assertEquals(TouchNavigationState.Dragging, fixture.controller.navigationState())

        val resumed = fixture.move(
            motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(12f)),
        )
        assertFalse(resumed.startedDragging)
        val finalVelocity = fixture.controller.finishNavigation(
            motionEvent(32L, MotionEvent.ACTION_UP, floatArrayOf(0f), floatArrayOf(36f)),
            palmRejectionEnabled = true,
            isSamsungSpenLike = { false },
        )

        assertNull(finalVelocity)
        assertEquals(TouchNavigationState.Idle, fixture.controller.navigationState())
    }

    @Test
    fun thirdFingerIsRejectedWithoutSuppressingTheTwoFingerCandidate() {
        val fixture = fixture()
        fixture.down(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.down(
            motionEvent(
                4L,
                MotionEvent.ACTION_POINTER_DOWN,
                floatArrayOf(0f, 20f),
                floatArrayOf(0f, 0f),
                actionIndex = 1,
            ),
        )
        fixture.down(
            motionEvent(
                8L,
                MotionEvent.ACTION_POINTER_DOWN,
                floatArrayOf(0f, 20f, 40f),
                floatArrayOf(0f, 0f, 0f),
                actionIndex = 2,
            ),
        )

        assertEquals(TouchNavigationState.Pending, fixture.controller.navigationState())
        val viewportAtRejection = fixture.viewport
        fixture.controller.finishNavigation(
            motionEvent(
                12L,
                MotionEvent.ACTION_POINTER_UP,
                floatArrayOf(0f, 20f, 40f),
                floatArrayOf(0f, 0f, 0f),
                actionIndex = 2,
            ),
            palmRejectionEnabled = true,
            isSamsungSpenLike = { false },
        )
        assertEquals(TouchNavigationState.Pending, fixture.controller.navigationState())
        assertEquals(viewportAtRejection, fixture.viewport)
        assertTrue(fixture.move(motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(0f, 40f), floatArrayOf(0f, 0f))).startedDragging)
        assertEquals(TouchNavigationState.Dragging, fixture.controller.navigationState())
    }

    @Test
    fun stylusPresenceSuppressesPendingAndDraggingFingerStreams() {
        val pending = fixture()
        pending.down(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))

        val pendingResult = pending.move(
            motionEvent(8L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(2f)),
            stylusPresent = true,
        )
        assertTrue(pendingResult.handled)
        assertEquals(TouchNavigationState.Suppressed, pending.controller.navigationState())

        val dragging = fixture()
        dragging.down(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        dragging.move(motionEvent(8L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(20f)))
        val viewportBeforeStylus = dragging.viewport

        val draggingResult = dragging.move(
            motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(40f)),
            stylusPresent = true,
        )
        assertTrue(draggingResult.handled)
        assertEquals(TouchNavigationState.Suppressed, dragging.controller.navigationState())
        assertEquals(viewportBeforeStylus, dragging.viewport)

        dragging.move(motionEvent(24L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(80f)))
        assertEquals(viewportBeforeStylus, dragging.viewport)
        val velocity = dragging.controller.finishNavigation(
            motionEvent(32L, MotionEvent.ACTION_UP, floatArrayOf(0f), floatArrayOf(100f)),
            palmRejectionEnabled = true,
            isSamsungSpenLike = { false },
        )
        assertNull(velocity)
        assertEquals(TouchNavigationState.Idle, dragging.controller.navigationState())
    }

    @Test
    fun canceledPointerUpPreservesContinuationAndSuppressesResidualFling() {
        val fixture = fixture()
        fixture.down(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.down(
            motionEvent(
                4L,
                MotionEvent.ACTION_POINTER_DOWN,
                floatArrayOf(0f, 20f),
                floatArrayOf(0f, 0f),
                actionIndex = 1,
            ),
        )
        fixture.move(motionEvent(8L, MotionEvent.ACTION_MOVE, floatArrayOf(0f, 40f), floatArrayOf(0f, 0f)))

        fixture.controller.finishNavigation(
            motionEvent(
                12L,
                MotionEvent.ACTION_POINTER_UP,
                floatArrayOf(0f, 40f),
                floatArrayOf(0f, 0f),
                actionIndex = 1,
                flags = MotionEvent.FLAG_CANCELED,
            ),
            palmRejectionEnabled = true,
            isSamsungSpenLike = { false },
        )
        assertEquals(TouchNavigationState.Dragging, fixture.controller.navigationState())
        val viewportAtCancellation = fixture.viewport
        fixture.move(motionEvent(20L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(100f)))
        val velocity = fixture.controller.finishNavigation(
            motionEvent(24L, MotionEvent.ACTION_UP, floatArrayOf(0f), floatArrayOf(120f)),
            palmRejectionEnabled = true,
            isSamsungSpenLike = { false },
        )

        assertTrue(fixture.viewport != viewportAtCancellation)
        assertNull(velocity)
        assertEquals(TouchNavigationState.Idle, fixture.controller.navigationState())
    }

    @Test
    fun unknownToolIsNotAcceptedAsFingerInStrictMode() {
        val fixture = fixture()

        fixture.down(
            motionEvent(
                0L,
                MotionEvent.ACTION_DOWN,
                floatArrayOf(0f),
                floatArrayOf(0f),
                toolTypes = intArrayOf(MotionEvent.TOOL_TYPE_UNKNOWN),
            ),
        )

        assertEquals(TouchNavigationState.Suppressed, fixture.controller.navigationState())
        fixture.move(
            motionEvent(
                16L,
                MotionEvent.ACTION_MOVE,
                floatArrayOf(0f),
                floatArrayOf(40f),
                toolTypes = intArrayOf(MotionEvent.TOOL_TYPE_UNKNOWN),
            ),
        )
        assertEquals(0.0, fixture.viewport.screenOriginDocumentY, 0.001)
    }

    @Test
    fun oneUnknownPointerIsRejectedWithoutSuppressingValidFinger() {
        val fixture = fixture()
        fixture.down(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))

        fixture.down(
            motionEvent(
                8L,
                MotionEvent.ACTION_POINTER_DOWN,
                floatArrayOf(0f, 20f),
                floatArrayOf(0f, 0f),
                toolTypes = intArrayOf(MotionEvent.TOOL_TYPE_FINGER, MotionEvent.TOOL_TYPE_UNKNOWN),
                actionIndex = 1,
            ),
        )

        assertEquals(TouchNavigationState.Pending, fixture.controller.navigationState())
        fixture.move(
            motionEvent(
                16L,
                MotionEvent.ACTION_MOVE,
                floatArrayOf(0f, 40f),
                floatArrayOf(80f, 80f),
                toolTypes = intArrayOf(MotionEvent.TOOL_TYPE_FINGER, MotionEvent.TOOL_TYPE_UNKNOWN),
            ),
        )
        assertTrue(fixture.viewport.screenOriginDocumentY < 0.0)
        assertEquals(TouchNavigationState.Dragging, fixture.controller.navigationState())
    }

    @Test
    fun canceledFinalUpCannotProduceFling() {
        val fixture = fixture()
        fixture.down(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.move(motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(30f)))

        val velocity = fixture.controller.finishNavigation(
            motionEvent(
                32L,
                MotionEvent.ACTION_UP,
                floatArrayOf(0f),
                floatArrayOf(60f),
                flags = MotionEvent.FLAG_CANCELED,
            ),
            palmRejectionEnabled = true,
            isSamsungSpenLike = { false },
        )

        assertNull(velocity)
        assertEquals(TouchNavigationState.Idle, fixture.controller.navigationState())
    }

    @Test
    fun twoFingerFallbackAlsoWaitsForGestureIntent() {
        val fixture = fixture()
        fixture.down(
            motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)),
            twoFingerScrollOnly = true,
        )
        fixture.down(
            motionEvent(
                4L,
                MotionEvent.ACTION_POINTER_DOWN,
                floatArrayOf(0f, 20f),
                floatArrayOf(0f, 0f),
                actionIndex = 1,
            ),
            twoFingerScrollOnly = true,
        )

        val belowSlop = fixture.move(
            motionEvent(8L, MotionEvent.ACTION_MOVE, floatArrayOf(0f, 20f), floatArrayOf(4f, 4f)),
            twoFingerScrollOnly = true,
        )
        assertFalse(belowSlop.startedDragging)
        assertEquals(TouchNavigationState.Pending, fixture.controller.navigationState())

        val activation = fixture.move(
            motionEvent(12L, MotionEvent.ACTION_MOVE, floatArrayOf(0f, 20f), floatArrayOf(12f, 12f)),
            twoFingerScrollOnly = true,
        )
        assertTrue(activation.startedDragging)
        assertEquals(0.0, fixture.viewport.screenOriginDocumentY, 0.001)

        fixture.move(
            motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(0f, 20f), floatArrayOf(20f, 20f)),
            twoFingerScrollOnly = true,
        )
        assertEquals(-8.0, fixture.viewport.screenOriginDocumentY, 0.001)
    }

    @Test
    fun deterministicStateSequenceFuzzPreservesNavigationInvariants() {
        val random = Random(0x74_04_AB)

        repeat(2_000) { sequence ->
            val fixture = fixture()
            var time = 0L
            var firstY = random.nextInt(-20, 21).toFloat()
            var secondY = random.nextInt(-20, 21).toFloat()
            fixture.down(motionEvent(time, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(firstY)))

            repeat(random.nextInt(4)) {
                time += 4L
                firstY += random.nextInt(-12, 13)
                val before = fixture.viewport
                fixture.move(motionEvent(time, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(firstY)))
                if (fixture.controller.navigationState() == TouchNavigationState.Pending) {
                    assertEquals("pending sequence=$sequence", before, fixture.viewport)
                }
            }

            time += 4L
            fixture.down(
                motionEvent(
                    time,
                    MotionEvent.ACTION_POINTER_DOWN,
                    floatArrayOf(0f, 30f),
                    floatArrayOf(firstY, secondY),
                    actionIndex = 1,
                ),
            )
            assertTrue("two-finger admission sequence=$sequence", fixture.controller.hasPendingContactAdmission())
            assertTrue(
                "two-finger state sequence=$sequence",
                fixture.controller.navigationState() == TouchNavigationState.Pending ||
                    fixture.controller.navigationState() == TouchNavigationState.Dragging,
            )

            repeat(random.nextInt(4)) {
                time += 4L
                firstY += random.nextInt(-14, 15)
                secondY += random.nextInt(-14, 15)
                val before = fixture.viewport
                fixture.move(
                    motionEvent(
                        time,
                        MotionEvent.ACTION_MOVE,
                        floatArrayOf(0f, 30f),
                        floatArrayOf(firstY, secondY),
                    ),
                )
                if (fixture.controller.navigationState() == TouchNavigationState.Pending) {
                    assertEquals("pending multi sequence=$sequence", before, fixture.viewport)
                }
            }

            val addThirdFinger = random.nextBoolean()
            if (addThirdFinger) {
                time += 4L
                fixture.down(
                    motionEvent(
                        time,
                        MotionEvent.ACTION_POINTER_DOWN,
                        floatArrayOf(0f, 30f, 60f),
                        floatArrayOf(firstY, secondY, 0f),
                        actionIndex = 2,
                    ),
                )
                val stateBeforeThirdFinger = fixture.controller.navigationState()
                val viewportBeforeThirdFinger = fixture.viewport
                assertTrue(
                    "third finger must not suppress sequence=$sequence",
                    fixture.controller.navigationState() != TouchNavigationState.Suppressed,
                )
                time += 4L
                fixture.controller.finishNavigation(
                    motionEvent(
                        time,
                        MotionEvent.ACTION_POINTER_UP,
                        floatArrayOf(0f, 30f, 60f),
                        floatArrayOf(firstY, secondY, 0f),
                        actionIndex = 2,
                    ),
                    palmRejectionEnabled = true,
                    isSamsungSpenLike = { false },
                )
                assertEquals(stateBeforeThirdFinger, fixture.controller.navigationState())
                assertEquals(viewportBeforeThirdFinger, fixture.viewport)
            }

            time += 4L
            fixture.controller.finishNavigation(
                motionEvent(
                    time,
                    MotionEvent.ACTION_POINTER_UP,
                    floatArrayOf(0f, 30f),
                    floatArrayOf(firstY, secondY),
                    actionIndex = 1,
                    flags = if (!addThirdFinger && random.nextInt(8) == 0) MotionEvent.FLAG_CANCELED else 0,
                ),
                palmRejectionEnabled = true,
                isSamsungSpenLike = { false },
            )
            val stateAfterPointerUp = fixture.controller.navigationState()
            val beforeFinalMove = fixture.viewport
            time += 4L
            firstY += 20f
            fixture.move(motionEvent(time, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(firstY)))
            if (stateAfterPointerUp == TouchNavigationState.Suppressed) {
                assertEquals("suppressed revival sequence=$sequence", beforeFinalMove, fixture.viewport)
                assertEquals(TouchNavigationState.Suppressed, fixture.controller.navigationState())
            }

            time += 4L
            val velocity = fixture.controller.finishNavigation(
                motionEvent(time, MotionEvent.ACTION_UP, floatArrayOf(0f), floatArrayOf(firstY)),
                palmRejectionEnabled = true,
                isSamsungSpenLike = { false },
            )
            assertNull("multi-touch fling sequence=$sequence", velocity)
            assertEquals("terminal state sequence=$sequence", TouchNavigationState.Idle, fixture.controller.navigationState())
        }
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
        assertTrue("unexpected release velocity: $velocity", (velocity?.y ?: 0f) in 100f..2_000f)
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
    fun palmShapeDetectedAfterAcceptanceDoesNotCancelNavigation() {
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

        assertTrue(result.handled)
        assertEquals(TouchNavigationState.Dragging, fixture.controller.navigationState())
        assertTrue(fixture.strokeInputState.touchNavigationActive)
    }

    @Test
    fun acceptedGestureWithLateShapeGrowthCanStillFinishNormally() {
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

        assertNotNull(velocity)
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

    @Test
    fun panWorksWhenThePageNeedsMoreThanTheMaximumScaleToFit() {
        // A 2 x 1.5 inch PDF page on a tablet: 1600 / 144 is above the maximum scale.
        val layout = PageLayout.build(
            pageContents = listOf(PageContentData(pageIndex = 0, pageSize = PageSizeData(144f, 107.1f))),
            defaultPageWidthPx = 144f,
            defaultPageHeightPx = 107.1f,
            pageGapPx = 0f,
        )
        val minCanvasScale = CanvasRouteMetrics.minCanvasScale(layout, 1600f, 2560f, topAnchorY = 100f)

        val pan = fixture().apply { viewport = PreciseViewportPosition(10f, 0.0, 0.0) }
        pan.down(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(100f), floatArrayOf(300f)))
        pan.move(motionEvent(16, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(250f)), minCanvasScale = minCanvasScale)
        pan.move(motionEvent(32, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(150f)), minCanvasScale = minCanvasScale)
        assertEquals(10f, pan.viewport.scale)
        // 150 px of finger movement less the 8 px touch slop, at scale 10.
        assertEquals(14.2, pan.viewport.screenOriginDocumentY, 0.001)
    }

    private data class Fixture(
        val controller: TouchNavigationController,
        val strokeInputState: StrokeInputState,
        var viewport: PreciseViewportPosition = PreciseViewportPosition(1f, 0.0, 0.0),
    ) {
        fun down(
            event: MotionEvent,
            stylusPresent: Boolean = false,
            twoFingerScrollOnly: Boolean = false,
        ) {
            controller.onNavigationPointersChanged(
                event,
                palmRejectionEnabled = true,
                isSamsungSpenLike = { false },
                stylusPresent = stylusPresent,
                twoFingerScrollOnly = twoFingerScrollOnly,
            )
        }

        fun move(
            event: MotionEvent,
            stylusPresent: Boolean = false,
            twoFingerScrollOnly: Boolean = false,
            minCanvasScale: Float = 1f,
        ): TouchNavigationMoveResult {
            return controller.applyTouchNavigationGesture(
                event = event,
                currentViewportPosition = viewport,
                minCanvasScale = minCanvasScale,
                viewportWidth = 1000f,
                viewportHeight = 1000f,
                normalizeViewportOffsets = { _, _, _, _, _ -> Offset.Zero },
                normalizeViewportPosition = { x, y, scale, _, _ -> PreciseViewportPosition(scale, x, y) },
                resolveDirectDragViewportPosition = { x, y, scale, _, _ -> PreciseViewportPosition(scale, x, y) },
                applyViewportPosition = { viewport = it },
                palmRejectionEnabled = true,
                isSamsungSpenLike = { false },
                stylusPresent = stylusPresent,
                twoFingerScrollOnly = twoFingerScrollOnly,
            )
        }
    }

    private fun fixture(
        touchSlopPx: Float = 8f,
        minimumFlingVelocityPxPerSecond: Float = 0f,
        releaseIdleTimeoutMs: Long = Long.MAX_VALUE,
        palmConfirmationTimeMs: Long = 0L,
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
                    // Geometry/fling tests use immediate intent; settling is tested below.
                    palmConfirmationTimeMs = palmConfirmationTimeMs,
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
        flags: Int = 0,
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
            flags,
        )
    }

    private fun pointerCoords(x: Float, y: Float) = MotionEvent.PointerCoords().apply {
        this.x = x
        this.y = y
        pressure = 1f
        size = 0.1f
    }
}
