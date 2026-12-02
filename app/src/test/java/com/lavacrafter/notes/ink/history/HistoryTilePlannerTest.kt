// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryTilePlannerTest {
    private val identity = HistoryContentIdentity(
        noteId = 7L,
        branchId = "main",
        sourceInstanceId = 9,
        contentRevision = 11L,
        hiddenStrokeIds = emptyList(),
        geometrySignature = 13,
    )
    private val stamp = HistoryCompletionStamp(3L, 5L, 11L, 7L, "main", "reuse")

    @Test
    fun viewportMovementInsideFixedCellKeepsHighIdentityStable() {
        val scene = scene(pageCount = 1)

        val first = plan(scene, HistoryRect(10f, 10f, 100f, 100f))
        val moved = plan(scene, HistoryRect(20f, 20f, 110f, 110f))

        assertEquals(first.visibleHigh.map { it.key }, moved.visibleHigh.map { it.key })
        assertEquals(setOf(HistoryHighKey(scene.pages.single().identity, HistoryScaleBucketId(1_000), 0, 0)),
            first.visibleHigh.mapTo(linkedSetOf()) { it.key })
    }

    @Test
    fun crossingFixedCellAddsOnlyEnteringHighKey() {
        val scene = scene(pageCount = 1)

        val first = plan(scene, HistoryRect(400f, 0f, 500f, 100f))
        val crossed = plan(scene, HistoryRect(500f, 0f, 600f, 100f))

        assertEquals(setOf(0), first.visibleHigh.map { (it.key as HistoryHighKey).tileX }.toSet())
        assertEquals(setOf(0, 1), crossed.visibleHigh.map { (it.key as HistoryHighKey).tileX }.toSet())
    }

    @Test
    fun drawTimeHighLookupDoesNotEnumerateOversizedViewportOrChangeBuckets() {
        val scene = scene(pageCount = 1)
        val page = scene.pages.single()
        val bucket = HistoryScaleBucketId(1_000)

        assertEquals(
            listOf(HistoryHighKey(page.identity, bucket, 1, 0)),
            HistoryTilePlanner.visibleHighKeys(page, HistoryRect(600f, 0f, 700f, 100f), bucket, 1),
        )
        assertEquals(null, HistoryTilePlanner.visibleHighKeys(
            page, HistoryRect(400f, 0f, 600f, 100f), bucket, 1,
        ))
        assertEquals(emptyList<HistoryHighKey>(), HistoryTilePlanner.visibleHighKeys(
            page, HistoryRect(2_000f, 0f, 2_100f, 100f), bucket, 1,
        ))
    }

    @Test
    fun fastMovePlansCacheReadCoverageWithoutEnqueuingHighRaster() {
        val scene = scene(pageCount = 1)
        val viewport = HistoryRect(500f, 0f, 600f, 100f)
        val fast = HistoryTilePlanner.plan(
            scene = scene,
            viewport = viewport,
            targetHighBucket = HistoryScaleBucketId(1_000),
            includeVisibleHigh = false,
            guardPolicy = HistoryHighGuardPolicy.NONE,
            includeAdjacentBase = false,
            completionStamp = stamp,
            demandRevision = 2L,
        )
        val pan = plan(scene, viewport)

        assertTrue(fast.visibleHigh.isEmpty())
        assertTrue(fast.requiredRequests.none { it.key is HistoryHighKey })
        assertEquals(pan.visibleHighKeys, fast.visiblePresentationHighKeys)
        assertEquals(setOf(0, 1), fast.visiblePresentationHighKeys.mapTo(linkedSetOf()) { it.tileX })
    }

    @Test
    fun settledDemandContainsVisibleBaseHighGuardAndAdjacentBase() {
        val scene = scene(pageCount = 3)
        val viewport = HistoryRect(100f, 1_100f, 400f, 1_400f)

        val demand = HistoryTilePlanner.plan(
            scene = scene,
            viewport = viewport,
            targetHighBucket = HistoryScaleBucketId(1_000),
            includeVisibleHigh = true,
            guardPolicy = HistoryHighGuardPolicy.ONE_RING,
            includeAdjacentBase = true,
            completionStamp = stamp,
            demandRevision = 8L,
        )

        assertEquals(setOf(1L), demand.visibleBase.map { it.key.pageIdentity.pageId }.toSet())
        assertTrue(demand.visibleHigh.isNotEmpty())
        assertTrue(demand.guardHigh.isNotEmpty())
        assertEquals(setOf(0L, 2L), demand.nearPageBase.map { it.key.pageIdentity.pageId }.toSet())
        assertTrue(demand.guardHigh.none { it.key in demand.visibleHighKeys })
    }

    @Test
    fun lookaheadBandPlansGuardHighOnThePageTheMotionEntersNext() {
        val scene = scene(pageCount = 2)
        val viewport = HistoryRect(100f, 600f, 400f, 980f)
        val band = HistoryMotionPolicy.lookaheadBand(viewport, HistoryMotionState.FAST_MOVE, false, true, true,
            com.lavacrafter.notes.ink.ScrollDirection.Down)!!
        fun plan(includeVisibleHigh: Boolean) = HistoryTilePlanner.plan(
            scene = scene,
            viewport = viewport,
            targetHighBucket = HistoryScaleBucketId(1_000),
            includeVisibleHigh = includeVisibleHigh,
            guardPolicy = HistoryHighGuardPolicy.NONE,
            includeAdjacentBase = false,
            completionStamp = stamp,
            demandRevision = 1L,
            lookaheadBand = band,
        )

        val demand = plan(includeVisibleHigh = true)

        assertEquals(setOf(0L), demand.visibleHigh.map { it.key.pageIdentity.pageId }.toSet())
        assertTrue("the next page is not visible yet but its entering band is planned",
            demand.guardHigh.any { it.key.pageIdentity.pageId == 1L })
        assertTrue(demand.guardHigh.all { it.priority == HistoryRasterPriority.GUARD_HIGH })
        assertTrue(demand.guardHigh.none { it.key in demand.visibleHighKeys })
        assertEquals(demand.guardHigh.size, demand.guardHighKeys.size)
        assertTrue("no BASE for the band", demand.visibleBase.none { it.key.pageIdentity.pageId == 1L })
        assertTrue("no band work while visible HIGH is not owed", plan(includeVisibleHigh = false).guardHigh.isEmpty())
    }

    @Test
    fun smallVisibleSetPlansOnlyTheSurroundingRingWithUnchangedRequestGeometry() {
        val scene = scene(pageCount = 1)
        val page = scene.pages.single()
        val bucket = HistoryScaleBucketId(1_000)
        val demand = HistoryTilePlanner.plan(
            scene = scene,
            viewport = HistoryRect(600f, 600f, 650f, 650f),
            targetHighBucket = bucket,
            includeVisibleHigh = true,
            guardPolicy = HistoryHighGuardPolicy.ONE_RING,
            includeAdjacentBase = false,
            completionStamp = stamp,
            demandRevision = 1L,
        )

        assertEquals(setOf(HistoryHighKey(page.identity, bucket, 1, 1)), demand.visibleHighKeys)
        assertEquals(
            setOf(0 to 0, 1 to 0, 0 to 1),
            demand.guardHigh.map { (it.key as HistoryHighKey).let { key -> key.tileX to key.tileY } }.toSet(),
        )
        assertEquals(demand.guardHighKeys.size, demand.guardHigh.size)
        assertTrue(demand.guardHigh.all { it.priority == HistoryRasterPriority.GUARD_HIGH && it.widthPx > 0 })
    }

    @Test
    fun baseRasterIsFixedAndCappedForHugePage() {
        val page = page(pageId = 1L, index = 0, top = 0f, width = 10_000f, height = 20_000f)
        val scene = HistoryInkSceneSnapshot(identity, 1L, false, listOf(page))

        val request = plan(scene, HistoryRect(0f, 0f, 100f, 100f)).visibleBase.single()

        assertTrue(request.renderScale < HISTORY_BASE_RASTER_SCALE)
        assertTrue(request.widthPx <= 2_048)
        assertTrue(request.heightPx <= 2_048)
    }

    @Test
    fun highRequestCarriesPaddedRasterAndUnpaddedCore() {
        val scene = scene(pageCount = 1)

        val request = plan(scene, HistoryRect(500f, 100f, 600f, 200f)).visibleHigh
            .first { (it.key as HistoryHighKey).tileX == 0 }

        assertTrue(request.renderDocumentRect.right > request.coreDocumentRect.right)
        assertEquals(0f, request.coreDocumentRect.left, 0f)
        assertFalse(request.renderDocumentRect == request.coreDocumentRect)
    }

    @Test
    fun highCoreCropUsesExactPixelGridAcrossEveryScaleBucket() {
        val page = page(pageId = 1L, index = 0, top = 0f, width = 5_000f, height = 1_000f)
        val scene = HistoryInkSceneSnapshot(identity, 1L, false, listOf(page))

        HistoryScaleBucketPolicy.DEFAULT_BUCKETS.forEach { bucket ->
            val demand = HistoryTilePlanner.plan(
                scene = scene,
                viewport = page.identity.documentRect,
                targetHighBucket = bucket,
                includeVisibleHigh = true,
                guardPolicy = HistoryHighGuardPolicy.NONE,
                includeAdjacentBase = false,
                completionStamp = stamp,
                demandRevision = 1L,
            )
            val interiorRequests = demand.visibleHigh
                .filter { (it.key as HistoryHighKey).tileX > 0 && it.coreBitmapRect.right < it.widthPx }
            assertTrue("bucket=$bucket", interiorRequests.isNotEmpty())
            interiorRequests.forEach { request ->
                assertEquals("bucket=$bucket key=${request.key}", 32, request.coreBitmapRect.left)
                assertEquals(HISTORY_HIGH_TILE_EDGE_PX, request.coreBitmapRect.width)
                assertTrue(request.coreBitmapRect.right <= request.widthPx)
            }
        }
    }

    @Test
    fun sameTileCoordinatesOnDifferentScaleGridsAreDifferentCacheIdentities() {
        val page = scene(pageCount = 1).pages.single()
        val low = HistoryTilePlanner.visibleHighKeys(
            page, HistoryRect(0f, 0f, 100f, 100f), HistoryScaleBucketId(1_000), 1,
        )!!.single()
        val high = HistoryTilePlanner.visibleHighKeys(
            page, HistoryRect(0f, 0f, 100f, 100f), HistoryScaleBucketId(1_250), 1,
        )!!.single()

        assertEquals(low.tileX, high.tileX)
        assertEquals(low.tileY, high.tileY)
        assertFalse("scale bucket is part of exact tile identity", low == high)
        val lowRect = HistoryTilePlanner.coreRectFor(low)!!
        val highRect = HistoryTilePlanner.coreRectFor(high)!!
        val onlyLowRegion = HistoryRect(450f, 10f, 480f, 20f)
        assertTrue(lowRect.intersects(onlyLowRegion))
        assertFalse(highRect.intersects(onlyLowRegion))
        val changedRegion = page.identity.copy(documentRect = HistoryRect(0f, 0f, 900f, 900f))
        assertFalse("page geometry is part of exact tile identity", low.pageIdentity ==
            HistoryPageIdentity(changedRegion.content, changedRegion.pageId, changedRegion.pageIndex, changedRegion.documentRect))
    }

    @Test
    fun rasterRequestsPreserveSceneYAxisDirection() {
        val normal = scene(pageCount = 1)
        val inverted = normal.copy(invertYAxis = true)

        assertFalse(plan(normal, HistoryRect(0f, 0f, 100f, 100f)).visibleBase.single().invertYAxis)
        assertTrue(plan(inverted, HistoryRect(0f, 0f, 100f, 100f)).visibleBase.single().invertYAxis)
        assertTrue(plan(inverted, HistoryRect(0f, 0f, 100f, 100f)).visibleHigh.single().invertYAxis)
    }

    @Test
    fun appendDirtySetUsesPaddedRenderRectsAcrossTileBoundary() {
        val scene = scene(pageCount = 1)

        val demand = HistoryTilePlanner.plan(
            scene = scene,
            viewport = HistoryRect(0f, 0f, 900f, 100f),
            targetHighBucket = HistoryScaleBucketId(1_000),
            includeVisibleHigh = true,
            guardPolicy = HistoryHighGuardPolicy.NONE,
            includeAdjacentBase = false,
            completionStamp = stamp,
            demandRevision = 1L,
            mutationKind = HistoryMutationKind.APPEND,
            mutationDirtyBoundsByPageId = mapOf(0L to listOf(HistoryRect(520f, 10f, 521f, 20f))),
            appendStrokeIds = setOf(42),
        )

        assertEquals(setOf(0, 1), demand.mutationDirtyVisibleHighKeys.mapTo(linkedSetOf()) { it.tileX })
    }

    @Test
    fun finerResidentCoverageReplacesVisibleAndPresentationKeysWithValidRequests() {
        val scene = scene(pageCount = 1)
        val viewport = HistoryRect(0f, 0f, 900f, 900f)
        val demand = plan(scene, viewport)
        val page = scene.pages.single()
        val residents = HistoryTilePlanner.visibleHighKeys(page, viewport, HistoryScaleBucketId(1_500), 20)!!

        val reused = HistoryTilePlanner.reuseResidentHigh(demand, viewport, 1f, Long.MAX_VALUE,
            isResident = { false }, residentIntersecting = { _, _ -> residents })

        assertEquals(residents.toSet(), reused.visibleHighKeys)
        assertEquals(residents.toSet(), reused.visiblePresentationHighKeys)
        assertEquals(residents.size, reused.visibleHigh.size)
        assertTrue(reused.visibleHigh.all { it.priority == HistoryRasterPriority.VISIBLE_HIGH &&
            it.completionStamp == stamp && it.key.pageIdentity == page.identity &&
            it.coreDocumentRect.isValid && it.renderDocumentRect.isValid && it.widthPx > 0 && it.heightPx > 0 })
        val expected = HistoryTilePlanner.plan(scene, viewport, HistoryScaleBucketId(1_500), true,
            HistoryHighGuardPolicy.NONE, false, stamp, demand.revision)
        assertEquals(expected.visibleHigh.associateBy { it.key }, reused.visibleHigh.associateBy { it.key })
    }

    @Test
    fun incompleteOrInvalidResidentCoverageKeepsOriginalVisibleRequest() {
        val scene = scene(pageCount = 1)
        val viewport = HistoryRect(0f, 0f, 400f, 400f)
        val demand = plan(scene, viewport)
        val page = scene.pages.single()
        val finer = HistoryTilePlanner.visibleHighKeys(page, viewport, HistoryScaleBucketId(1_500), 20)!!
        val rejectedSets = listOf(
            finer.drop(1),
            finer.map { it.copy(pageIdentity = it.pageIdentity.copy(documentRect = HistoryRect(0f, 0f, 999f, 900f))) },
            finer.map { it.copy(pageIdentity = it.pageIdentity.copy(content = identity.copy(contentRevision = 12L))) },
            finer.map { it.copy(scaleBucket = HistoryScaleBucketId(500)) },
            finer.map { it.copy(scaleBucket = HistoryScaleBucketId(2_100)) },
        )
        rejectedSets.forEach { rejected ->
            val result = HistoryTilePlanner.reuseResidentHigh(demand, viewport, 1f, Long.MAX_VALUE,
                { false }, { _, _ -> rejected })
            assertEquals("partial/stale/coarse/over-fine coverage: $rejected", demand.visibleHigh, result.visibleHigh)
        }
    }

    @Test
    fun mutationAndInsufficientVisibleByteBudgetDoNotReuseFinerResidents() {
        val scene = scene(pageCount = 1)
        val viewport = HistoryRect(0f, 0f, 900f, 900f)
        val demand = plan(scene, viewport)
        val page = scene.pages.single()
        val residents = HistoryTilePlanner.visibleHighKeys(page, viewport, HistoryScaleBucketId(1_500), 20)!!
        val callback: (HistoryPageIdentity, HistoryRect) -> List<HistoryHighKey> = { _, _ -> residents }
        val mutated = demand.copy(mutationKind = HistoryMutationKind.APPEND)
        val blocked = HistoryTilePlanner.reuseResidentHigh(demand, viewport, 2f, 1L,
            { false }, callback)
        val unchanged = HistoryTilePlanner.reuseResidentHigh(mutated, viewport, 2f, Long.MAX_VALUE,
            { false }, callback)

        assertEquals(demand.visibleHighKeys, blocked.visibleHighKeys)
        assertEquals(demand.visibleHighKeys, unchanged.visibleHighKeys)
    }

    @Test
    fun exactResidentTargetIsKeptWithoutFinerSubstitution() {
        val scene = scene(pageCount = 1)
        val viewport = HistoryRect(0f, 0f, 900f, 900f)
        val demand = plan(scene, viewport)
        val kept = HistoryTilePlanner.reuseResidentHigh(demand, viewport, 1f, Long.MAX_VALUE,
            { it in demand.visibleHighKeys }, { _, _ -> error("exact hits need no coverage query") })

        assertEquals(demand.visibleHighKeys, kept.visibleHighKeys)
        assertEquals(demand.visibleHighKeys, kept.visiblePresentationHighKeys)
        assertEquals(demand.visibleHigh, kept.visibleHigh)
    }

    @Test
    fun reuseCoversOnlyTheVisiblePartAndChoosesTheClosestSufficientGrid() {
        val scene = scene(pageCount = 1)
        val viewport = HistoryRect(20f, 30f, 100f, 100f)
        val demand = plan(scene, viewport)
        val page = scene.pages.single()
        val closest = HistoryHighKey(page.identity, HistoryScaleBucketId(1_250), 0, 0)
        val finer = closest.copy(scaleBucket = HistoryScaleBucketId(1_500))
        val reused = HistoryTilePlanner.reuseResidentHigh(demand, viewport, 1f, Long.MAX_VALUE,
            { false }, { _, _ -> listOf(finer, closest) })

        assertTrue("resident need not cover the offscreen part of the planned tile",
            HistoryTilePlanner.coreRectFor(closest)!!.right < demand.visibleHigh.single().coreDocumentRect.right)
        assertEquals(setOf(closest), reused.visibleHighKeys)
        assertEquals(HistoryScaleBucketId(1_000), reused.targetHighBucket)
    }

    private fun plan(scene: HistoryInkSceneSnapshot, viewport: HistoryRect): HistoryTileDemand =
        HistoryTilePlanner.plan(
            scene = scene,
            viewport = viewport,
            targetHighBucket = HistoryScaleBucketId(1_000),
            includeVisibleHigh = true,
            guardPolicy = HistoryHighGuardPolicy.NONE,
            includeAdjacentBase = false,
            completionStamp = stamp,
            demandRevision = 1L,
        )

    private fun scene(pageCount: Int): HistoryInkSceneSnapshot = HistoryInkSceneSnapshot(
        identity = identity,
        sceneGeneration = 5L,
        invertYAxis = false,
        pages = List(pageCount) { index ->
            page(
                pageId = index.toLong(),
                index = index,
                top = index * 1_000f,
                width = 1_000f,
                height = 900f,
            )
        },
    )

    private fun page(pageId: Long, index: Int, top: Float, width: Float, height: Float): HistoryPageSnapshot {
        val rect = HistoryRect(0f, top, width, top + height)
        return HistoryPageSnapshot(
            identity = HistoryPageIdentity(identity, pageId, index, rect),
            strokes = emptyList(),
        )
    }
}
