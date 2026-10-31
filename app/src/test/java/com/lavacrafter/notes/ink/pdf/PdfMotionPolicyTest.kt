package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfMotionPolicyTest {
    @Test
    fun policyRestrictsSpeculationToSettledAndSmallMove() {
        val settled = PdfMotionPolicy.planFor(PdfViewportMotionState.SETTLED)
        val small = PdfMotionPolicy.planFor(PdfViewportMotionState.SMALL_MOVE)
        val medium = PdfMotionPolicy.planFor(PdfViewportMotionState.MEDIUM_MOVE)
        val fast = PdfMotionPolicy.planFor(PdfViewportMotionState.FAR_OR_FAST_MOVE)
        val realtimeInk = PdfMotionPolicy.planFor(PdfViewportMotionState.REALTIME_INK)

        assertEquals(PdfTileGuardPolicy.ONE_RING, settled.guardPolicy)
        assertTrue(settled.prefetchAdjacentBase)
        assertTrue(small.enqueueNewVisibleHigh)
        assertEquals(PdfTileGuardPolicy.DIRECTIONAL_ONE_RING, small.guardPolicy)
        assertTrue(medium.enqueueNewVisibleHigh)
        assertEquals(PdfTileGuardPolicy.NONE, medium.guardPolicy)
        assertFalse(fast.enqueueNewVisibleHigh)
        assertFalse(fast.retainPendingVisibleHigh)
        assertEquals(PdfTileGuardPolicy.NONE, fast.guardPolicy)
        assertFalse(realtimeInk.enqueueNewVisibleHigh)
        assertEquals(PdfTileGuardPolicy.NONE, realtimeInk.guardPolicy)
        assertTrue(PdfMotionPolicy.planFor(PdfViewportMotionState.ZOOM_UNSETTLED).holdStableScaleBucket)
    }

    @Test
    fun sharedQualityKeepsVisibleHighWhileFarFastOrZoomingButNotWhileInking() {
        listOf(PdfViewportMotionState.FAR_OR_FAST_MOVE, PdfViewportMotionState.ZOOM_UNSETTLED).forEach { state ->
            val plan = PdfMotionPolicy.planFor(state, highRequiredWhileMoving = true)
            assertTrue(plan.enqueueNewVisibleHigh)
            assertEquals(PdfTileGuardPolicy.NONE, plan.guardPolicy)
            assertFalse(plan.prefetchAdjacentBase)
        }
        assertFalse(PdfMotionPolicy.planFor(PdfViewportMotionState.FAR_OR_FAST_MOVE).enqueueNewVisibleHigh)
        assertFalse(PdfMotionPolicy.planFor(PdfViewportMotionState.REALTIME_INK, highRequiredWhileMoving = true)
            .enqueueNewVisibleHigh)
    }

    @Test
    fun unsettledPinchKeepsOneStableBucketUntilItSettles() {
        val buckets = PdfStableScaleBucket()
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
    fun powerThermalGateKeepsVisibleHighButRemovesSpeculativeWork() {
        val plan = PdfMotionPolicy.planFor(
            PdfViewportMotionState.SETTLED,
            speculativeWorkAllowed = false,
        )

        assertTrue(plan.enqueueNewVisibleHigh)
        assertEquals(PdfTileGuardPolicy.NONE, plan.guardPolicy)
        assertFalse(plan.prefetchAdjacentBase)
    }

    @Test
    fun fastMoveRetainsOnlyAlreadyQueuedOrRenderingVisibleHigh() {
        val identity = PdfPageIdentity(1L, "/tmp/simple.pdf", 0)
        val revision = PdfSourceRevision("/tmp/simple.pdf", 1L, 1L)
        val source = java.io.File("/tmp/simple.pdf")
        val requests = (0..3).map { tileX ->
            PdfRasterRequest(
                key = PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), tileX, 0),
                sourceFile = source,
                widthPx = 1,
                heightPx = 1,
                renderScale = 1f,
            )
        }

        val retained = PdfMotionPolicy.pendingVisibleHigh(requests) { key ->
            when (key.tileX) {
                0 -> PdfRasterState.QUEUED
                1 -> PdfRasterState.RENDERING
                2 -> PdfRasterState.CACHED
                else -> PdfRasterState.ABSENT
            }
        }

        assertEquals(listOf(requests[0], requests[1]), retained)
    }

    @Test
    fun staleCompletionRatioChangesOnlyRasterWorkUnitSize() {
        val policy = PdfRasterWorkUnitPolicy(windowSize = 8)

        repeat(3) { policy.recordHighCompletion(stale = false) }
        repeat(5) { policy.recordHighCompletion(stale = true) }
        assertEquals(256, policy.recommendedTileEdgePx)

        repeat(8) { policy.recordHighCompletion(stale = false) }
        assertEquals(PdfTilePlanner.DEFAULT_HIGH_TILE_EDGE_PX, policy.recommendedTileEdgePx)
    }

    @Test
    fun tileIdentityCarriesAdaptiveWorkUnitSize() {
        val identity = PdfPageIdentity(1L, "/tmp/simple.pdf", 0)
        val revision = PdfSourceRevision("/tmp/simple.pdf", 1L, 1L)
        val plan = PdfTilePlanner.plan(
            pageRect = PdfPageTileRect(0f, 0f, 800f, 800f),
            visiblePageRect = PdfPageTileRect(0f, 0f, 800f, 800f),
            identity = identity,
            sourceRevision = revision,
            scaleBucketId = PdfScaleBucketId(1_000),
            fixedTileEdgePx = 256,
        )

        assertTrue(plan.visibleTileKeys.isNotEmpty())
        assertTrue(plan.visibleTileKeys.all { it.fixedTileEdgePx == 256 })
    }

    @Test
    fun settledDemandKeepsItsExistingTileIdentityUntilInteractionResumes() {
        assertEquals(
            512,
            pdfRasterTileEdgeForMotion(
                currentTileEdgePx = 512,
                recommendedTileEdgePx = 256,
                motionState = PdfViewportMotionState.SETTLED,
            ),
        )
        assertEquals(
            256,
            pdfRasterTileEdgeForMotion(
                currentTileEdgePx = 512,
                recommendedTileEdgePx = 256,
                motionState = PdfViewportMotionState.SMALL_MOVE,
            ),
        )
    }
}
