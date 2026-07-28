package com.lavacrafter.notes.ink.pdf

import com.lavacrafter.notes.ink.ScrollDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfRenderCoordinatorRetryTest {
    @Test
    fun cooldownExpiryAutomaticallyRetriesRequestWhileItRemainsVisible() {
        val source = File.createTempFile("pdf-retry", ".pdf")
        val coordinator = coordinator()
        try {
            val request = request(source, viewportId = 91L)
            coordinator.updateViewportContext(1L, 0, ScrollDirection.None, false, false, 4f, 7L, 91L)

            invokeScheduleDelayedRetry(coordinator, request, generation = 7L, delayMs = 25L)

            assertTrue(eventually { retryCounter(coordinator).get() == 1L })
        } finally {
            coordinator.clear()
            source.delete()
        }
    }

    @Test
    fun viewportGenerationChangeCancelsPendingRetry() {
        val source = File.createTempFile("pdf-retry-cancel", ".pdf")
        val coordinator = coordinator()
        try {
            val request = request(source, viewportId = 92L)
            coordinator.updateViewportContext(1L, 0, ScrollDirection.None, false, false, 4f, 8L, 92L)
            invokeScheduleDelayedRetry(coordinator, request, generation = 8L, delayMs = 5_000L)
            assertFalse(retryStates(coordinator).isEmpty())

            coordinator.updateViewportContext(1L, 0, ScrollDirection.None, false, false, 4f, 9L, 92L)

            assertTrue(retryStates(coordinator).isEmpty())
            assertEquals(0L, retryCounter(coordinator).get())
        } finally {
            coordinator.clear()
            source.delete()
        }
    }

    @Test
    fun protectedBudgetRecomputesWithSmallerRequestsWithoutCooldown() {
        val source = File.createTempFile("pdf-protected-budget", ".pdf")
        val coordinator = coordinator()
        try {
            val request = request(source, viewportId = 93L)
            coordinator.updateViewportContext(1L, 0, ScrollDirection.None, false, false, 4f, 10L, 93L)

            invokeScheduleRetryForFailure(coordinator, request, 10L, PdfRenderFailureReason.CACHE_PROTECTED_BUDGET)

            assertTrue(failureCooldowns(coordinator).isEmpty())
            assertEquals(1L, retryCounter(coordinator).get())
            assertEquals(256, coordinator.constrainHighQualityTileSize(93L, 4f, 1024))
        } finally {
            coordinator.clear()
            source.delete()
        }
    }

    @Test
    fun nearHighProtectedBudgetDoesNotShrinkTheFinalHighTileGridAndEntersCooldown() {
        val source = File.createTempFile("pdf-near-protected-budget", ".pdf")
        val coordinator = coordinator()
        try {
            val request = request(source, viewportId = 94L).copy(quality = PdfRenderQuality.NEAR_HIGH)
            coordinator.updateViewportContext(1L, 0, ScrollDirection.None, false, false, 4f, 11L, 94L)

            invokeScheduleRetryForFailure(coordinator, request, 11L, PdfRenderFailureReason.CACHE_PROTECTED_BUDGET)

            assertEquals(0L, retryCounter(coordinator).get())
            assertTrue(failureCooldowns(coordinator).isNotEmpty())
            assertEquals(1024, coordinator.constrainHighQualityTileSize(94L, 4f, 1024))
        } finally {
            coordinator.clear()
            source.delete()
        }
    }

    private fun request(source: File, viewportId: Long) = PdfRenderRequest(
        identity = PdfPageIdentity(1L, source.absolutePath, 0),
        sourceFile = source,
        widthPx = 512,
        heightPx = 512,
        quality = PdfRenderQuality.HIGH,
        scaleBucket = 4f,
        requiredScaleBucket = 4f,
        visible = true,
        nearVisible = true,
        viewportId = viewportId,
    )

    private fun coordinator(): PdfRenderCoordinator {
        val constructor = PdfRenderCoordinator::class.java.getDeclaredConstructor(android.content.Context::class.java)
        constructor.isAccessible = true
        return constructor.newInstance(RuntimeEnvironment.getApplication())
    }

    private fun invokeScheduleDelayedRetry(
        coordinator: PdfRenderCoordinator,
        request: PdfRenderRequest,
        generation: Long,
        delayMs: Long,
    ) {
        coordinator.javaClass.getDeclaredMethod(
            "scheduleDelayedRetry",
            PdfRenderRequest::class.java,
            java.lang.Long.TYPE,
            java.lang.Long.TYPE,
            PdfRenderFailureReason::class.java,
        ).apply { isAccessible = true }.invoke(coordinator, request, generation, delayMs, PdfRenderFailureReason.RENDER_ERROR)
    }

    private fun invokeScheduleRetryForFailure(
        coordinator: PdfRenderCoordinator,
        request: PdfRenderRequest,
        generation: Long,
        reason: PdfRenderFailureReason,
    ) {
        coordinator.javaClass.getDeclaredMethod(
            "scheduleRetryForFailure",
            PdfRenderRequest::class.java,
            java.lang.Long.TYPE,
            PdfRenderFailureReason::class.java,
        ).apply { isAccessible = true }.invoke(coordinator, request, generation, reason)
    }

    private fun retryCounter(coordinator: PdfRenderCoordinator) = field(coordinator, "retryCounter") as AtomicLong

    @Suppress("UNCHECKED_CAST")
    private fun retryStates(coordinator: PdfRenderCoordinator) =
        field(coordinator, "retryStates") as ConcurrentHashMap<PdfBitmapCacheKey, Any>

    @Suppress("UNCHECKED_CAST")
    private fun failureCooldowns(coordinator: PdfRenderCoordinator) =
        field(coordinator, "failureCooldowns") as ConcurrentHashMap<PdfBitmapCacheKey, Long>

    private fun field(target: Any, name: String): Any = target.javaClass.getDeclaredField(name).apply {
        isAccessible = true
    }.get(target) ?: error("Missing reflected field $name")

    private fun eventually(timeoutMs: Long = 2_000L, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(10L)
        }
        return condition()
    }
}
