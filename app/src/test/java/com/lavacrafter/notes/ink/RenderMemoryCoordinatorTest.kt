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
            budget.pdfCacheBytes + budget.historyCacheBytes + budget.historyScratchBytes +
                budget.imageCacheBytes + budget.reserveBytes,
        )
        assertTrue(budget.totalBytes <= 384 * 1024 * 1024)
        assertTrue(budget.historyCacheBytes > budget.pdfCacheBytes)
        assertTrue(budget.imageCacheBytes > 0)
    }

    @Test
    fun largerMemoryClassGetsLargerButCappedRenderBudget() {
        val low = RenderMemoryCoordinator.resolveBudget(memoryClassMb = 128)
        val high = RenderMemoryCoordinator.resolveBudget(memoryClassMb = 1024)

        assertTrue(high.totalBytes > low.totalBytes)
        assertEquals(384 * 1024 * 1024, high.totalBytes)
    }

    @Test
    fun registeredHistoryBytesParticipateInProcessUsage() {
        val renderer = object : InkHistoryRenderer {
            override fun render(
                canvas: android.graphics.Canvas,
                state: InkHistoryRenderState,
                strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
            ) = Unit

            override fun residentBitmapBytes(): Long = 1234L
        }
        RenderMemoryCoordinator.registerHistoryRenderer(renderer)

        assertTrue(RenderMemoryCoordinator.currentHistoryResidentBytes() >= 1234L)
    }
}
