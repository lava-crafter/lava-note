// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class HistoryDirtyRegionSetTest {
    private val page = HistoryRect(0f, 0f, 1000f, 1000f)

    @Test fun distantRegionsAreNotBridgedAndContainedRegionsAreRemoved() {
        val result = merge(listOf(HistoryRect(1f, 1f, 3f, 3f), HistoryRect(900f, 900f, 902f, 902f),
            HistoryRect(1.5f, 1.5f, 2f, 2f)))
        assertEquals(2, result.size)
        assertEquals(HistoryRect(1f, 1f, 3f, 3f), result.first())
    }

    @Test fun overlapAndContainmentRemainConservative() {
        val inputs = listOf(HistoryRect(10f, 10f, 20f, 20f), HistoryRect(15f, 15f, 25f, 25f),
            HistoryRect(12f, 12f, 18f, 18f))
        val result = merge(inputs)
        inputs.forEach { rect -> samples(rect).forEach { (x, y) -> assertTrue(result.any { x >= it.left && x <= it.right && y >= it.top && y <= it.bottom }) } }
    }

    @Test fun invalidInputFallsBackToWholePageAndOutsideInputClipsAway() {
        assertEquals(listOf(page), merge(listOf(HistoryRect(Float.NaN, 0f, 2f, 2f))))
        assertTrue(merge(listOf(HistoryRect(1100f, 0f, 1200f, 10f))).isEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidFallbackIsRejectedInsteadOfLosingRepair() {
        HistoryDirtyRegionSet.merge(emptyList(), emptyList(), HistoryRect(Float.NaN, 0f, 1f, 1f))
    }

    @Test fun largeInputsStayBoundedAndDeterministicAndCoverSamples() {
        val random = Random(712)
        val inputs = List(4096) {
            val x = random.nextFloat() * 990f
            val y = random.nextFloat() * 990f
            HistoryRect(x, y, x + 1f + random.nextFloat() * 9f, y + 1f + random.nextFloat() * 9f)
        }
        val result = merge(inputs)
        assertTrue(result.size <= HistoryDirtyRegionSet.MAX_REGIONS)
        assertEquals(result, merge(inputs))
        inputs.forEach { rect -> samples(rect).forEach { (x, y) ->
            assertTrue("uncovered ($x,$y)", result.any { x >= it.left && x <= it.right && y >= it.top && y <= it.bottom })
        } }
    }

    private fun merge(rects: List<HistoryRect>) = HistoryDirtyRegionSet.merge(emptyList(), rects, page)
    private fun samples(r: HistoryRect) = listOf(r.left to r.top, r.right to r.top, r.left to r.bottom,
        r.right to r.bottom, r.centerX to r.centerY)
}
