package com.lavacrafter.notes.ink

import org.junit.Assert.assertEquals
import org.junit.Test

class PageBackgroundPrefetchPolicyTest {
    @Test
    fun settledPrefetchRestoresTwoPageMediumRadius() {
        assertEquals(
            listOf(5, 4, 6, 3, 7),
            PageBackgroundPrefetchPolicy.mediumPageIndices(20, 5, ScrollDirection.None, false, false),
        )
    }

    @Test
    fun fastDownwardPrefetchStartsAtCenterThenPrioritizesForwardPages() {
        assertEquals(
            listOf(5, 6, 7, 8, 9, 10, 11, 12, 13),
            PageBackgroundPrefetchPolicy.mediumPageIndices(20, 5, ScrollDirection.Down, true, false),
        )
    }

    @Test
    fun zoomOutKeepsMediumRangeNarrowAndLowRangeSymmetric() {
        assertEquals(listOf(5, 4, 6), PageBackgroundPrefetchPolicy.mediumPageIndices(20, 5, ScrollDirection.Down, false, true))
        assertEquals(listOf(5, 4, 6, 3, 7, 2, 8, 1, 9), PageBackgroundPrefetchPolicy.lowPageIndices(20, 5, ScrollDirection.Down, false, true))
    }
}
