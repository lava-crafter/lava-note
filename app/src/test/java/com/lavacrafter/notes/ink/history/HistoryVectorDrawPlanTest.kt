// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import org.junit.Assert.*
import org.junit.Test

class HistoryVectorDrawPlanTest {
    @Test fun unionAndReplacementAreDisjointAndPreserveUnrepairedPixels() {
        val remaining = remainingHistoryRects(listOf(HistoryRect(0f, 0f, 10f, 10f),
            HistoryRect(5f, 0f, 15f, 10f)), listOf(HistoryRect(0f, 0f, 4f, 10f)))
        assertTrue(remaining.exact)
        assertEquals(110.0, remaining.area!!, 0.0)
        remaining.rects.forEachIndexed { index, rect ->
            assertFalse(rect.intersects(HistoryRect(0f, 0f, 4f, 10f)))
            assertTrue(remaining.rects.drop(index + 1).none(rect::intersects))
        }
    }

    @Test fun fragmentationOverflowRemainsConservativeAndMarksAreaUnknown() {
        val original = HistoryRect(0f, 0f, 100f, 100f)
        val result = remainingHistoryRects(listOf(original), listOf(HistoryRect(25f, 25f, 75f, 75f)), limit = 1)
        assertFalse(result.exact)
        assertNull(result.area)
        assertEquals(listOf(original), result.rects)
    }

    @Test fun completeClearReplacementLeavesNoVectorCandidates() {
        val rect = HistoryRect(0f, 0f, 100f, 100f)
        val result = remainingHistoryRects(listOf(rect), listOf(rect))
        assertTrue(result.exact)
        assertTrue(result.rects.isEmpty())
        assertEquals(0.0, result.area!!, 0.0)
    }
}
