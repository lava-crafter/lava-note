package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfHighQualityTileGridStabilizerTest {
    @Test
    fun sameScaleDoesNotGrowAfterShrinkButCanShrinkFurther() {
        val stabilizer = PdfHighQualityTileGridStabilizer()

        assertEquals(512, stabilizer.resolve(1L, 4f, 1024, 512))
        assertEquals(512, stabilizer.resolve(1L, 4f, 1024, 1024))
        assertEquals(256, stabilizer.resolve(1L, 4f, 768, 256))
    }

    @Test
    fun scaleChangeResetsChoiceAndViewportsAndClearAreIsolated() {
        val stabilizer = PdfHighQualityTileGridStabilizer()
        stabilizer.resolve(1L, 4f, 1024, 256)

        assertEquals(1024, stabilizer.resolve(1L, 5f, 1024, 1024))
        assertEquals(768, stabilizer.resolve(2L, 4f, 768, 768))
        stabilizer.clear(1L)
        assertEquals(1024, stabilizer.resolve(1L, 5f, 1024, 1024))
        stabilizer.clear()
        assertEquals(1024, stabilizer.resolve(2L, 4f, 1024, 1024))
    }
}
