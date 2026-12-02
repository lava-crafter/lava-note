// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import android.os.Looper
import android.os.Handler
import com.lavacrafter.notes.ink.pdf.PdfPageIdentity
import com.lavacrafter.notes.ink.pdf.PdfPageTileRect
import com.lavacrafter.notes.ink.pdf.PdfPressureReplan
import com.lavacrafter.notes.ink.pdf.PdfPressureReplanReason
import com.lavacrafter.notes.ink.pdf.PdfResourceReady
import com.lavacrafter.notes.ink.pdf.PdfScaleBucketId
import com.lavacrafter.notes.ink.pdf.PdfSourceRevision
import com.lavacrafter.notes.ink.pdf.PdfTilePlanner
import com.lavacrafter.notes.performance.RenderNotificationProbe
import com.lavacrafter.notes.performance.RenderNotificationToken
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class PageBackgroundRendererCallbackThreadTest {
    private val key = PdfTilePlanner.plan(
        PdfPageTileRect(0f, 0f, 100f, 100f), PdfPageTileRect(0f, 0f, 100f, 100f),
        PdfPageIdentity(1L, "document.pdf", 0), PdfSourceRevision("/notes/document.pdf", 100L, 1L),
        PdfScaleBucketId(1_000),
    ).visibleTileKeys.single()

    @Test fun workerReadyDoesNotTouchRendererOrHostBeforeMainDelivery() {
        val renderer = renderer()
        val token = RenderNotificationToken("pdf", "owner", 0L, 1L)
        var deliveries = 0
        var observedToken: RenderNotificationToken? = null
        renderer.onPdfResourceReady = {
            assertSame(Looper.getMainLooper(), Looper.myLooper())
            observedToken = RenderNotificationProbe.current()
            deliveries++
        }
        try {
            worker { RenderNotificationProbe.trace(token) { ready(renderer) } }
            assertEquals("IO completion must not mutate renderer state", 0L, renderer.cacheRevision)
            assertEquals(0, deliveries)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1L, renderer.cacheRevision)
            assertEquals(1, deliveries)
            assertEquals(token, observedToken)
            assertNull(RenderNotificationProbe.current())
        } finally { renderer.close() }
    }

    @Test fun queuedPressureIsRevalidatedAgainstTheNewMainDemand() {
        var pressure: ((PdfPressureReplan) -> Unit)? = null
        val renderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication()) { _, callback ->
            pressure = callback
            null
        }
        var deliveries = 0
        renderer.onPdfPressureReplan = { deliveries++ }
        try {
            worker { pressure!!(replan()) }
            assertNull("Pressure belongs to Main, not the worker", field("pdfPressureBucket").get(renderer))
            // Model a newer viewport publication while the worker callback is queued.
            field("pdfDemandRevision").setLong(renderer, 1L)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(field("pdfPressureBucket").get(renderer))
            assertEquals(0, deliveries)
        } finally { renderer.close() }
    }

    @Test fun closeDropsQueuedAndLateWorkerCallbacks() {
        var pressure: ((PdfPressureReplan) -> Unit)? = null
        val renderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication()) { _, callback ->
            pressure = callback
            null
        }
        var deliveries = 0
        renderer.onPdfResourceReady = { deliveries++ }
        renderer.onPdfPressureReplan = { deliveries++ }
        worker { ready(renderer); pressure!!(replan()) }
        assertTrue(hasPendingCallback(renderer))
        renderer.close()
        assertFalse("Close must remove the retaining Handler message, not merely ignore it later", hasPendingCallback(renderer))
        assertNull(renderer.onPdfResourceReady)
        assertNull(renderer.onPdfDemandPublished)
        assertNull(renderer.onPdfPressureReplan)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, deliveries)
        assertEquals(0L, renderer.cacheRevision)
        assertNull(field("pdfPressureBucket").get(renderer))
        worker { ready(renderer); pressure!!(replan()) }
        assertFalse(hasPendingCallback(renderer))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, deliveries)
        assertEquals(0L, renderer.cacheRevision)
        assertNull(field("pdfPressureBucket").get(renderer))
    }

    @Test fun mainReadyAndPressureRemainSynchronous() {
        var pressure: ((PdfPressureReplan) -> Unit)? = null
        val renderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication()) { _, callback ->
            pressure = callback
            null
        }
        var deliveries = 0
        renderer.onPdfResourceReady = { deliveries++ }
        renderer.onPdfPressureReplan = { deliveries++ }
        try {
            ready(renderer)
            assertEquals(1, deliveries)
            pressure!!(replan())
            assertEquals(2, deliveries)
            assertEquals(PdfScaleBucketId(800), field("pdfPressureBucket").get(renderer))
        } finally { renderer.close() }
    }

    @Test fun closingOneRendererDoesNotCancelAnotherRenderersDelivery() {
        val closed = renderer()
        val active = renderer()
        var deliveries = 0
        active.onPdfResourceReady = { deliveries++ }
        try {
            worker { ready(closed); ready(active) }
            assertTrue(hasPendingCallback(closed))
            assertTrue(hasPendingCallback(active))
            closed.close()
            assertFalse(hasPendingCallback(closed))
            assertTrue(hasPendingCallback(active))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0L, closed.cacheRevision)
            assertEquals(1L, active.cacheRevision)
            assertEquals(1, deliveries)
        } finally { closed.close(); active.close() }
    }

    @Test fun inactiveRendererDropsQueuedReadyButCanResumeWithoutBeingClosed() {
        val renderer = renderer()
        var deliveries = 0
        renderer.onPdfResourceReady = { deliveries++ }
        try {
            worker { ready(renderer) }
            renderer.setRenderingActive(false)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0L, renderer.cacheRevision)
            assertEquals(0, deliveries)
            renderer.setRenderingActive(true)
            ready(renderer)
            assertEquals(1L, renderer.cacheRevision)
            assertEquals(1, deliveries)
        } finally { renderer.close() }
    }

    @Test fun aClosedRendererCannotBeReactivatedByALateBinding() {
        val renderer = renderer()
        renderer.close()
        renderer.setRenderingActive(true)
        ready(renderer)
        assertEquals(0L, renderer.cacheRevision)
        assertEquals(false, field("renderingActive").get(renderer))
    }

    private fun renderer() = PageBackgroundRenderer(RuntimeEnvironment.getApplication()) { _, _ -> null }
    private fun field(name: String) = PageBackgroundRenderer::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun hasPendingCallback(renderer: PageBackgroundRenderer): Boolean {
        val handler = (field("callbackHandler\$delegate").get(null) as Lazy<*>).value as Handler
        return handler.hasMessages(0, field("callbackToken").get(renderer))
    }
    private fun ready(renderer: PageBackgroundRenderer) {
        PageBackgroundRenderer::class.java.getDeclaredMethod("onPdfResourceReady", PdfResourceReady::class.java)
            .apply { isAccessible = true }.invoke(renderer, PdfResourceReady(key, 0L))
    }
    private fun replan() = PdfPressureReplan(0L, key, PdfScaleBucketId(800), PdfPressureReplanReason.OUT_OF_MEMORY)
    private fun worker(block: () -> Unit) {
        val failure = AtomicReference<Throwable?>()
        val thread = Thread { try { block() } catch (error: Throwable) { failure.set(error) } }
        thread.start()
        thread.join(5_000)
        assertFalse("Worker must not wait for Main", thread.isAlive)
        failure.get()?.let { throw AssertionError("Worker failed", it) }
    }
}
