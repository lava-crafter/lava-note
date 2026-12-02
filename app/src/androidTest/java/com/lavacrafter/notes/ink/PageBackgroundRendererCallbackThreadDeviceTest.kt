// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import android.os.Handler
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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

@RunWith(AndroidJUnit4::class)
class PageBackgroundRendererCallbackThreadDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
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
        try {
            onMain { renderer.onPdfResourceReady = {
                assertSame(Looper.getMainLooper(), Looper.myLooper())
                observedToken = RenderNotificationProbe.current()
                deliveries++
            } }
            onMain {
                worker { RenderNotificationProbe.trace(token) { ready(renderer) } }
                assertEquals("IO completion must not mutate renderer state", 0L, renderer.cacheRevision)
                assertEquals(0, deliveries)
            }
            instrumentation.waitForIdleSync()
            onMain {
                assertEquals(1L, renderer.cacheRevision)
                assertEquals(1, deliveries)
                assertEquals(token, observedToken)
                assertNull(RenderNotificationProbe.current())
            }
        } finally { close(renderer) }
    }

    @Test fun queuedPressureIsRevalidatedAgainstTheNewMainDemand() {
        var pressure: ((PdfPressureReplan) -> Unit)? = null
        val renderer = PageBackgroundRenderer(instrumentation.targetContext) { _, callback -> pressure = callback; null }
        var deliveries = 0
        try {
            onMain { renderer.onPdfPressureReplan = { deliveries++ } }
            onMain {
                worker { pressure!!(replan()) }
                assertNull(field("pdfPressureBucket").get(renderer))
                field("pdfDemandRevision").setLong(renderer, 1L)
            }
            instrumentation.waitForIdleSync()
            onMain {
                assertNull(field("pdfPressureBucket").get(renderer))
                assertEquals(0, deliveries)
            }
        } finally { close(renderer) }
    }

    @Test fun closeDropsQueuedAndLateWorkerCallbacks() {
        var pressure: ((PdfPressureReplan) -> Unit)? = null
        val renderer = PageBackgroundRenderer(instrumentation.targetContext) { _, callback -> pressure = callback; null }
        var deliveries = 0
        try {
            onMain {
                renderer.onPdfResourceReady = { deliveries++ }
                renderer.onPdfPressureReplan = { deliveries++ }
                worker { ready(renderer); pressure!!(replan()) }
                assertTrue(hasPendingCallback(renderer))
                renderer.close()
                assertFalse("Close must remove the retaining Handler message", hasPendingCallback(renderer))
                assertNull(renderer.onPdfResourceReady)
                assertNull(renderer.onPdfDemandPublished)
                assertNull(renderer.onPdfPressureReplan)
            }
            instrumentation.waitForIdleSync()
            onMain {
                assertEquals(0, deliveries)
                assertEquals(0L, renderer.cacheRevision)
                assertNull(field("pdfPressureBucket").get(renderer))
                worker { ready(renderer); pressure!!(replan()) }
                assertFalse(hasPendingCallback(renderer))
            }
            instrumentation.waitForIdleSync()
            onMain {
                assertEquals(0, deliveries)
                assertEquals(0L, renderer.cacheRevision)
                assertNull(field("pdfPressureBucket").get(renderer))
            }
        } finally { close(renderer) }
    }

    @Test fun mainReadyAndPressureRemainSynchronous() {
        var pressure: ((PdfPressureReplan) -> Unit)? = null
        val renderer = PageBackgroundRenderer(instrumentation.targetContext) { _, callback -> pressure = callback; null }
        var deliveries = 0
        try {
            onMain {
                renderer.onPdfResourceReady = { deliveries++ }
                renderer.onPdfPressureReplan = { deliveries++ }
                ready(renderer)
                assertEquals(1, deliveries)
                pressure!!(replan())
                assertEquals(2, deliveries)
                assertEquals(PdfScaleBucketId(800), field("pdfPressureBucket").get(renderer))
            }
        } finally { close(renderer) }
    }

    @Test fun closingOneRendererDoesNotCancelAnotherRenderersDelivery() {
        val closed = renderer()
        val active = renderer()
        var deliveries = 0
        try {
            onMain {
                active.onPdfResourceReady = { deliveries++ }
                worker { ready(closed); ready(active) }
                assertTrue(hasPendingCallback(closed))
                assertTrue(hasPendingCallback(active))
                closed.close()
                assertFalse(hasPendingCallback(closed))
                assertTrue(hasPendingCallback(active))
            }
            instrumentation.waitForIdleSync()
            onMain {
                assertEquals(0L, closed.cacheRevision)
                assertEquals(1L, active.cacheRevision)
                assertEquals(1, deliveries)
            }
        } finally { close(closed); close(active) }
    }

    @Test fun inactiveRendererDropsQueuedReadyButCanResumeWithoutBeingClosed() {
        val renderer = renderer()
        var deliveries = 0
        try {
            onMain {
                renderer.onPdfResourceReady = { deliveries++ }
                worker { ready(renderer) }
                renderer.setRenderingActive(false)
            }
            instrumentation.waitForIdleSync()
            onMain {
                assertEquals(0L, renderer.cacheRevision)
                assertEquals(0, deliveries)
                renderer.setRenderingActive(true)
                ready(renderer)
                assertEquals(1L, renderer.cacheRevision)
                assertEquals(1, deliveries)
            }
        } finally { close(renderer) }
    }

    @Test fun aClosedRendererCannotBeReactivatedByALateBinding() {
        val renderer = renderer()
        try {
            onMain {
                renderer.close()
                renderer.setRenderingActive(true)
                ready(renderer)
                assertEquals(0L, renderer.cacheRevision)
                assertEquals(false, field("renderingActive").get(renderer))
            }
        } finally { close(renderer) }
    }

    private fun renderer() = PageBackgroundRenderer(instrumentation.targetContext) { _, _ -> null }
    private fun close(renderer: PageBackgroundRenderer) = onMain { renderer.close() }
    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)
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
        val thread = Thread { try { block() } catch (error: Throwable) { failure.set(error) } }.apply { name = "PageBackgroundRendererDeviceTest-worker" }
        thread.start()
        thread.join(5_000)
        if (thread.isAlive) {
            thread.interrupt()
            thread.join(1_000)
            fail("Worker must finish without waiting for Main")
        }
        failure.get()?.let { throw AssertionError("Worker failed", it) }
    }
}
