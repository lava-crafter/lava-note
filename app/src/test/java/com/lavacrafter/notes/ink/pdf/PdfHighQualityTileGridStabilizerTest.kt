package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfHighQualityTileGridStabilizerTest {
    @Test
    fun sameScaleDoesNotGrowWithoutRecoveryPermission() {
        val stabilizer = PdfHighQualityTileGridStabilizer()

        assertEquals(512, stabilizer.resolve(1L, 4f, 1024, 512, allowGrowth = false))
        assertEquals(512, stabilizer.resolve(1L, 4f, 1024, 1024, allowGrowth = false))
    }

    @Test
    fun sameScaleCanGrowWhenRecoveryIsAllowed() {
        val stabilizer = PdfHighQualityTileGridStabilizer()
        stabilizer.resolve(1L, 4f, 1024, 256, allowGrowth = false)

        assertEquals(1024, stabilizer.resolve(1L, 4f, 1024, 1024, allowGrowth = true))
    }

    @Test
    fun sameScaleCanStillShrinkAfterRecovery() {
        val stabilizer = PdfHighQualityTileGridStabilizer()
        stabilizer.resolve(1L, 4f, 1024, 256, allowGrowth = false)
        stabilizer.resolve(1L, 4f, 1024, 1024, allowGrowth = true)

        assertEquals(384, stabilizer.resolve(1L, 4f, 768, 384, allowGrowth = false))
    }

    @Test
    fun scaleChangeAllowsPlannedGridImmediately() {
        val stabilizer = PdfHighQualityTileGridStabilizer()
        stabilizer.resolve(1L, 4f, 1024, 256, allowGrowth = false)

        assertEquals(1024, stabilizer.resolve(1L, 5f, 1024, 1024, allowGrowth = false))
    }

    @Test
    fun viewportChoicesRemainIsolatedAndClearable() {
        val stabilizer = PdfHighQualityTileGridStabilizer()
        stabilizer.resolve(1L, 4f, 1024, 256, allowGrowth = false)

        assertEquals(768, stabilizer.resolve(2L, 4f, 768, 768, allowGrowth = false))
        stabilizer.clear(1L)
        assertEquals(1024, stabilizer.resolve(1L, 4f, 1024, 1024, allowGrowth = false))
        stabilizer.clear()
        assertEquals(1024, stabilizer.resolve(2L, 4f, 1024, 1024, allowGrowth = false))
    }

    @Test
    fun tileEdgeNeverFallsBelowPlannerMinimum() {
        val stabilizer = PdfHighQualityTileGridStabilizer()

        assertEquals(
            PdfPageTilePlanner.MIN_TILE_SIZE_PX,
            stabilizer.resolve(1L, 4f, 1, 1, allowGrowth = false),
        )
    }
}
