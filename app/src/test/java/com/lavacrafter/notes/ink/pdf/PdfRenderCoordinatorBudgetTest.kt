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
    fun highZoomWorkingSetUsesSmallerTilesWithoutReducingRequiredScale() {
        val result = PdfViewportWorkingSetPolicy.resolve(
            visiblePageLocal = PdfPageTileRect(0f, 0f, 1600f, 2560f),
            pageWidthPoints = 1600f,
            pageHeightPoints = 2560f,
            requestedRenderScale = 4f,
            highQualityBudgetBytes = 40 * 1024 * 1024,
            visiblePageCount = 2,
            activeViewportCount = 1,
        )

        assertTrue(result.tileSizePx in setOf(1024, 768, 512, 384, 256, 192, 128))
        assertEquals(4f, result.requiredScale, 0f)
        assertEquals(4f, result.actualScale, 0f)
        assertTrue(result.tileSizePx < PdfPageTilePlanner.DEFAULT_TILE_SIZE_PX)
        assertTrue(result.maxTileSubmissionsPerPass < 6)
        assertTrue(result.exceedsBudgetShare)
    }

    @Test
    fun fittingViewportKeepsRequestedEffectiveScale() {
        val result = PdfViewportWorkingSetPolicy.resolve(
            visiblePageLocal = PdfPageTileRect(0f, 0f, 300f, 400f),
            pageWidthPoints = 600f,
            pageHeightPoints = 900f,
            requestedRenderScale = 2f,
            highQualityBudgetBytes = 40 * 1024 * 1024,
            visiblePageCount = 1,
            activeViewportCount = 1,
        )

        assertEquals(2f, result.requiredScale, 0f)
        assertEquals(2f, result.actualScale, 0f)
        assertTrue(!result.exceedsBudgetShare)
    }

    @Test
    fun extremeBudgetKeepsRequiredAndActualScale() {
        val result = PdfViewportWorkingSetPolicy.resolve(
            visiblePageLocal = PdfPageTileRect(0f, 0f, 350f, 350f),
            pageWidthPoints = 350f,
            pageHeightPoints = 350f,
            requestedRenderScale = 0.75f,
            highQualityBudgetBytes = 1,
            visiblePageCount = 1,
            activeViewportCount = 1,
        )

        assertEquals(0.75f, result.requiredScale, 0f)
        assertEquals(0.75f, result.actualScale, 0f)
        assertTrue(result.maxTileSubmissionsPerPass < 6)
        assertTrue(result.exceedsBudgetShare)
    }

    @Test
    fun fourGbDeviceBudgetNeverLowersRequiredScale() {
        val processBudget = com.lavacrafter.notes.ink.RenderMemoryCoordinator.resolveBudget(memoryClassMb = 4096)
        val pdfBudget = PdfRenderQueuePolicy.resolveCacheBudgetConfig(
            memoryClassMb = 4096,
            totalBudgetOverrideBytes = processBudget.pdfCacheBytes,
        )

        val result = PdfViewportWorkingSetPolicy.resolve(
            visiblePageLocal = PdfPageTileRect(0f, 0f, 500f, 800f),
            pageWidthPoints = 600f,
            pageHeightPoints = 900f,
            requestedRenderScale = 10f,
            highQualityBudgetBytes = pdfBudget.highQualityBudgetBytes,
            visiblePageCount = 2,
            activeViewportCount = 2,
        )

        assertEquals(10f, result.requiredScale, 0f)
        assertEquals(10f, result.actualScale, 0f)
        assertTrue(result.tileSizePx in setOf(1024, 768, 512, 384, 256, 192, 128))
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

    @Test
    fun cacheBudgetKeepsHighLargestWhileGivingLowFifteenPercentSafetyNet() {
        val totalBytes = 100 * 1024 * 1024
        val budget = PdfRenderQueuePolicy.resolveCacheBudgetConfig(
            memoryClassMb = 512,
            totalBudgetOverrideBytes = totalBytes,
        )

        assertEquals(totalBytes, budget.totalBudgetBytes)
        assertEquals((totalBytes * 0.15f).toInt(), budget.lowQualityBudgetBytes)
        assertEquals(budget.lowQualityBudgetBytes, budget.mediumQualityBudgetBytes)
        assertEquals(budget.lowQualityBudgetBytes, budget.nearHighQualityBudgetBytes)
        assertTrue(budget.highQualityBudgetBytes > budget.lowQualityBudgetBytes)
        assertTrue(budget.highQualityBudgetBytes > budget.mediumQualityBudgetBytes)
        assertTrue(budget.lowQualityBudgetBytes / (1024 * 1024) > (totalBytes * 0.08f).toInt() / (1024 * 1024))
    }

    private fun coordinator(): PdfRenderCoordinator {
        val constructor = PdfRenderCoordinator::class.java.getDeclaredConstructor(android.content.Context::class.java)
        constructor.isAccessible = true
        return constructor.newInstance(RuntimeEnvironment.getApplication())
    }
}
