// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import android.graphics.RectF
import com.lavacrafter.notes.canvas.render.CanvasViewportMotionSnapshot
import com.lavacrafter.notes.canvas.render.CanvasViewportMotionState
import com.lavacrafter.notes.ink.HistoryViewportInteraction
import com.lavacrafter.notes.ink.HistoryViewportMotion
import com.lavacrafter.notes.ink.ScrollDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryScaleAndMotionPolicyTest {
    @Test
    fun configuredBucketsAreBoundedAndSelectUpward() {
        assertTrue(HistoryScaleBucketPolicy.validate())
        assertEquals(HistoryScaleBucketId(1_250), HistoryScaleBucketPolicy.select(1.1f))
        assertEquals(HistoryScaleBucketId(10_000), HistoryScaleBucketPolicy.select(20f))
        assertEquals(HistoryScaleBucketId(8_437), HistoryScaleBucketPolicy.select(8f))
        assertEquals(HistoryScaleBucketId(10_000), HistoryScaleBucketPolicy.select(10f))
    }

    @Test
    fun lookaheadBandOnlyForMovingStatesThatOweHighAndOnlyAheadOfTheMotion() {
        val viewport = HistoryRect(0f, 400f, 1_000f, 800f)
        fun band(state: HistoryMotionState, smallPan: Boolean = false, required: Boolean = true,
                 speculative: Boolean = true, direction: ScrollDirection = ScrollDirection.Down) =
            HistoryMotionPolicy.lookaheadBand(viewport, state, smallPan, required, speculative, direction)

        assertEquals(HistoryRect(0f, 800f, 1_000f, 900f), band(HistoryMotionState.FAST_MOVE))
        assertEquals(HistoryRect(0f, 300f, 1_000f, 400f), band(HistoryMotionState.PAN, direction = ScrollDirection.Up))
        listOf(
            band(HistoryMotionState.SETTLED), band(HistoryMotionState.ZOOM_UNSETTLED), band(HistoryMotionState.REALTIME_INK),
            band(HistoryMotionState.PAN, smallPan = true), band(HistoryMotionState.FAST_MOVE, required = false),
            band(HistoryMotionState.FAST_MOVE, speculative = false), band(HistoryMotionState.FAST_MOVE, direction = ScrollDirection.None),
        ).forEach { assertEquals(null, it) }
    }

    @Test
    fun zoomAndFastMoveHoldBucketAndDoNotCreateNewHighWork() {
        listOf(HistoryMotionState.ZOOM_UNSETTLED, HistoryMotionState.FAST_MOVE).forEach { state ->
            val plan = HistoryMotionPolicy.planFor(state)
            assertTrue(plan.holdStableHighBucket)
            assertFalse(plan.enqueueVisibleHigh)
            assertFalse(plan.includeHighGuard)
        }
    }

    @Test
    fun sharedQualityKeepsVisibleHighWhileFastOrZoomingButNotWhileInking() {
        listOf(HistoryMotionState.ZOOM_UNSETTLED, HistoryMotionState.FAST_MOVE).forEach { state ->
            val plan = HistoryMotionPolicy.planFor(state, highRequiredWhileMoving = true)
            assertTrue(plan.enqueueVisibleHigh)
            assertFalse(plan.includeHighGuard)
            assertFalse(plan.includeAdjacentBase)
        }
        assertFalse(HistoryMotionPolicy.planFor(HistoryMotionState.REALTIME_INK, highRequiredWhileMoving = true).enqueueVisibleHigh)
    }

    @Test
    fun settledCreatesVisibleHighGuardAndAdjacentBase() {
        val plan = HistoryMotionPolicy.planFor(HistoryMotionState.SETTLED)

        assertTrue(plan.enqueueVisibleHigh)
        assertTrue(plan.includeHighGuard)
        assertTrue(plan.includeAdjacentBase)
        assertFalse(plan.holdStableHighBucket)
    }

    @Test
    fun ordinaryPanRequestsNewlyVisibleHighWithoutSpeculativeGuardWork() {
        val plan = HistoryMotionPolicy.planFor(HistoryMotionState.PAN)

        assertTrue(plan.enqueueVisibleHigh)
        assertFalse(plan.includeHighGuard)
        assertFalse(plan.includeAdjacentBase)
        assertTrue(plan.holdStableHighBucket)
    }

    @Test
    fun realtimeInkOverridesViewportState() {
        assertEquals(
            HistoryMotionState.REALTIME_INK,
            HistoryMotionPolicy.stateFor(HistoryViewportInteraction.Settled, realtimeInk = true),
        )
    }

    @Test
    fun stableBucketChangesOnlyAfterMotionSettles() {
        val bucket = HistoryStableScaleBucket()
        assertEquals(HistoryScaleBucketId(1_000), bucket.select(1f, holdStable = false))
        assertEquals(HistoryScaleBucketId(1_000), bucket.select(2f, holdStable = true))
        assertEquals(HistoryScaleBucketId(2_440), bucket.select(2f, holdStable = false))
    }

    @Test
    fun smallSlowPanUsesOneRingButMediumAndFarSlowOnlyDemandVisibleHigh() {
        val slow = HistoryViewportMotion(40f, 0f, 10L)
        val small = HistoryMovingQualityPolicy.resolve(motion(CanvasViewportMotionState.SmallMove, 0.2f), slow, false)
        val medium = HistoryMovingQualityPolicy.resolve(motion(CanvasViewportMotionState.MediumMove, 1f), slow, false)
        val far = HistoryMovingQualityPolicy.resolve(motion(CanvasViewportMotionState.FarOrFastMove, 3.5f), slow, false)
        assertEquals(HistoryViewportInteraction.Pan, small.interaction)
        assertTrue(small.smallPan)
        assertTrue(HistoryMotionPolicy.planFor(HistoryMotionState.PAN, small.smallPan).includeHighGuard)
        listOf(medium, far).forEach {
            assertEquals(HistoryViewportInteraction.Pan, it.interaction)
            assertFalse(it.smallPan)
            val plan = HistoryMotionPolicy.planFor(HistoryMotionState.PAN, it.smallPan)
            assertTrue(plan.enqueueVisibleHigh)
            assertFalse(plan.includeHighGuard)
            assertFalse(plan.includeAdjacentBase)
        }
    }

    @Test
    fun realFastRawFastStaleAndJumpStayCacheOnlyUntilHold() {
        val far = motion(CanvasViewportMotionState.FarOrFastMove, 4f)
        val fast = HistoryViewportMotion(350f, 0f, 10L)
        val stale = fast.copy(sampleAgeMs = 300L)
        val jumped = HistoryViewportMotion.Unreliable
        listOf(
            HistoryMovingQualityPolicy.resolve(far, fast, false),
            HistoryMovingQualityPolicy.resolve(far, HistoryViewportMotion(40f, 0f, 10L), true),
            HistoryMovingQualityPolicy.resolve(far, stale, false),
            HistoryMovingQualityPolicy.resolve(far, jumped, false),
        ).forEach { assertEquals(HistoryViewportInteraction.FastPanOrFling, it.interaction) }
        val held = HistoryMovingQualityPolicy.resolve(far, stale, true, heldWithoutMove = true)
        assertEquals(HistoryViewportInteraction.Pan, held.interaction)
        assertFalse(held.smallPan)
        assertTrue(HistoryMotionPolicy.planFor(HistoryMotionState.PAN).enqueueVisibleHigh)
        assertEquals(
            HistoryViewportInteraction.Settled,
            HistoryMovingQualityPolicy.resolve(motion(CanvasViewportMotionState.Settled, 0f), stale, false).interaction,
        )
        assertEquals(
            HistoryViewportInteraction.Zoom,
            HistoryMovingQualityPolicy.resolve(motion(CanvasViewportMotionState.ZoomUnsettled, 4f), stale, false, true).interaction,
        )
    }

    private fun motion(state: CanvasViewportMotionState, distance: Float) = CanvasViewportMotionSnapshot(
        state = state,
        stableViewportRect = RectF(0f, 0f, 100f, 100f),
        currentViewportRect = RectF(400f, 0f, 500f, 100f),
        stableScale = 1f, liveScale = 1f, screenfulDistance = distance,
        documentVelocityX = 350f, documentVelocityY = 0f, anchorGeneration = 1L,
    )
}
