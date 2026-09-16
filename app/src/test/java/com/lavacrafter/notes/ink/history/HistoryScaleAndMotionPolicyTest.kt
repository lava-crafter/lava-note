package com.lavacrafter.notes.ink.history

import com.lavacrafter.notes.ink.HistoryViewportInteraction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
    fun zoomAndFastMoveHoldBucketAndDoNotCreateNewHighWork() {
        listOf(HistoryMotionState.ZOOM_UNSETTLED, HistoryMotionState.FAST_MOVE).forEach { state ->
            val plan = HistoryMotionPolicy.planFor(state)
            assertTrue(plan.holdStableHighBucket)
            assertFalse(plan.enqueueVisibleHigh)
            assertFalse(plan.includeHighGuard)
        }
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
}
