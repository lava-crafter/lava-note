// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.render

import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.canvas.scene.CanvasSceneCoordinator
import com.lavacrafter.notes.canvas.scene.CanvasSceneInput
import com.lavacrafter.notes.canvas.scene.CanvasSceneLayerKind
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageContentType
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class CanvasRenderCoordinatorThreadHandoffDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun workerReadyIsPostedBeforeUiOwnedStateIsTouched() {
        val fixture = Fixture()
        var callbackThread: Thread? = null
        val participant = Participant { callbackThread = Thread.currentThread() }
        fixture.coordinator.register(participant)
        instrumentation.runOnMainSync {
            fixture.coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motion, immediate = true)
            assertEquals(1, participant.cycles) // Main immediate dispatch remains synchronous.
            val worker = worker { fixture.coordinator.dispatch(fixture.ready) }
            join(worker)
            assertTrue((pendingEvents.get(fixture.coordinator) as List<*>).isEmpty())
            assertEquals(1, participant.cycles)
        }
        instrumentation.waitForIdleSync()
        assertEquals(2, participant.cycles)
        assertEquals(Looper.getMainLooper().thread, callbackThread)
    }

    @Test fun queuedWorkerReadyIsIgnoredWhenDetachedBeforeMainDrains() {
        val fixture = Fixture()
        val participant = Participant {}
        fixture.coordinator.register(participant)
        instrumentation.runOnMainSync {
            fixture.coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motion, immediate = true)
            val worker = worker { fixture.coordinator.dispatch(fixture.ready) }
            join(worker)
            fixture.coordinator.detach()
        }
        instrumentation.waitForIdleSync()
        assertEquals(1, participant.cycles)
    }

    private fun worker(block: () -> Unit): Thread {
        val failure = AtomicReference<Throwable?>()
        return Thread {
            try { block() } catch (error: Throwable) { failure.set(error) }
        }.apply {
            start()
            join(5_000)
            assertFalse("Worker did not finish", isAlive)
            failure.get()?.let { throw AssertionError("Worker failed", it) }
        }
    }

    private fun join(worker: Thread) { // worker() performs and checks its bounded join before returning.
        assertFalse(worker.isAlive)
    }

    private class Participant(private val onCycle: () -> Unit) : CanvasRenderParticipant {
        override val resourceKind = CanvasRenderResourceKind.Pdf
        var cycles = 0
        override fun onRenderEvent(context: CanvasRenderContext, event: CanvasRenderEvent): CanvasRenderUiUpdate {
            cycles++
            onCycle()
            return CanvasRenderUiUpdate()
        }
        override fun onDetached() = Unit
        override fun trimMemory(level: Int) = Unit
    }

    private class Fixture {
        private val pages = listOf(PageContentData(
            pageIndex = 0, type = PageContentType.PDF, sourcePath = "doc.pdf",
            sourcePageWidth = 100f, sourcePageHeight = 100f,
        ))
        private val layout = PageLayout.build(
            pageContents = pages, defaultPageWidthPx = 100f, defaultPageHeightPx = 100f, pageGapPx = 0f,
        )
        val scene = CanvasSceneCoordinator().snapshot(
            CanvasSceneInput(1L, "main", DrawingData(), 0L, 0L, CanvasConfig(), null, layout, 0f,
                pages, emptyList(), emptyList(), null, CanvasViewportTransform(1f, 0f, 0f),
                RectF(0f, 0f, 100f, 100f), false),
        )
        val motion = CanvasViewportMotionInput(RectF(0f, 0f, 100f, 100f), 1f, 1f, false, false, false, false)
        private val layer = scene.layers.single { it.kind == CanvasSceneLayerKind.Pdf }
        val ready = CanvasRenderEvent.ResourceReady(
            CanvasRenderIdentity(1L, "main", scene.generation.value, 1L, CanvasRenderResourceKind.Pdf,
                layer.stableResourceId, layer.revision), CanvasRenderWorkClass.VisibleExact,
        )
        private val handler = Handler(Looper.getMainLooper())
        val coordinator = CanvasRenderCoordinator({ handler.post(it) }, { handler.post(it) }, {})
    }

    companion object {
        private val pendingEvents = CanvasRenderCoordinator::class.java.getDeclaredField("pendingEvents").apply { isAccessible = true }
    }
}
