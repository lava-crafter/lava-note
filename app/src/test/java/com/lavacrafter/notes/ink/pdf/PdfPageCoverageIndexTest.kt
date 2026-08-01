package com.lavacrafter.notes.ink.pdf

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfPageCoverageIndexTest {
    private val identity = PdfPageIdentity(1L, "doc.pdf", 0)
    private val revision = PdfSourceRevision("doc.pdf", 100L, 10L)

    @Test
    fun highCoverageRejectsLowerScaleCandidates() {
        val lowerScale = snapshot(key(width = 1_000, height = 1_000, scale = 1f))
        val index = index(high = listOf(lowerScale))

        val coverage = index.resolveHighQuality(request(actualScale = 2f, requiredScale = 2f))

        assertFalse(coverage.isComplete)
        assertTrue(coverage.coveredRegions.isEmpty())
    }

    @Test
    fun highCoverageAcceptsHigherScaleOverlappingTile() {
        val higherScale = snapshot(key(width = 2_000, height = 2_000, scale = 2f))
        val index = index(high = listOf(higherScale))

        val coverage = index.resolveHighQuality(request(actualScale = 1f, requiredScale = 1f))

        assertTrue(coverage.isComplete)
        assertEquals(listOf(higherScale.cacheKey), coverage.coveredRegions.map { it.snapshot.cacheKey })
    }

    @Test
    fun cacheKeyCoverageAcceptsHigherScaleOverlappingTile() {
        val higherScale = snapshot(key(width = 2_000, height = 2_000, scale = 2f))
        val index = index(high = listOf(higherScale))

        val coverage = index.resolveHighQuality(key(scale = 1f))

        assertTrue(coverage.isComplete)
        assertEquals(listOf(higherScale.cacheKey), coverage.coveredRegions.map { it.snapshot.cacheKey })
    }

    @Test
    fun exactCacheKeyCoverageUsesTheCapturedSnapshotDirectly() {
        val exact = snapshot(key(width = 1_000, height = 1_000, scale = 1f))
        val index = index(high = listOf(exact))

        val coverage = index.resolveHighQuality(key(width = 1_000, height = 1_000, scale = 1f))

        assertTrue(coverage.isComplete)
        assertEquals(listOf(exact.cacheKey), coverage.coveredRegions.map { it.snapshot.cacheKey })
    }

    @Test
    fun highCoverageRejectsDifferentSourceRevision() {
        val staleRevision = revision.copy(lastModified = revision.lastModified - 1L)
        val stale = snapshot(key(sourceRevision = staleRevision))
        val index = index(high = listOf(stale))

        val coverage = index.resolveHighQuality(request())

        assertEquals(0, index.highCandidateCount)
        assertFalse(coverage.isComplete)
    }

    @Test
    fun nearHighCoverageUsesHighBeforeNearHigh() {
        val high = snapshot(key(scale = 1f, quality = PdfRenderQuality.HIGH))
        val nearHigh = snapshot(key(scale = 2f, quality = PdfRenderQuality.NEAR_HIGH))
        val index = index(high = listOf(high), nearHigh = listOf(nearHigh))

        val coverage = index.resolveNearHighQuality(
            request(
                actualScale = 1f,
                requiredScale = 2f,
                quality = PdfRenderQuality.NEAR_HIGH,
            ),
        )

        assertTrue(coverage.isComplete)
        assertEquals(listOf(PdfRenderQuality.HIGH), coverage.coveredRegions.map { it.snapshot.cacheKey.quality })
    }

    @Test
    fun highCoverageFromKeysExcludesRetainedNearHigh() {
        val retained = snapshot(key(scale = 1f, quality = PdfRenderQuality.NEAR_HIGH))
        val index = index(nearHigh = listOf(retained))

        val coverage = index.resolveHighQualityFromKeys(
            targetRegion = PdfPageTileRect(0f, 0f, 1_000f, 1_000f),
            keys = setOf(retained.cacheKey),
        )

        assertFalse(coverage.isComplete)
        assertTrue(coverage.coveredRegions.isEmpty())
    }

    @Test
    fun presentedCoverageAllowsRetainedNearHighAtLowerScale() {
        val retained = snapshot(key(scale = 1f, quality = PdfRenderQuality.NEAR_HIGH))
        val index = index(nearHigh = listOf(retained))

        val coverage = index.resolvePresentedQuality(
            targetRegion = PdfPageTileRect(0f, 0f, 1_000f, 1_000f),
            keys = setOf(retained.cacheKey),
        )

        assertTrue(coverage.isComplete)
        assertEquals(listOf(retained.cacheKey), coverage.coveredRegions.map { it.snapshot.cacheKey })
    }

    @Test
    fun recycledSnapshotsAreExcludedAtIndexCreation() {
        val recycled = snapshot(key())
        recycled.bitmap.recycle()

        val index = index(high = listOf(recycled))
        val coverage = index.resolveHighQuality(request())

        assertEquals(0, index.snapshotCount)
        assertFalse(coverage.isComplete)
    }


    @Test
    fun viewportNormalizationPreservesFinalDemandAndScalesTileGeometry() {
        val oversized = request(
            actualScale = 4f,
            requiredScale = 8f,
            width = PdfRenderScalePolicy.MAX_RENDER_DIMENSION * 2,
            height = PdfRenderScalePolicy.MAX_RENDER_DIMENSION,
        ).copy(
            offsetX = -8_000f,
            offsetY = -4_000f,
        )

        val normalized = oversized.normalizePdfViewportRequest()

        assertEquals(PdfRenderScalePolicy.MAX_RENDER_DIMENSION, normalized.widthPx)
        assertEquals(PdfRenderScalePolicy.MAX_RENDER_DIMENSION / 2, normalized.heightPx)
        assertEquals(2f, normalized.actualScaleBucket)
        assertEquals(8f, normalized.requiredScaleBucket)
        assertEquals(-4_000f, normalized.offsetX)
        assertEquals(-2_000f, normalized.offsetY)
    }

    @Test
    fun indexedCoverageMatchesLegacyCoverageForMixedTiles() {
        val target = key(width = 1_000, height = 1_000, scale = 1f)
        val left = key(width = 500, height = 1_000, scale = 1f, leftPx = 0)
        val rightHigherScale = key(width = 1_000, height = 2_000, scale = 2f, leftPx = 1_000)
        val index = index(high = listOf(snapshot(left), snapshot(rightHigherScale)))

        val legacy = PdfPageTileCoverageResolver.resolve(target, listOf(left, rightHigherScale))
        val indexed = index.resolveHighQuality(request())

        assertEquals(legacy.isComplete, indexed.isComplete)
        assertEquals(legacy.uncoveredRegions, indexed.uncoveredRegions)
        assertEquals(legacy.coveredRegions.map { it.cacheKey }, indexed.coveredRegions.map { it.snapshot.cacheKey })
        assertEquals(legacy.coveredRegions.map { it.region }, indexed.coveredRegions.map { it.region })
    }

    @Test
    fun finalHighCoverageFixtureIsCompleteAcrossAllVisibleTileRegions() {
        val left = snapshot(key(width = 500, height = 1_000, leftPx = 0))
        val right = snapshot(key(width = 500, height = 1_000, leftPx = 500))
        val coverage = index(high = listOf(left, right)).resolveHighQuality(
            request(width = 1_000, height = 1_000),
        )

        assertTrue(coverage.isComplete)
        assertTrue(coverage.uncoveredRegions.isEmpty())
        assertEquals(
            setOf(left.cacheKey, right.cacheKey),
            coverage.coveredRegions.map { it.snapshot.cacheKey }.toSet(),
        )
    }

    @Test
    fun spatialIndexLimitsEachRequestToNearbyCandidates() {
        val snapshots = (0 until 20).map { index ->
            snapshot(key(width = 100, height = 100, leftPx = index * 500))
        }
        val candidates = snapshots.map { cached ->
            PdfCoverageCandidate(
                snapshot = cached,
                pageRegion = PdfPageTileCoverageResolver.rectFor(cached.cacheKey),
            )
        }
        val spatialIndex = PdfCoverageSpatialIndex(candidates)
        val request = request(width = 100, height = 100)
        val targetRegion = PdfPageTileCoverageResolver.rectFor(request.cacheKey())

        assertEquals(20, spatialIndex.candidateCount)
        assertEquals(1, spatialIndex.candidatesForRegion(targetRegion).size)
        assertTrue(index(high = snapshots).resolveHighQuality(request).isComplete)
    }

    @Test
    fun repeatedResolutionUsesStableCapturedSnapshotSet() {
        val left = snapshot(key(width = 500, height = 1_000, leftPx = 0))
        val mutableSnapshots = mutableListOf(left)
        val index = index(high = mutableSnapshots)
        val right = snapshot(key(width = 500, height = 1_000, leftPx = 500))
        mutableSnapshots += right

        val first = index.resolveHighQuality(request())
        val second = index.resolveHighQuality(request())

        assertFalse(first.isComplete)
        assertEquals(first, second)
        assertEquals(listOf(left.cacheKey), second.coveredRegions.map { it.snapshot.cacheKey })
        assertSame(left, index.snapshotsForKeys(listOf(left.cacheKey)).single())
        assertTrue(index.snapshotsForKeys(listOf(right.cacheKey)).isEmpty())
    }

    @Test
    fun targetRegionExcludesOffscreenCandidatesFromTheCapturedIndex() {
        val visible = snapshot(key(width = 500, height = 1_000, leftPx = 0))
        val offscreen = snapshot(key(width = 500, height = 1_000, leftPx = 500))
        val index = PdfPageCoverageIndex.create(
            identity = identity,
            sourceRevision = revision,
            highSnapshots = listOf(visible, offscreen),
            nearHighSnapshots = emptyList(),
            targetRegion = PdfPageTileRect(0f, 0f, 500f, 1_000f),
        )

        assertEquals(1, index.snapshotCount)
        assertEquals(1, index.highCandidateCount)
    }

    private fun index(
        high: Collection<PdfBitmapSnapshot> = emptyList(),
        nearHigh: Collection<PdfBitmapSnapshot> = emptyList(),
    ): PdfPageCoverageIndex = PdfPageCoverageIndex.create(
        identity = identity,
        sourceRevision = revision,
        highSnapshots = high,
        nearHighSnapshots = nearHigh,
    )

    private fun request(
        actualScale: Float = 1f,
        requiredScale: Float = actualScale,
        quality: PdfRenderQuality = PdfRenderQuality.HIGH,
        width: Int = 1_000,
        height: Int = 1_000,
    ): PdfRenderRequest = PdfRenderRequest(
        identity = identity,
        sourceFile = File("doc.pdf"),
        sourceRevision = revision,
        widthPx = width,
        heightPx = height,
        quality = quality,
        scaleBucket = actualScale,
        requiredScaleBucket = requiredScale,
        visible = true,
        nearVisible = true,
    )

    private fun key(
        width: Int = 1_000,
        height: Int = 1_000,
        scale: Float = 1f,
        leftPx: Int = 0,
        topPx: Int = 0,
        quality: PdfRenderQuality = PdfRenderQuality.HIGH,
        sourceRevision: PdfSourceRevision = revision,
    ): PdfBitmapCacheKey = PdfBitmapCacheKey(
        identity = identity,
        sourceRevision = sourceRevision,
        widthPx = width,
        heightPx = height,
        quality = quality,
        scaleBucket = scale,
        isWholePage = false,
        offsetX = -leftPx.toFloat(),
        offsetY = -topPx.toFloat(),
    )

    private fun snapshot(key: PdfBitmapCacheKey): PdfBitmapSnapshot = PdfBitmapSnapshot(
        cacheKey = key,
        bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888),
        renderWidthPx = key.widthPx,
        renderHeightPx = key.heightPx,
        createdAtUptimeMs = 1L,
    )
}
