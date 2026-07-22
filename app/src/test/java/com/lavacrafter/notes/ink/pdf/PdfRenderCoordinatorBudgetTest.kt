package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfRenderCoordinatorBudgetTest {
    @Test
    fun highMemoryDevicesAllowLargerCacheBudget() {
        val coordinator = coordinator()

        val baseline = coordinator.resolveCacheBudgetConfig(memoryClassMb = 128)
        val highMemory = coordinator.resolveCacheBudgetConfig(memoryClassMb = 256)

        assertTrue(highMemory.isHighMemoryDevice)
        assertTrue(highMemory.totalBudgetBytes > baseline.totalBudgetBytes)
        assertTrue(highMemory.mediumQualityBudgetBytes > baseline.mediumQualityBudgetBytes)
        assertTrue(highMemory.highQualityBudgetBytes > highMemory.mediumQualityBudgetBytes)
    }


    @Test
    fun viewportWorkingSetKeepsTargetScaleWhenBudgetShareIsExceeded() {
        val result = PdfViewportWorkingSetPolicy.resolve(
            visiblePageLocal = PdfPageTileRect(0f, 0f, 1600f, 2560f),
            pageWidthPoints = 1600f,
            pageHeightPoints = 2560f,
            requestedRenderScale = 4f,
            highQualityBudgetBytes = 40 * 1024 * 1024,
            visiblePageCount = 2,
            activeViewportCount = 1,
        )

        assertTrue(result.tileSizePx in setOf(1024, 768, 512, 256))
        assertEquals(4f, result.targetScale, 0f)
        assertEquals(4f, result.renderScale, 0f)
        assertTrue(result.exceedsBudgetShare)
        assertTrue(result.estimatedBytes > 20L * 1024L * 1024L)
    }

    @Test
    fun cacheBudgetBucketsSumToTotalBudget() {
        val coordinator = coordinator()
        val budget = coordinator.resolveCacheBudgetConfig(memoryClassMb = 512)

        assertEquals(
            budget.totalBudgetBytes,
            budget.lowQualityBudgetBytes + budget.mediumQualityBudgetBytes +
                budget.nearHighQualityBudgetBytes + budget.highQualityBudgetBytes,
        )
    }

    private fun coordinator(): PdfRenderCoordinator {
        val constructor = PdfRenderCoordinator::class.java.getDeclaredConstructor(android.content.Context::class.java)
        constructor.isAccessible = true
        return constructor.newInstance(RuntimeEnvironment.getApplication())
    }
}
