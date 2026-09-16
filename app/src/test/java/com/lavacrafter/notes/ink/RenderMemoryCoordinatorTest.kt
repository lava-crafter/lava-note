package com.lavacrafter.notes.ink

import android.content.ComponentCallbacks2
import com.lavacrafter.notes.ink.image.ImageBitmapDecoder
import com.lavacrafter.notes.ink.image.ImageDecodeResult
import com.lavacrafter.notes.ink.image.ImageDemand
import com.lavacrafter.notes.ink.image.ImageRasterBucket
import com.lavacrafter.notes.ink.image.ImageRasterKey
import com.lavacrafter.notes.ink.image.ImageRasterPriority
import com.lavacrafter.notes.ink.image.ImageRasterRequest
import com.lavacrafter.notes.ink.image.ImageRenderCoordinator
import com.lavacrafter.notes.ink.image.ImageSourceKey
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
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
        val perCanvasCaches = budget.pdfCacheBytes + budget.historyCacheBytes +
            budget.historyScratchBytes + budget.imageCacheBytes
        assertTrue(perCanvasCaches * 3L <= budget.totalBytes.toLong())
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

    @Test
    fun registeredImageCoordinatorReceivesApplicationMemoryTrim() {
        val decodeStarted = CountDownLatch(1)
        val releaseDecode = CountDownLatch(1)
        val coordinator = ImageRenderCoordinator(
            decoder = object : ImageBitmapDecoder {
                override fun decode(request: ImageRasterRequest): ImageDecodeResult {
                    decodeStarted.countDown()
                    releaseDecode.await(2L, TimeUnit.SECONDS)
                    return ImageDecodeResult.Failure
                }
            },
            cacheBytes = 64L * 1024L,
        )
        val source = ImageSourceKey.of(1L, "images/memory.png")
        val request = ImageRasterRequest(
            key = ImageRasterKey(source, ImageRasterBucket(128)),
            sourcePath = "images/memory.png",
            noteId = 1L,
            fileStore = null,
            consumerImageIds = setOf("image"),
            priority = ImageRasterPriority.VISIBLE,
        )
        try {
            RenderMemoryCoordinator.registerImageRenderCoordinator(coordinator)
            coordinator.publishDemand(ImageDemand(1L, listOf(request)))
            assertTrue(decodeStarted.await(2L, TimeUnit.SECONDS))

            RenderMemoryCoordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)

            assertEquals(0, coordinator.snapshot().queuedCount)
            assertEquals(1L, coordinator.snapshot().demandRevision)
        } finally {
            releaseDecode.countDown()
            RenderMemoryCoordinator.unregisterImageRenderCoordinator(coordinator)
            coordinator.close()
        }
    }
}
