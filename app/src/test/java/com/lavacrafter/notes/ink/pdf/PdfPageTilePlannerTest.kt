package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfPageTilePlannerTest {
    @Test
    fun smallViewportMovementKeepsPageLocalTileGridAndKeysStable() {
        val first = PdfPageTilePlanner.tilesForVisiblePage(
            PdfPageTileRect(120f, 80f, 900f, 700f), 5_000f, 4_000f, 2f,
        )
        val second = PdfPageTilePlanner.tilesForVisiblePage(
            PdfPageTileRect(121f, 81f, 901f, 701f), 5_000f, 4_000f, 2f,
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
