package com.lavacrafter.notes.ink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderMemoryCoordinatorTest {
    @Test
    fun componentBudgetsStayWithinUnifiedTotal() {
        val budget = RenderMemoryCoordinator.resolveBudget(memoryClassMb = 512)

        assertEquals(
            budget.totalBytes,
            budget.pdfCacheBytes + budget.historyCacheBytes + budget.historyScratchBytes + budget.reserveBytes,
        )
        assertTrue(budget.totalBytes <= 384 * 1024 * 1024)
        assertTrue(budget.historyCacheBytes > budget.pdfCacheBytes)
    }

    @Test
    fun largerMemoryClassGetsLargerButCappedRenderBudget() {
        val low = RenderMemoryCoordinator.resolveBudget(memoryClassMb = 128)
        val high = RenderMemoryCoordinator.resolveBudget(memoryClassMb = 1024)

        assertTrue(high.totalBytes > low.totalBytes)
        assertEquals(384 * 1024 * 1024, high.totalBytes)
    }
}
