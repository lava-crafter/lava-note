package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfOverviewWarmupPolicyTest {
    @Test
    fun capsWarmupAtTwelvePagesFromFirstPage() {
        assertEquals((0 until 12).toList(), PdfOverviewWarmupPolicy.pageIndices(pageCount = 100, anchorPageIndex = 0))
    }

    @Test
    fun ordersMiddleAnchorThenAlternatingForwardAndBackwardPages() {
        assertEquals(
            listOf(10, 11, 9, 12, 8, 13, 7, 14, 6, 15, 5, 16),
            PdfOverviewWarmupPolicy.pageIndices(pageCount = 30, anchorPageIndex = 10),
        )
    }

    @Test
    fun clampsAnchorAndReturnsOnlyUniqueInRangePages() {
        val planned = PdfOverviewWarmupPolicy.pageIndices(pageCount = 5, anchorPageIndex = 99)

        assertEquals(listOf(4, 3, 2, 1, 0), planned)
        assertEquals(planned.size, planned.toSet().size)
        assertTrue(planned.all { it in 0 until 5 })
    }
}
