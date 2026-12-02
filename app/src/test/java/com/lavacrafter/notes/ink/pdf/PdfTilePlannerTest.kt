// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfTilePlannerTest {
    @Test
    fun equalTileCoordinatesOnDifferentBucketsAndEdgesDescribeDifferentRegions() {
        val page = PdfPageTileRect(0f, 0f, 1_000f, 1_000f)
        val identity = PdfPageIdentity(1L, "source.pdf", 0)
        val revision = PdfSourceRevision.unversioned("source.pdf")
        val key = PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), 1, 0, 512)
        val smallerGrid = key.copy(scaleBucketId = PdfScaleBucketId(2_000))
        val smallerUnit = key.copy(fixedTileEdgePx = 256)
        assertEquals(PdfTilePlanner.tileRect(page, smallerGrid), PdfTilePlanner.tileRect(page, smallerUnit))
        org.junit.Assert.assertNotEquals(PdfTilePlanner.tileRect(page, key), PdfTilePlanner.tileRect(page, smallerGrid))
        val region = PdfPageTileRect(300f, 10f, 400f, 20f)
        assertFalse(PdfDrawTile(key, PdfTilePlanner.tileRect(page, key)!!).intersects(region))
        assertTrue(PdfDrawTile(smallerGrid, PdfTilePlanner.tileRect(page, smallerGrid)!!).intersects(region))
    }

    private val identity = PdfPageIdentity(42L, "/documents/example.pdf", 3)
    private val revision = PdfSourceRevision("/documents/example.pdf", 100L, 200L)
    private val bucket = PdfScaleBucketId.fromRasterScale(1f)

    @Test
    fun keyIdentityUsesRevisionAndDiscreteBucketRatherThanViewportState() {
        val first = PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), 2, 4)
        val sameBucketZoom = PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), 2, 4)
        val changedRevision = first.copy(sourceRevision = revision.copy(lastModified = 201L))
        val changedBucket = first.copy(scaleBucketId = PdfScaleBucketId(1_250))

        assertEquals(first, sameBucketZoom)
        assertNotEquals(first, changedRevision)
        assertNotEquals(first, changedBucket)
        assertEquals(1f, first.scaleBucket.rasterScale, 0f)
        assertTrue(PdfScaleBucketId(750) < PdfScaleBucketId(1_000))
    }

    @Test
    fun scalePolicySelectsFixedCeilingBucketsAndFallsBackAtMaximum() {
        val buckets = PdfScaleBucketPolicy.DEFAULT_BUCKETS

        assertEquals(PdfScaleBucketId(750), PdfScaleBucketPolicy.select(0.7f))
        assertEquals(PdfScaleBucketId(1_000), PdfScaleBucketPolicy.select(1f))
        assertEquals(PdfScaleBucketId(1_250), PdfScaleBucketPolicy.select(1.01f))
        assertEquals(PdfScaleBucketId(10_000), PdfScaleBucketPolicy.select(100f))
        assertTrue(buckets.zipWithNext().all { (lower, upper) ->
            upper.rasterScale / lower.rasterScale <= PdfScaleBucketPolicy.MAX_LINEAR_OVERSAMPLING
        })
        assertTrue(PdfScaleBucketPolicy.isWithinMaxLinearOversampling(PdfScaleBucketId(1_250), 1.01f))
        assertTrue(PdfScaleBucketPolicy.linearOversampling(PdfScaleBucketId(1_250), 1.01f) <= 1.25f)
    }

    @Test
    fun scaleBucketConstructionRoundsPhysicalFloatNoiseToDiscretePermille() {
        assertEquals(PdfScaleBucketId(1_001), PdfScaleBucketId.fromRasterScale(1.001f))
        assertEquals(1.001f, PdfScaleBucketId(1_001).rasterScale, 0f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun scalePolicyRejectsInfiniteRequiredScale() {
        PdfScaleBucketPolicy.select(Float.POSITIVE_INFINITY)
    }

    @Test
    fun viewportMovementWithinGridKeepsKeysStableAndBoundaryOnlyAddsEdgeTile() {
        val page = PdfPageTileRect(0f, 0f, 2_000f, 2_000f)
        val stable = listOf(1f, 10f, 100f).map { shift ->
            PdfTilePlanner.plan(page, PdfPageTileRect(600f + shift, 600f, 900f + shift, 900f), identity, revision, bucket)
                .visibleTileKeys
        }
        assertEquals(stable.first(), stable[1])
        assertEquals(stable.first(), stable[2])

        val before = PdfTilePlanner.plan(page, PdfPageTileRect(10f, 10f, 510f, 500f), identity, revision, bucket)
        val after = PdfTilePlanner.plan(page, PdfPageTileRect(10f, 10f, 513f, 500f), identity, revision, bucket)
        assertEquals(before.visibleTileKeys, after.visibleTileKeys - PdfHighTileKey(identity, revision, bucket, 1, 0))
        assertEquals(listOf(PdfHighTileKey(identity, revision, bucket, 1, 0)), after.visibleTileKeys - before.visibleTileKeys)
    }

    @Test
    fun randomPlansCoverClippedViewportWithoutDuplicatesOrPageOverflow() {
        val random = Random(7_291)
        repeat(1_000) { index ->
            val pageLeft = random.nextInt(-300, 301).toFloat()
            val pageTop = random.nextInt(-300, 301).toFloat()
            val page = PdfPageTileRect(
                pageLeft,
                pageTop,
                pageLeft + random.nextInt(1, 3_000),
                pageTop + random.nextInt(1, 3_000),
            )
            val visible = PdfPageTileRect(
                pageLeft + random.nextInt(-500, 3_500),
                pageTop + random.nextInt(-500, 3_500),
                pageLeft + random.nextInt(-500, 3_500),
                pageTop + random.nextInt(-500, 3_500),
            ).normalized()
            val selectedBucket = PdfScaleBucketPolicy.DEFAULT_BUCKETS[random.nextInt(PdfScaleBucketPolicy.DEFAULT_BUCKETS.size)]
            val result = PdfTilePlanner.plan(page, visible, identity.copy(pageIndex = index), revision, selectedBucket)
            val clipped = page.intersection(visible)

            assertEquals(result.visibleTileKeys.size, result.visibleTileKeys.toSet().size)
            if (clipped == null) {
                assertTrue(result.visibleTileKeys.isEmpty())
            } else {
                assertFalse(result.visibleTileKeys.isEmpty())
                val coveredArea = result.visibleTileKeys.sumOf { key ->
                    val tile = PdfTilePlanner.tileRect(page, key)!!
                    val overlap = tile.intersection(clipped)!!
                    overlap.width.toDouble() * overlap.height.toDouble()
                }
                assertEquals(
                    clipped.width.toDouble() * clipped.height.toDouble(),
                    coveredArea,
                    0.01,
                )
                result.visibleTileKeys.forEach { key ->
                    val tile = PdfTilePlanner.tileRect(page, key)
                    assertNotNull(tile)
                    tile!!
                    assertTrue(tile.left >= page.left)
                    assertTrue(tile.top >= page.top)
                    assertTrue(tile.right <= page.right)
                    assertTrue(tile.bottom <= page.bottom)
                }
                coverageSamples(clipped).forEach { (x, y) ->
                    assertTrue("case=$index point=($x,$y)", result.visibleTileKeys.any { key ->
                        PdfTilePlanner.tileRect(page, key)!!.contains(x, y)
                    })
                }
            }
        }
    }

    @Test
    fun pageEdgeProducesTinyClippedLastTile() {
        val page = PdfPageTileRect(0f, 0f, 1_025f, 1_025f)
        val result = PdfTilePlanner.plan(page, page, identity, revision, bucket)

        assertEquals(9, result.visibleTileKeys.size)
        assertEquals(PdfTileGridSize(3, 3, 1_025, 1_025), PdfTilePlanner.gridSize(page, bucket))
        assertEquals(PdfPageTileRect(1_024f, 1_024f, 1_025f, 1_025f), PdfTilePlanner.tileRect(page, result.visibleTileKeys.last()))
        assertNull(PdfTilePlanner.tileRect(page, bucket, 3, 2))
    }

    @Test
    fun plannerReturnsNoDemandForInvalidGeometry() {
        val invalidPage = PdfPageTileRect(0f, 0f, Float.NaN, 100f)
        val validPage = PdfPageTileRect(0f, 0f, 100f, 100f)

        assertEquals(
            PdfTilePlannerResult(emptyList(), emptyList()),
            PdfTilePlanner.plan(invalidPage, validPage, identity, revision, bucket),
        )
        assertEquals(
            PdfTileGridSize(0, 0, 0, 0),
            PdfTilePlanner.gridSize(invalidPage, bucket),
        )
    }

    @Test
    fun oneRingGuardIsDisjointRowMajorAndClippedToGrid() {
        val page = PdfPageTileRect(0f, 0f, 1_025f, 1_025f)
        val result = PdfTilePlanner.plan(
            page, PdfPageTileRect(513f, 513f, 1_000f, 1_000f), identity, revision, bucket,
            guardPolicy = PdfTileGuardPolicy.ONE_RING,
        )

        assertEquals(listOf(PdfHighTileKey(identity, revision, bucket, 1, 1)), result.visibleTileKeys)
        assertEquals(8, result.guardTileKeys.size)
        assertTrue(result.visibleTileKeys.toSet().intersect(result.guardTileKeys.toSet()).isEmpty())
        assertEquals(result.guardTileKeys.sortedWith(compareBy<PdfHighTileKey> { it.tileY }.thenBy { it.tileX }), result.guardTileKeys)
        result.guardTileKeys.forEach { key -> assertNotNull(PdfTilePlanner.tileRect(page, key)) }

        val edge = PdfTilePlanner.plan(
            page, PdfPageTileRect(0f, 0f, 10f, 10f), identity, revision, bucket,
            guardPolicy = PdfTileGuardPolicy.ONE_RING,
        )
        assertEquals(listOf(PdfHighTileKey(identity, revision, bucket, 0, 0)), edge.visibleTileKeys)
        assertEquals(listOf(PdfHighTileKey(identity, revision, bucket, 1, 0), PdfHighTileKey(identity, revision, bucket, 0, 1), PdfHighTileKey(identity, revision, bucket, 1, 1)), edge.guardTileKeys)
    }

    @Test
    fun directionalOneRingIncludesOnlyTheLeadingGridRow() {
        val page = PdfPageTileRect(0f, 0f, 1_536f, 1_536f)
        val visible = PdfPageTileRect(513f, 513f, 1_000f, 1_000f)

        val down = PdfTilePlanner.plan(
            page, visible, identity, revision, bucket,
            guardPolicy = PdfTileGuardPolicy.DIRECTIONAL_ONE_RING,
            guardDirection = PdfTileGuardDirection.BOTTOM,
        )
        val up = PdfTilePlanner.plan(
            page, visible, identity, revision, bucket,
            guardPolicy = PdfTileGuardPolicy.DIRECTIONAL_ONE_RING,
            guardDirection = PdfTileGuardDirection.TOP,
        )

        assertEquals(listOf(PdfHighTileKey(identity, revision, bucket, 1, 2)), down.guardTileKeys)
        assertEquals(listOf(PdfHighTileKey(identity, revision, bucket, 1, 0)), up.guardTileKeys)
        assertTrue(down.visibleTileKeys.toSet().intersect(down.guardTileKeys.toSet()).isEmpty())
        assertTrue(up.visibleTileKeys.toSet().intersect(up.guardTileKeys.toSet()).isEmpty())
    }

    @Test
    fun directionalGuardWithoutDirectionDoesNotSpeculate() {
        val page = PdfPageTileRect(0f, 0f, 1_536f, 1_536f)

        val result = PdfTilePlanner.plan(
            page, PdfPageTileRect(513f, 513f, 1_000f, 1_000f), identity, revision, bucket,
            guardPolicy = PdfTileGuardPolicy.DIRECTIONAL_ONE_RING,
        )

        assertTrue(result.guardTileKeys.isEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun guardPolicyRejectsMoreThanOneRing() {
        PdfTileGuardPolicy.fromRingCount(2)
    }

    private fun PdfPageTileRect.normalized(): PdfPageTileRect = PdfPageTileRect(
        min(left, right), min(top, bottom), max(left, right), max(top, bottom),
    )

    private fun PdfPageTileRect.contains(x: Float, y: Float): Boolean =
        x >= left && x <= right && y >= top && y <= bottom

    private fun coverageSamples(rect: PdfPageTileRect): List<Pair<Float, Float>> {
        val epsilonX = min(0.01f, rect.width / 4f)
        val epsilonY = min(0.01f, rect.height / 4f)
        return listOf(
            rect.left + epsilonX to rect.top + epsilonY,
            rect.right - epsilonX to rect.top + epsilonY,
            rect.left + epsilonX to rect.bottom - epsilonY,
            rect.right - epsilonX to rect.bottom - epsilonY,
            (rect.left + rect.right) / 2f to (rect.top + rect.bottom) / 2f,
        )
    }
}
