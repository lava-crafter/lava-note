package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfPageTilePlannerTest {
    @Test
    fun smallViewportMovementKeepsPageLocalTileGridAndKeysStable() {
        val first = PdfPageTilePlanner.tilesForVisiblePage(
            PdfPageTileRect(120f, 80f, 900f, 700f), 5_000f, 4_000f, 2f, tileSizePx = 2048,
        )
        val second = PdfPageTilePlanner.tilesForVisiblePage(
            PdfPageTileRect(121f, 81f, 901f, 701f), 5_000f, 4_000f, 2f, tileSizePx = 2048,
        )

        assertEquals(first, second)
        assertEquals(PdfPageTile(0, 0, 2048, 2048, 2f), first.single())
    }

    @Test
    fun coverageComposesTilesAndHigherScaleCoversLowerScaleRequest() {
        val identity = PdfPageIdentity(1L, "doc.pdf", 0)
        val target = key(identity, width = 2048, height = 1024, scale = 1f, leftPx = 0, topPx = 0)
        val leftHalf = key(identity, width = 2048, height = 2048, scale = 2f, leftPx = 0, topPx = 0)
        val rightHalf = key(identity, width = 2048, height = 2048, scale = 2f, leftPx = 2048, topPx = 0)

        val coverage = PdfPageTileCoverageResolver.resolve(target, listOf(leftHalf, rightHalf))

        assertTrue(coverage.isComplete)
        assertEquals(2, coverage.coveredRegions.size)
        assertTrue(coverage.uncoveredRegions.isEmpty())
    }

    @Test
    fun lowerQualityOrScaleDoesNotCoverHighQualityTarget() {
        val identity = PdfPageIdentity(1L, "doc.pdf", 0)
        val target = key(identity, width = 1024, height = 1024, scale = 2f, leftPx = 0, topPx = 0)
        val lowerScale = key(identity, width = 1024, height = 1024, scale = 1f, leftPx = 0, topPx = 0)
        val medium = lowerScale.copy(quality = PdfRenderQuality.MEDIUM)

        val coverage = PdfPageTileCoverageResolver.resolve(target, listOf(lowerScale, medium))

        assertTrue(!coverage.isComplete)
        assertEquals(listOf(PdfPageTileRect(0f, 0f, 512f, 512f)), coverage.uncoveredRegions)
    }

    @Test
    fun actualScaleBelowRequiredScaleIsNotFinalCoverage() {
        val identity = PdfPageIdentity(1L, "doc.pdf", 0)
        val targetAtActualScale = key(identity, width = 2_000, height = 2_000, scale = 2f, leftPx = 0, topPx = 0)
        val actualScaleTile = targetAtActualScale

        val coverage = PdfPageTileCoverageResolver.resolve(
            target = targetAtActualScale,
            candidates = listOf(actualScaleTile),
            requiredScaleBucket = 4f,
        )

        assertFalse(coverage.isComplete)
        assertEquals(listOf(PdfPageTileRect(0f, 0f, 1_000f, 1_000f)), coverage.uncoveredRegions)
    }

    @Test
    fun highQualityRasterProfileIsRequiredForFinalCoverage() {
        val identity = PdfPageIdentity(1L, "doc.pdf", 0)
        val target = key(identity, width = 1_000, height = 1_000, scale = 1f, leftPx = 0, topPx = 0)
        val mediumRaster = target.copy(quality = PdfRenderQuality.MEDIUM)

        val coverage = PdfPageTileCoverageResolver.resolve(
            target = target,
            candidates = listOf(mediumRaster),
            requiredScaleBucket = 1f,
            requireHighQualityRaster = true,
        )

        assertFalse(coverage.isComplete)
    }

    @Test
    fun nearHighTargetCanComposeNearHighAndHighButNotMedium() {
        val identity = PdfPageIdentity(1L, "doc.pdf", 0)
        val target = key(identity, width = 1_000, height = 1_000, scale = 1f, leftPx = 0, topPx = 0)
            .copy(quality = PdfRenderQuality.NEAR_HIGH)
        val left = key(identity, width = 500, height = 1_000, scale = 1f, leftPx = 0, topPx = 0)
            .copy(quality = PdfRenderQuality.NEAR_HIGH)
        val right = key(identity, width = 500, height = 1_000, scale = 1f, leftPx = 500, topPx = 0)
        val medium = target.copy(quality = PdfRenderQuality.MEDIUM)

        val coverage = PdfPageTileCoverageResolver.resolve(target, listOf(left, right, medium))

        assertTrue(coverage.isComplete)
        assertEquals(setOf(PdfRenderQuality.NEAR_HIGH, PdfRenderQuality.HIGH), coverage.coveredRegions.map { it.cacheKey.quality }.toSet())
    }

    @Test
    fun olderLowerScaleHighQualityCoverageCanBePresentedUntilReplacementIsReady() {
        val identity = PdfPageIdentity(1L, "doc.pdf", 0)
        val olderHighQuality = key(identity, width = 1_000, height = 1_000, scale = 1f, leftPx = 0, topPx = 0)

        val coverage = PdfPageTileCoverageResolver.resolveAnyScale(
            targetRegion = PdfPageTileRect(0f, 0f, 1_000f, 1_000f),
            candidates = listOf(olderHighQuality),
        )

        assertTrue(coverage.isComplete)
        assertEquals(listOf(olderHighQuality), coverage.coveredRegions.map { it.cacheKey })
    }

    @Test
    fun presentedHighCoverageWinsOverNearHighForTheSameRegion() {
        val identity = PdfPageIdentity(1L, "doc.pdf", 0)
        val high = key(identity, width = 1_000, height = 1_000, scale = 1f, leftPx = 0, topPx = 0)
        val nearHigh = high.copy(quality = PdfRenderQuality.NEAR_HIGH, scaleBucket = 2f)

        val coverage = PdfPageTileCoverageResolver.resolvePresentedQuality(
            PdfPageTileRect(0f, 0f, 1_000f, 1_000f),
            listOf(nearHigh, high),
        )

        assertTrue(coverage.isComplete)
        assertEquals(listOf(high), coverage.coveredRegions.map { it.cacheKey })
    }

    @Test
    fun overlappingCandidatesProduceNonOverlappingCoverageAndPreferHigherScale() {
        val identity = PdfPageIdentity(1L, "doc.pdf", 0)
        val target = key(identity, width = 1_000, height = 1_000, scale = 1f, leftPx = 0, topPx = 0)
        val exact = key(identity, width = 1_000, height = 1_000, scale = 1f, leftPx = 0, topPx = 0)
        val higherScale = key(identity, width = 2_000, height = 2_000, scale = 2f, leftPx = 0, topPx = 0)

        val coverage = PdfPageTileCoverageResolver.resolve(target, listOf(exact, higherScale))

        assertTrue(coverage.isComplete)
        assertEquals(listOf(higherScale), coverage.coveredRegions.map { it.cacheKey })
        assertEquals(listOf(PdfPageTileRect(0f, 0f, 1_000f, 1_000f)), coverage.coveredRegions.map { it.region })
    }

    @Test
    fun partiallyOverlappingCandidatesAreClippedBeforeDrawing() {
        val identity = PdfPageIdentity(1L, "doc.pdf", 0)
        val target = key(identity, width = 1_000, height = 1_000, scale = 1f, leftPx = 0, topPx = 0)
        val left = key(identity, width = 700, height = 1_000, scale = 1f, leftPx = 0, topPx = 0)
        val right = key(identity, width = 700, height = 1_000, scale = 1f, leftPx = 300, topPx = 0)

        val coverage = PdfPageTileCoverageResolver.resolve(target, listOf(left, right))

        assertTrue(coverage.isComplete)
        assertEquals(2, coverage.coveredRegions.size)
        val first = coverage.coveredRegions[0].region
        val second = coverage.coveredRegions[1].region
        assertFalse(first.intersection(second) != null)
    }

    private fun key(
        identity: PdfPageIdentity,
        width: Int,
        height: Int,
        scale: Float,
        leftPx: Int,
        topPx: Int,
    ) = PdfBitmapCacheKey(
        identity = identity,
        widthPx = width,
        heightPx = height,
        quality = PdfRenderQuality.HIGH,
        scaleBucket = scale,
        isWholePage = false,
        offsetX = -leftPx.toFloat(),
        offsetY = -topPx.toFloat(),
    )
}
