// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.os.Handler
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.ink.HistoryRenderRequestClass
import com.lavacrafter.notes.ink.HistoryTileCachedEvent
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real Handler retirement; content-valid delivery is covered by HistoryCanvasViewTest. */
@RunWith(AndroidJUnit4::class)
class HistoryCanvasViewCallbackThreadDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val event = HistoryTileCachedEvent(
        requestClass = HistoryRenderRequestClass.VisibleExact,
        anchorGeneration = 0L, sceneGeneration = 0L, contentRevision = 0L,
        noteId = 1L, branchId = "main", reuseContextSignature = "test",
        pageId = 0L, scaleBucketBits = 1f.toBits(), tileX = 0, tileY = 0,
        affectsCurrentPresentation = true,
    )

    @Test fun detachRemovesQueuedMessagesAndRejectsLateCallbacks() {
        val view = view()
        var deliveries = 0
        try {
            onMain {
                view.onHistorySnapshotUiUpdate = { deliveries++ }
                worker { ready(view) }
                assertTrue(pending(view))
                assertEquals(0, deliveries)
                detach(view)
                assertFalse(pending(view))
                assertNull(view.onHistorySnapshotUiUpdate)
                view.onHistorySnapshotUiUpdate = { deliveries++ }
                ready(view)
                worker { ready(view) }
                assertFalse(pending(view))
            }
            instrumentation.waitForIdleSync()
            onMain { assertEquals(0, deliveries) }
        } finally { onMain { detach(view) } }
    }

    @Test fun retiringOneOwnerDoesNotRemoveAnotherOwnersMessage() {
        val retired = view()
        val active = view()
        try {
            onMain {
                worker { ready(retired); ready(active) }
                assertTrue(pending(retired))
                assertTrue(pending(active))
                detach(retired)
                assertFalse(pending(retired))
                assertTrue(pending(active))
            }
            instrumentation.waitForIdleSync()
            onMain { assertFalse(pending(active)) }
        } finally { onMain { detach(retired); detach(active) } }
    }

    private fun view(): HistoryCanvasView {
        lateinit var result: HistoryCanvasView
        onMain { result = HistoryCanvasView(instrumentation.targetContext) }
        return result
    }
    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun field(name: String) = HistoryCanvasView::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun pending(view: HistoryCanvasView): Boolean {
        val handler = (field("historyCallbackHandler\$delegate").get(null) as Lazy<*>).value as Handler
        return handler.hasMessages(0, field("historyCallbackToken").get(view))
    }
    private fun ready(view: HistoryCanvasView) {
        HistoryCanvasView::class.java.getDeclaredMethod("handleHistoryTileCached", HistoryTileCachedEvent::class.java)
            .apply { isAccessible = true }.invoke(view, event)
    }
    private fun detach(view: HistoryCanvasView) {
        HistoryCanvasView::class.java.getDeclaredMethod("onDetachedFromWindow")
            .apply { isAccessible = true }.invoke(view)
    }
    private fun worker(block: () -> Unit) {
        val failure = AtomicReference<Throwable?>()
        val thread = Thread { try { block() } catch (error: Throwable) { failure.set(error) } }
        thread.start()
        thread.join(5_000)
        assertFalse("Worker must not wait for Main", thread.isAlive)
        failure.get()?.let { throw AssertionError("Worker failed", it) }
    }
}
