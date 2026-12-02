// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.tools

import com.lavacrafter.notes.data.BrushKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrushSizeMappingTest {
    @Test
    fun mapsEveryAnchorExactly() {
        assertAnchors(
            BrushSizeFamily.PEN,
            listOf(0.25f, 0.5f, 1f, 2f, 5f, 16f),
        )
        assertAnchors(
            BrushSizeFamily.HIGHLIGHTER,
            listOf(3f, 5f, 8f, 12f, 20f, 40f),
        )
    }

    @Test
    fun mappingIsMonotonicAndRoundTrips() {
        BrushSizeFamily.entries.forEach { family ->
            var previous = Float.NEGATIVE_INFINITY
            (0..100).forEach { step ->
                val fraction = step / 100f
                val size = brushSizeForSlider(family, fraction)
                assertTrue(size >= previous)
                assertEquals(size, brushSizeForSlider(family, sliderForBrushSize(family, size)), 0.0001f)
                previous = size
            }
        }
    }

    @Test
    fun clampsFractionsAndLegacySizesToVisibleRanges() {
        assertEquals(0.25f, brushSizeForSlider(BrushSizeFamily.PEN, -1f), 0f)
        assertEquals(16f, brushSizeForSlider(BrushSizeFamily.PEN, 2f), 0f)
        assertEquals(3f, brushSizeForSlider(BrushSizeFamily.HIGHLIGHTER, -1f), 0f)
        assertEquals(40f, brushSizeForSlider(BrushSizeFamily.HIGHLIGHTER, 2f), 0f)
        assertEquals(0.25f, clampBrushSize(BrushKind.PENCIL, 0f), 0f)
        assertEquals(16f, clampBrushSize(BrushKind.BALLPOINT_PEN, 30f), 0f)
        assertEquals(3f, clampBrushSize(BrushKind.HIGHLIGHTER, 0f), 0f)
        assertEquals(40f, clampBrushSize(BrushKind.HIGHLIGHTER, 80f), 0f)
    }

    @Test
    fun formatsSizesWithoutUnnecessaryTrailingZeros() {
        assertEquals("0.25", formatBrushSize(0.25f))
        assertEquals("0.5", formatBrushSize(0.5f))
        assertEquals("0.8", formatBrushSize(0.8f))
        assertEquals("1", formatBrushSize(1f))
        assertEquals("1.5", formatBrushSize(1.5f))
        assertEquals("12", formatBrushSize(12f))
    }

    private fun assertAnchors(family: BrushSizeFamily, sizes: List<Float>) {
        sizes.forEachIndexed { index, size ->
            assertEquals(size, brushSizeForSlider(family, index / (sizes.size - 1f)), 0f)
        }
    }
}
