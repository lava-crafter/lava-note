package com.lavacrafter.notes.ink.pdf

import android.os.SystemClock
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.ConcurrentHashMap

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfSnapshotRequestStatusTest {
    @Test
    fun missingSourceIsRejectedWithoutScheduling() {
        val request = request(File("/definitely/missing.pdf"))

        assertEquals(PdfSnapshotRequestStatus.REJECTED, coordinator().requestSnapshot(request).status)
    }

    @Test
    fun cooldownAndInFlightAreReportedWithoutEnqueueingAgain() {
        val source = File.createTempFile("pdf-request-status", ".pdf")
        try {
            val coordinator = coordinator()
            val request = request(source)
            val key = request.cacheKey()
            failureCooldowns(coordinator)[key] = SystemClock.elapsedRealtime()

            val cooldown = coordinator.requestSnapshot(request)

            assertEquals(PdfSnapshotRequestStatus.COOLDOWN, cooldown.status)
            assertTrue((cooldown.retryAtUptimeMs ?: 0L) > SystemClock.uptimeMillis())

            failureCooldowns(coordinator).clear()
            inFlightRequests(coordinator)[key] = CompletableDeferred(null)
            assertEquals(PdfSnapshotRequestStatus.IN_FLIGHT, coordinator.requestSnapshot(request).status)
        } finally {
            source.delete()
        }
    }

    private fun request(file: File) = PdfRenderRequest(
        identity = PdfPageIdentity(42L, file.absolutePath, 0),
        sourceFile = file,
        widthPx = 256,
        heightPx = 256,
        quality = PdfRenderQuality.HIGH,
        scaleBucket = 1f,
        visible = true,
        nearVisible = true,
        isWholePage = true,
    )

    private fun coordinator(): PdfRenderCoordinator {
        val constructor = PdfRenderCoordinator::class.java.getDeclaredConstructor(android.content.Context::class.java)
        constructor.isAccessible = true
        return constructor.newInstance(RuntimeEnvironment.getApplication())
    }

    @Suppress("UNCHECKED_CAST")
    private fun failureCooldowns(coordinator: PdfRenderCoordinator) =
        coordinator.javaClass.getDeclaredField("failureCooldowns").apply { isAccessible = true }
            .get(coordinator) as ConcurrentHashMap<PdfBitmapCacheKey, Long>

    @Suppress("UNCHECKED_CAST")
    private fun inFlightRequests(coordinator: PdfRenderCoordinator) =
        coordinator.javaClass.getDeclaredField("inFlightRequests").apply { isAccessible = true }
            .get(coordinator) as ConcurrentHashMap<PdfBitmapCacheKey, kotlinx.coroutines.Deferred<PdfBitmapSnapshot?>>
}
