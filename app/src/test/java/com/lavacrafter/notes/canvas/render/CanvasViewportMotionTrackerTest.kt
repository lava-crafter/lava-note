package com.lavacrafter.notes.canvas.render

import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasViewportMotionTrackerTest {
    @Test
    fun settledInputPublishesStableAnchor() {
        val result = CanvasViewportMotionTracker().resolve(input())

        assertEquals(CanvasViewportMotionState.Settled, result.state)
        assertEquals(RectF(0f, 0f, 100f, 100f), result.stableViewportRect)
        assertEquals(1L, result.anchorGeneration)
    }

    @Test
    fun smallMediumAndFarClassificationMatchesExistingPdfThresholds() {
        val tracker = CanvasViewportMotionTracker()
        tracker.resolve(input())

        assertEquals(CanvasViewportMotionState.SmallMove, tracker.resolve(input(rect = RectF(0f, 20f, 100f, 120f), moving = true)).state)
        assertEquals(CanvasViewportMotionState.MediumMove, tracker.resolve(input(rect = RectF(0f, 100f, 100f, 200f), moving = true)).state)
        assertEquals(CanvasViewportMotionState.FarOrFastMove, tracker.resolve(input(rect = RectF(0f, 400f, 100f, 500f), moving = true)).state)
    }

    @Test
    fun farStateDoesNotJumpDirectlyToSmallWhileMoving() {
        val tracker = CanvasViewportMotionTracker()
        tracker.resolve(input())
        tracker.resolve(input(rect = RectF(0f, 400f, 100f, 500f), moving = true))

        assertEquals(CanvasViewportMotionState.MediumMove, tracker.resolve(input(rect = RectF(0f, 20f, 100f, 120f), moving = true)).state)
    }

    @Test
    fun zoomUnsettledAndRealtimeInkOverrideMovementClassification() {
        val tracker = CanvasViewportMotionTracker()
        tracker.resolve(input())

        assertEquals(CanvasViewportMotionState.ZoomUnsettled, tracker.resolve(input(moving = true, zoom = true)).state)
        assertEquals(CanvasViewportMotionState.RealtimeInk, tracker.resolve(input(moving = true, zoom = true, realtime = true)).state)
    }

    @Test
    fun fastScrollingInputClassifiesAsFarOrFastMove() {
        val tracker = CanvasViewportMotionTracker()
        tracker.resolve(input())

        assertEquals(
            CanvasViewportMotionState.FarOrFastMove,
            tracker.resolve(input(moving = true, fastScrolling = true)).state,
        )
    }

    @Test
    fun fastMotionReachesSettledFromStoppedSample() {
        val tracker = CanvasViewportMotionTracker()
        tracker.resolve(input())
        val fast = tracker.resolve(
            input(
                rect = RectF(0f, 400f, 100f, 500f),
                moving = true,
                fastScrolling = true,
                velocityY = 500f,
            ),
        )
        val stopped = tracker.resolve(
            input(
                rect = RectF(0f, 400f, 100f, 500f),
                velocityY = 0f,
            ),
        )

        assertEquals(CanvasViewportMotionState.FarOrFastMove, fast.state)
        assertEquals(CanvasViewportMotionState.Settled, stopped.state)
        assertEquals(fast.anchorGeneration + 1L, stopped.anchorGeneration)
    }

    @Test
    fun touchEndedWhileFlingContinuesRemainsFast() {
        val tracker = CanvasViewportMotionTracker()
        tracker.resolve(input())

        assertEquals(
            CanvasViewportMotionState.FarOrFastMove,
            tracker.resolve(input(moving = true, fastScrolling = true, velocityY = 500f)).state,
        )
    }

    @Test
    fun duplicateStoppedSampleDoesNotAdvanceAnchor() {
        val tracker = CanvasViewportMotionTracker()
        tracker.resolve(input())
        val first = tracker.resolve(input(rect = RectF(0f, 400f, 100f, 500f)))
        val second = tracker.resolve(input(rect = RectF(0f, 400f, 100f, 500f)))

        assertEquals(CanvasViewportMotionState.Settled, first.state)
        assertEquals(first.anchorGeneration, second.anchorGeneration)
    }

    @Test
    fun liveZoomDoesNotAdvanceStableAnchorGeneration() {
        val tracker = CanvasViewportMotionTracker()
        val settled = tracker.resolve(input())
        val zoom = tracker.resolve(input(rect = RectF(-50f, -50f, 150f, 150f), moving = true, zoom = true, liveScale = .5f))

        assertEquals(settled.anchorGeneration, zoom.anchorGeneration)
        assertEquals(settled.stableViewportRect, zoom.stableViewportRect)
    }

    @Test
    fun realtimeInkDoesNotAdvanceStableAnchorGeneration() {
        val tracker = CanvasViewportMotionTracker()
        val settled = tracker.resolve(input())
        val realtime = tracker.resolve(input(rect = RectF(40f, 40f, 140f, 140f), moving = true, realtime = true))

        assertEquals(settled.anchorGeneration, realtime.anchorGeneration)
        assertEquals(settled.stableViewportRect, realtime.stableViewportRect)
    }

    @Test
    fun newSettledViewportAdvancesAnchorExactlyOnce() {
        val tracker = CanvasViewportMotionTracker()
        tracker.resolve(input())
        val moved = tracker.resolve(input(rect = RectF(100f, 0f, 200f, 100f)))
        val repeated = tracker.resolve(input(rect = RectF(100f, 0f, 200f, 100f)))

        assertEquals(2L, moved.anchorGeneration)
        assertEquals(moved.anchorGeneration, repeated.anchorGeneration)
        assertTrue(repeated.stableViewportRect == RectF(100f, 0f, 200f, 100f))
    }

    private fun input(
        rect: RectF = RectF(0f, 0f, 100f, 100f),
        moving: Boolean = false,
        fastScrolling: Boolean = false,
        zoom: Boolean = false,
        realtime: Boolean = false,
        liveScale: Float = 1f,
        velocityY: Float = 0f,
    ) = CanvasViewportMotionInput(
        viewportRect = rect,
        stableScale = 1f,
        liveScale = liveScale,
        isMoving = moving,
        isFastScrolling = fastScrolling,
        zoomUnsettled = zoom,
            realtimeInk = realtime,
            documentVelocityY = velocityY,
        )
}
