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

    private val reuseIdentity = PdfPageIdentity(1L, "/tmp/simple.pdf", 0)
    private val reuseRevision = PdfSourceRevision("/tmp/simple.pdf", 1L, 1L)
    private val reusePage = PdfPageTileRect(0f, 0f, 800f, 800f)
    private val intermediate = PdfScaleBucketId(8_437)

    private fun reusePlan(bucket: PdfScaleBucketId, visible: PdfPageTileRect, revision: PdfSourceRevision = reuseRevision) =
        PdfTilePlanner.plan(reusePage, visible, reuseIdentity, revision, bucket).visibleTileKeys

    private fun reuse(planned: List<PdfHighTileKey>, resident: List<PdfHighTileKey>, requiredScale: Float = 8f,
                      visible: PdfPageTileRect = reusePage) =
        PdfMotionPolicy.reuseResidentHighWhileMoving(
            planned = planned, pageRect = reusePage, visiblePageRect = visible, selectedBucket = intermediate,
            requiredScale = requiredScale,
            isResident = { it in resident },
            residentIntersecting = { tile ->
                resident.filter { key -> PdfTilePlanner.tileRect(reusePage, key)?.intersection(tile) != null }
            },
        )

    private fun covers(keys: List<PdfHighTileKey>, region: PdfPageTileRect) = com.lavacrafter.notes.ink.rasterRegionsCover(
        com.lavacrafter.notes.performance.QualityRect(region.left.toDouble(), region.top.toDouble(),
            region.right.toDouble(), region.bottom.toDouble()),
        keys.mapNotNull { PdfTilePlanner.tileRect(reusePage, it) }.map {
            com.lavacrafter.notes.performance.QualityRect(it.left.toDouble(), it.top.toDouble(),
                it.right.toDouble(), it.bottom.toDouble())
        })

    @Test
    fun movingDemandReusesFinerResidentTilesInsteadOfAnIntermediateBucket() {
        val visible = PdfPageTileRect(100f, 100f, 300f, 300f)
        val planned = reusePlan(intermediate, visible)
        val resident = reusePlan(PdfScaleBucketId(10_000), reusePage)

        val keys = reuse(planned, resident, visible = visible)

        assertTrue(keys.isNotEmpty())
        assertTrue("no intermediate raster is requested", keys.none { it.scaleBucketId == intermediate })
        assertTrue(keys.all { it in resident })
        assertEquals(keys.size, keys.toSet().size)
        assertTrue("the reused keys still cover the whole planned area", covers(keys, visible))
    }

    @Test
    fun onlyFullyCoveredPlannedTilesAreReplacedAndResidentPlannedTilesStay() {
        val visible = PdfPageTileRect(0f, 0f, 800f, 200f)
        val planned = reusePlan(intermediate, visible)
        val leftHalf = PdfPageTileRect(0f, 0f, 400f, 800f)
        val fine = reusePlan(PdfScaleBucketId(10_000), leftHalf)
        val residentPlanned = planned.last()

        val fineRight = fine.maxOf { PdfTilePlanner.tileRect(reusePage, it)!!.right }

        val keys = reuse(planned, fine + residentPlanned, visible = visible)

        assertTrue(planned.any { key -> key !in keys })
        assertTrue(planned.any { key -> key in keys && key != residentPlanned })
        planned.forEach { key ->
            val tile = PdfTilePlanner.tileRect(reusePage, key)!!.intersection(visible)!!
            assertEquals("tile $tile", tile.right <= fineRight && key != residentPlanned, key !in keys)
        }
        assertTrue(residentPlanned in keys)
        assertTrue(covers(keys, visible))
    }

    @Test
    fun onlyThePlannedTilesVisiblePartMustBeCovered() {
        val visible = PdfPageTileRect(0f, 0f, 20f, 20f)
        val planned = reusePlan(intermediate, visible)
        // One 10x tile (51.2 points) covers the view but not the whole 8.437x tile (60.7 points).
        val resident = reusePlan(PdfScaleBucketId(10_000), visible)
        assertEquals(1, planned.size)
        assertEquals(1, resident.size)

        assertEquals(resident, reuse(planned, resident, visible = visible))
        assertEquals("the whole tile is not covered", planned, reuse(planned, resident, visible = reusePage))
    }

    @Test
    fun otherRevisionCoarserOrTooFineResidentTilesAreNotReused() {
        val visible = PdfPageTileRect(100f, 100f, 300f, 300f)
        val planned = reusePlan(intermediate, visible)
        val otherRevision = PdfSourceRevision("/tmp/simple.pdf", 2L, 2L)

        // Content from another source revision is wrong content and must not be shown.
        assertEquals(planned, reuse(planned, reusePlan(PdfScaleBucketId(10_000), reusePage, otherRevision), visible = visible))
        // Coarser than the planned bucket does not meet the quality target.
        assertEquals(planned, reuse(planned, reusePlan(PdfScaleBucketId(6_750), reusePage), visible = visible))
        // Finer than MAX_REUSE_LINEAR_OVERSAMPLING over the required scale is not reached for.
        assertEquals(planned, reuse(planned, reusePlan(PdfScaleBucketId(10_000), reusePage), requiredScale = 4.9f,
            visible = visible))
        assertEquals(planned, reuse(planned, emptyList(), visible = visible))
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
