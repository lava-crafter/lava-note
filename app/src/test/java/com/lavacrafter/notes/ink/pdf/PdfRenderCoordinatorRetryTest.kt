package com.lavacrafter.notes.ink.pdf

import android.os.SystemClock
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred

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
            val splitChildren = PdfRenderRetryPolicy.splitForRetry(request)
            splitChildren.forEach { child ->
                // Keep the child schedules in flight so this legacy-policy test verifies the
                // pressure recovery decision without letting empty test input reach Pdfium.
                inFlightRequests(coordinator)[child.cacheKey()] = CompletableDeferred(null)
            }

            invokeScheduleRetryForFailure(coordinator, request, 10L, PdfRenderFailureReason.CACHE_PROTECTED_BUDGET)

            assertFalse(failureCooldowns(coordinator).containsKey(request.cacheKey()))
            assertTrue(splitChildren.any { child -> inFlightRequests(coordinator).containsKey(child.cacheKey()) })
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

    @Test
    fun invalidVisibleHighFailureIsBlockedWithoutSchedulingAnInfiniteRetry() {
        val source = File.createTempFile("pdf-invalid-visible-high", ".pdf")
        val coordinator = coordinator()
        try {
            val viewportId = 941L
            val generation = 11L
            val request = request(source, viewportId)
            coordinator.updateViewportContext(1L, 0, ScrollDirection.None, false, false, 4f, generation, viewportId)
            coordinator.protectVisibleHighQualityRequests(
                viewportId = viewportId,
                noteId = 1L,
                generation = generation,
                frameId = 1L,
                requests = listOf(request),
            )

            invokeScheduleRetryForFailure(coordinator, request, generation, PdfRenderFailureReason.INVALID_SOURCE_OR_PAGE)

            assertTrue(retryStates(coordinator).isEmpty())
            assertTrue(coordinator.hasPendingVisibleHighQualityWork(viewportId))
        } finally {
            coordinator.clear()
            source.delete()
        }
    }

    @Test
    fun onlyVisibleForegroundHighRequestsCanCreateFinalGridPressure() {
        val source = File.createTempFile("pdf-pressure-scope", ".pdf")
        val coordinator = coordinator()
        try {
            val viewportId = 95L
            val generation = 12L
            coordinator.updateViewportContext(
                1L,
                0,
                ScrollDirection.None,
                false,
                false,
                4f,
                generation,
                viewportId,
            )
            val foreground = request(source, viewportId)
            val nearHigh = foreground.copy(
                quality = PdfRenderQuality.NEAR_HIGH,
                requestClass = PdfRenderRequestClass.MOTION_REFINEMENT,
            )
            val fallback = foreground.copy(requestClass = PdfRenderRequestClass.VISIBLE_FALLBACK)
            val invisible = foreground.copy(visible = false)

            assertFalse(invokeScheduleSmallerVisibleRetries(coordinator, nearHigh, generation))
            assertFalse(invokeScheduleSmallerVisibleRetries(coordinator, fallback, generation))
            assertFalse(invokeScheduleSmallerVisibleRetries(coordinator, invisible, generation))
            assertTrue(pressureStates(coordinator).isEmpty())

            assertTrue(invokeScheduleSmallerVisibleRetries(coordinator, foreground, generation))
            assertEquals(256, pressureStates(coordinator).getValue(viewportId).ceilingPx)
        } finally {
            coordinator.clear()
            source.delete()
        }
    }

    @Test
    fun pressuredGridReturnsToPlannerChoiceAfterCooldownAndSuccessfulAdmissions() {
        val source = File.createTempFile("pdf-pressure-recovery", ".pdf")
        val coordinator = coordinator()
        try {
            val viewportId = 95L
            val request = request(source, viewportId)
            pressureStates(coordinator)[viewportId] = PdfHighQualityTilePressureState(
                requiredScaleBits = 4f.toBits(),
                ceilingPx = 256,
                lastPressureUptimeMs = SystemClock.uptimeMillis(),
                successfulVisibleAdmissions = 0,
            )

            assertEquals(256, coordinator.constrainHighQualityTileSize(viewportId, 4f, 1024))

            pressureStates(coordinator).computeIfPresent(viewportId) { _, state ->
                state.copy(
                    lastPressureUptimeMs =
                        SystemClock.uptimeMillis() - PdfHighQualityTilePressurePolicy.RECOVERY_COOLDOWN_MS,
                )
            }
            repeat(PdfHighQualityTilePressurePolicy.REQUIRED_SUCCESSFUL_VISIBLE_ADMISSIONS) {
                invokeRecordVisibleHighQualityAdmission(coordinator, request)
            }

            assertEquals(1024, coordinator.constrainHighQualityTileSize(viewportId, 4f, 1024))
            assertFalse(pressureStates(coordinator).containsKey(viewportId))
        } finally {
            coordinator.clear()
            source.delete()
        }
    }

    @Test
    fun nearHighAdmissionCannotAdvanceHighPressureRecovery() {
        val source = File.createTempFile("pdf-near-pressure-progress", ".pdf")
        val coordinator = coordinator()
        try {
            val viewportId = 96L
            pressureStates(coordinator)[viewportId] = PdfHighQualityTilePressureState(
                requiredScaleBits = 4f.toBits(),
                ceilingPx = 256,
                lastPressureUptimeMs = 0L,
                successfulVisibleAdmissions = 0,
            )
            val nearHighRequest = request(source, viewportId).copy(
                quality = PdfRenderQuality.NEAR_HIGH,
                requestClass = PdfRenderRequestClass.MOTION_REFINEMENT,
            )

            repeat(PdfHighQualityTilePressurePolicy.REQUIRED_SUCCESSFUL_VISIBLE_ADMISSIONS) {
                invokeRecordVisibleHighQualityAdmission(coordinator, nearHighRequest)
            }

            assertEquals(0, pressureStates(coordinator).getValue(viewportId).successfulVisibleAdmissions)
            assertEquals(256, coordinator.constrainHighQualityTileSize(viewportId, 4f, 1024))
        } finally {
            coordinator.clear()
            source.delete()
        }
    }

    @Test
    fun visibleFallbackHighAdmissionCannotAdvanceFinalGridRecovery() {
        val source = File.createTempFile("pdf-fallback-pressure-progress", ".pdf")
        val coordinator = coordinator()
        try {
            val viewportId = 97L
            pressureStates(coordinator)[viewportId] = PdfHighQualityTilePressureState(
                requiredScaleBits = 4f.toBits(),
                ceilingPx = 256,
                lastPressureUptimeMs = 0L,
                successfulVisibleAdmissions = 0,
            )
            val fallbackRequest = request(source, viewportId).copy(
                requestClass = PdfRenderRequestClass.VISIBLE_FALLBACK,
            )

            repeat(PdfHighQualityTilePressurePolicy.REQUIRED_SUCCESSFUL_VISIBLE_ADMISSIONS) {
                invokeRecordVisibleHighQualityAdmission(coordinator, fallbackRequest)
            }

            assertEquals(0, pressureStates(coordinator).getValue(viewportId).successfulVisibleAdmissions)
        } finally {
            coordinator.clear()
            source.delete()
        }
    }

    @Test
    fun clearViewportRemovesPressureStateAndStabilizedChoice() {
        val coordinator = coordinator()
        try {
            val viewportId = 98L
            pressureStates(coordinator)[viewportId] = PdfHighQualityTilePressureState(
                requiredScaleBits = 4f.toBits(),
                ceilingPx = 256,
                lastPressureUptimeMs = 0L,
                successfulVisibleAdmissions = 0,
            )
            assertEquals(256, coordinator.constrainHighQualityTileSize(viewportId, 4f, 1024))

            coordinator.clearViewport(viewportId)

            assertFalse(pressureStates(coordinator).containsKey(viewportId))
            assertEquals(1024, coordinator.constrainHighQualityTileSize(viewportId, 4f, 1024))
        } finally {
            coordinator.clear()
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

    private fun invokeScheduleSmallerVisibleRetries(
        coordinator: PdfRenderCoordinator,
        request: PdfRenderRequest,
        generation: Long,
    ): Boolean {
        return coordinator.javaClass.getDeclaredMethod(
            "scheduleSmallerVisibleRetries",
            PdfRenderRequest::class.java,
            java.lang.Long.TYPE,
        ).apply { isAccessible = true }.invoke(coordinator, request, generation) as Boolean
    }

    private fun invokeRecordVisibleHighQualityAdmission(
        coordinator: PdfRenderCoordinator,
        request: PdfRenderRequest,
    ) {
        coordinator.javaClass.getDeclaredMethod(
            "recordVisibleHighQualityAdmission",
            PdfRenderRequest::class.java,
        ).apply { isAccessible = true }.invoke(coordinator, request)
    }

    private fun retryCounter(coordinator: PdfRenderCoordinator) = field(coordinator, "retryCounter") as AtomicLong

    @Suppress("UNCHECKED_CAST")
    private fun retryStates(coordinator: PdfRenderCoordinator) =
        field(coordinator, "retryStates") as ConcurrentHashMap<PdfBitmapCacheKey, Any>

    @Suppress("UNCHECKED_CAST")
    private fun failureCooldowns(coordinator: PdfRenderCoordinator) =
        field(coordinator, "failureCooldowns") as ConcurrentHashMap<PdfBitmapCacheKey, Long>

    @Suppress("UNCHECKED_CAST")
    private fun inFlightRequests(coordinator: PdfRenderCoordinator) =
        field(coordinator, "inFlightRequests") as ConcurrentHashMap<PdfBitmapCacheKey, Deferred<PdfBitmapSnapshot?>>

    @Suppress("UNCHECKED_CAST")
    private fun pressureStates(coordinator: PdfRenderCoordinator) =
        field(coordinator, "highQualityTilePressureStates") as
            ConcurrentHashMap<Long, PdfHighQualityTilePressureState>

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
