// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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

    @Test
    fun liveRasterTargetDoesNotFreezeAtHistoricalHandoffScale() {
        val tracker = CanvasViewportMotionTracker()
        val anchor = tracker.resolve(input())
        val zoom = tracker.resolve(input(moving = true, zoom = true, liveScale = 10f))
        assertEquals(anchor.anchorGeneration, zoom.anchorGeneration)
        assertEquals(1f, zoom.stableScale, 0f)
        assertEquals(9.5f, zoom.rasterTargetScale, 0f)
        val stop = tracker.resolve(input(liveScale = 10f).copy(stableScale = 10f))
        assertEquals(10f, stop.rasterTargetScale, 0f)
        assertEquals(CanvasMotionQuality.High, stop.quality)
    }

    @Test
    fun cumulativeTravelAndReversalUseRegisteredWindowNotPerFrameDistance() {
        var now = 0L
        val tracker = CanvasViewportMotionTracker { now }
        val base = input(moving = true).copy(source = CanvasMotionSource.ManualPan, phase = CanvasMotionPhase.Contact, operationGeneration = 1L)
        tracker.resolve(base)
        var motion = tracker.resolve(base)
        repeat(10) { index ->
            now += 20L
            motion = tracker.resolve(base.copy(viewportRect = RectF(0f, (index + 1) * 10f, 100f, 100f + (index + 1) * 10f)))
        }
        assertEquals(1f, motion.cumulativeScreenfulDistance, .001f)
        assertEquals(5f, motion.speedScreenfulsPerSecond, .001f)
        assertEquals(CanvasMotionQuality.NearHigh, motion.quality)
        now += 20L
        motion = tracker.resolve(base.copy(viewportRect = RectF(0f, 90f, 100f, 190f)))
        assertEquals(1, motion.directionReversals)
        assertEquals(-1f, motion.directionY, 0f)
    }

    @Test
    fun onlyAdmittedExtremeScrollbarHasLatestViewportExceptionAndNearWins() {
        var now = 0L
        val tracker = CanvasViewportMotionTracker { now }
        val base = input(moving = true).copy(operationGeneration = 1L, source = CanvasMotionSource.ManualPan)
        tracker.resolve(base)
        now = 16L
        val near = tracker.resolve(base.copy(viewportRect = RectF(0f, 20f, 100f, 120f), documentVelocityY = 5000f))
        assertEquals(CanvasMotionQuality.High, near.quality)
        now = 32L
        val manual = tracker.resolve(base.copy(viewportRect = RectF(0f, 400f, 100f, 500f), documentVelocityY = 5000f))
        assertEquals(CanvasMotionQuality.NearHigh, manual.quality)
        now = 48L
        val scrollbar = tracker.resolve(base.copy(source = CanvasMotionSource.Scrollbar, viewportRect = RectF(0f, 500f, 100f, 600f), documentVelocityY = 5000f))
        assertEquals(CanvasMotionQuality.LatestScrollbarViewport, scrollbar.quality)
        now = 64L
        val newOperation = tracker.resolve(base.copy(operationGeneration = 2L, viewportRect = RectF(0f, 500f, 100f, 600f)))
        assertEquals(0f, newOperation.cumulativeScreenfulDistance, 0f)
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
