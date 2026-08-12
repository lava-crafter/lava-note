package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfSimpleMotionPolicyTest {
    @Test
    fun policyRestrictsSpeculationToSettledAndSmallMove() {
        val settled = PdfSimpleMotionPolicy.planFor(PdfViewportMotionState.SETTLED)
        val small = PdfSimpleMotionPolicy.planFor(PdfViewportMotionState.SMALL_MOVE)
        val medium = PdfSimpleMotionPolicy.planFor(PdfViewportMotionState.MEDIUM_MOVE)
        val fast = PdfSimpleMotionPolicy.planFor(PdfViewportMotionState.FAR_OR_FAST_MOVE)
        val realtimeInk = PdfSimpleMotionPolicy.planFor(PdfViewportMotionState.REALTIME_INK)

        assertEquals(PdfTileGuardPolicy.ONE_RING, settled.guardPolicy)
        assertTrue(settled.prefetchAdjacentBase)
        assertTrue(small.enqueueNewVisibleHigh)
        assertEquals(PdfTileGuardPolicy.DIRECTIONAL_ONE_RING, small.guardPolicy)
        assertTrue(medium.enqueueNewVisibleHigh)
        assertEquals(PdfTileGuardPolicy.NONE, medium.guardPolicy)
        assertFalse(fast.enqueueNewVisibleHigh)
        assertTrue(fast.retainPendingVisibleHigh)
        assertEquals(PdfTileGuardPolicy.NONE, fast.guardPolicy)
        assertFalse(realtimeInk.enqueueNewVisibleHigh)
        assertEquals(PdfTileGuardPolicy.NONE, realtimeInk.guardPolicy)
        assertTrue(PdfSimpleMotionPolicy.planFor(PdfViewportMotionState.ZOOM_UNSETTLED).holdStableScaleBucket)
    }

    @Test
    fun unsettledPinchKeepsOneStableBucketUntilItSettles() {
        val buckets = PdfSimpleStableScaleBucket()
        val initial = buckets.selectForScheduling(1f, holdStableBucket = false)

        repeat(100) { index ->
            val requiredScale = 1.01f + index * 0.05f
            assertEquals(
                initial,
                buckets.selectForScheduling(requiredScale, holdStableBucket = true),
            )
        }

        assertEquals(initial, buckets.currentForDrawing(6f))
        assertEquals(
            PdfScaleBucketPolicy.select(6f),
            buckets.selectForScheduling(6f, holdStableBucket = false),
        )
    }

    @Test
    fun fastMoveRetainsOnlyAlreadyQueuedOrRenderingVisibleHigh() {
        val identity = PdfPageIdentity(1L, "/tmp/simple.pdf", 0)
        val revision = PdfSourceRevision("/tmp/simple.pdf", 1L, 1L)
        val source = java.io.File("/tmp/simple.pdf")
        val requests = (0..3).map { tileX ->
            PdfSimpleRasterRequest(
                key = PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), tileX, 0),
                sourceFile = source,
                widthPx = 1,
                heightPx = 1,
                renderScale = 1f,
            )
        }

        val retained = PdfSimpleMotionPolicy.pendingVisibleHigh(requests) { key ->
            when (key.tileX) {
                0 -> PdfRasterState.QUEUED
                1 -> PdfRasterState.RENDERING
                2 -> PdfRasterState.CACHED
                else -> PdfRasterState.ABSENT
            }
        }

        assertEquals(listOf(requests[0], requests[1]), retained)
    }
}
