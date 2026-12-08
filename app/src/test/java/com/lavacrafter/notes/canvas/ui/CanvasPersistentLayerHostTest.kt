// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import android.graphics.RectF
import com.lavacrafter.notes.HistoryCanvasView
import com.lavacrafter.notes.HistoryCanvasRenderInputs
import com.lavacrafter.notes.canvas.scene.CanvasDocumentContentView
import com.lavacrafter.notes.ink.InkBackendFactory
import com.lavacrafter.notes.canvas.render.*
import com.lavacrafter.notes.canvas.scene.CanvasSceneCoordinator
import com.lavacrafter.notes.canvas.scene.CanvasSceneInput
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import android.os.Looper
import android.app.Activity
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasPersistentLayerHostTest {
    private val activities = mutableListOf<org.robolectric.android.controller.ActivityController<Activity>>()

    @After fun detachTestHosts() {
        activities.forEach { controller ->
            controller.get().setContentView(android.view.View(controller.get()))
            controller.pause().stop().destroy()
        }
        activities.clear()
    }

    @Test
    fun finalStopPublishesPdfBeforeAnotherUiTurnAndCancelsQueuedPlan() {
        val host = preparedHost()
        host.backgroundView.noteId = 1L
        host.backgroundView.pageLayout = com.lavacrafter.notes.model.PageLayout.build(
            pageContents = emptyList(), defaultPageWidthPx = 100f, defaultPageHeightPx = 100f, pageGapPx = 0f,
        )
        var publications = 0
        host.backgroundView.onMeasurementDemandPublished = { layer, _, _ ->
            if (layer == "pdf") publications++
        }
        host.backgroundView.requestPdfViewportPlanFromCoordinator()
        host.dispatchNavigationStarted(CanvasMotionSource.ManualPan, CanvasMotionPhase.Contact, contact = true)
        host.dispatchNavigationContactEnded()

        host.dispatchFinalStoppedMotion("touch_stop", CanvasViewportTransform(1f, 0f, -20f))
        assertEquals("The PDF participant must not add a second UI post for a terminal sample", 1, publications)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("The prior queued PDF plan must be canceled", 1, publications)
        val motion = host.measurementMotionState()
        assertEquals(false, motion["contactActive"])
        assertEquals(false, motion["animationActive"])
        val layers = motion["layers"] as Map<*, *>
        for (layer in listOf("pdf", "ink")) {
            val facts = layers[layer] as Map<*, *>
            assertEquals(listOf(-0.0, 20.0, 100.0, 120.0), facts["viewport"])
            assertEquals("Settled", facts["state"])
            assertEquals("Idle", facts["phase"])
            assertEquals("ManualPan", facts["source"])
            assertEquals(host.motionOperationGeneration, facts["operationGeneration"])
            for (key in listOf("liveScale", "requestedScale", "appliedScale", "stableScale", "rasterTargetScale")) {
                assertEquals(1.0, facts[key])
            }
        }
        host.dispatchNavigationStarted(CanvasMotionSource.Scrollbar, CanvasMotionPhase.Contact, contact = true)
        assertEquals(true, host.measurementMotionState()["contactActive"])
        assertEquals(2L, host.measurementMotionState()["operationGeneration"])
    }

    @Test
    fun finalStoppedMotionAlsoHandsTheFinalViewportToTheContentView() {
        // Images and math otherwise kept the pre-stop viewport until a later Compose update.
        val host = preparedHost()
        host.dispatchNavigationStarted(CanvasMotionSource.ManualPan, CanvasMotionPhase.Contact, contact = true)
        host.dispatchNavigationContactEnded()
        val transform = CanvasViewportTransform(2f, 30f, -400f)
        host.dispatchFinalStoppedMotion("touch_stop", transform)
        assertEquals(transform, host.contentView.presentedViewportTransform)
        assertEquals(2f, host.contentView.imageDisplayScale)
        assertNotNull(host.contentView.visibleDocumentRect)
    }

    @Test
    fun finalStoppedMotionLeavesTheContentViewOfASuspendedHostAlone() {
        // A hidden tab must not redraw images and math on a stop; the surface update re-applies the viewport later.
        val host = preparedHost()
        val transform = CanvasViewportTransform(1f, 0f, 0f)
        val rect = RectF(0f, 0f, 100f, 100f)
        host.dispatchRenderState(testScene(transform, rect), CanvasLiveViewport(transform, rect), false, false, CanvasRuntimeState.Suspended)
        val rectBefore = host.contentView.visibleDocumentRect
        val scaleBefore = host.contentView.imageDisplayScale
        host.dispatchFinalStoppedMotion("history_prefetch_settled", CanvasViewportTransform(2f, 30f, -400f))
        assertNull(host.contentView.presentedViewportTransform)
        assertEquals(rectBefore, host.contentView.visibleDocumentRect)
        assertEquals(scaleBefore, host.contentView.imageDisplayScale)
    }

    @Test
    fun newSceneBindsBothMotionSamplesBeforeDeferredPlanningRuns() {
        val host = preparedHost()
        host.dispatchNavigationStarted(CanvasMotionSource.ManualPan, CanvasMotionPhase.Contact, contact = true)
        host.dispatchNavigationContactEnded()
        val transform = CanvasViewportTransform(10f, 0f, -1000f)
        val rect = RectF(0f, 100f, 10f, 110f)
        host.dispatchFinalStoppedMotion("touch_stop", transform)
        val inputs = HistoryCanvasRenderInputs(
            drawingData = DrawingData(), activeBranchId = "main", allowInteractiveTileMissRenders = false,
            canvasConfig = CanvasConfig(), canvasDimensions = null, viewportTransform = transform,
            renderScaleBucket = 10f, minimumReachableViewportScale = 10f, renderPageBackgrounds = true,
            viewportRect = rect, pageLayout = null, pageGapPx = 0f, noteId = 1L,
            pageContents = emptyList(), noteContentFileStore = null,
        )
        listOf(host.backgroundView, host.historyView).forEach {
            it.applyRenderInputs(inputs)
            assertEquals(null, it.measurementMotionState()["state"])
        }
        host.dispatchRenderState(testScene(transform, rect), CanvasLiveViewport(transform, rect),
            false, false, CanvasRuntimeState.VisibleFocused)
        // The old implementation only restored these facts in the next resource plan cycle.
        listOf(host.backgroundView, host.historyView).forEach {
            val facts = it.measurementMotionState()
            assertEquals("Settled", facts["state"])
            assertEquals("ManualPan", facts["source"])
            assertEquals(10.0, facts["rasterTargetScale"])
            assertEquals(host.motionOperationGeneration, facts["operationGeneration"])
        }
    }

    @Test
    fun delayedSpringInputsCannotRestartStoppedMotionWithoutNewOwnership() {
        val host = preparedHost()
        host.dispatchNavigationStarted(CanvasMotionSource.ManualPan, CanvasMotionPhase.Rebound)
        host.dispatchNavigationAnimationEnded()
        val final = CanvasViewportTransform(1f, 0f, 0f)
        host.dispatchFinalStoppedMotion("rebound_finished", final)
        val generation = host.motionOperationGeneration
        val stale = CanvasViewportTransform(1f, 0f, 0.1f)
        val staleRect = RectF(0f, -0.1f, 100f, 99.9f)
        // A pre-terminal spring frame/interaction flag can reach the binding after completion.
        listOf(host.backgroundView, host.historyView).forEach {
            it.setInteracting(true)
            it.setViewportTransform(stale)
            it.viewportRect = staleRect
        }
        host.dispatchRenderState(testScene(stale, staleRect), CanvasLiveViewport(stale, staleRect),
            true, false, CanvasRuntimeState.VisibleFocused)
        shadowOf(Looper.getMainLooper()).idle()
        listOf(host.backgroundView, host.historyView).forEach {
            val facts = it.measurementMotionState()
            assertEquals("Settled", facts["state"])
            assertEquals("Idle", facts["phase"])
            assertEquals(generation, facts["operationGeneration"])
            assertEquals(listOf(-0.0, -0.0, 100.0, 100.0), facts["viewport"])
        }
        host.dispatchNavigationStarted(CanvasMotionSource.ProgrammaticNavigation, CanvasMotionPhase.Programmatic)
        host.dispatchRenderState(testScene(stale, staleRect), CanvasLiveViewport(stale, staleRect),
            true, false, CanvasRuntimeState.VisibleFocused)
        assertEquals("ProgrammaticNavigation", host.historyView.measurementMotionState()["source"])
        assertEquals(generation + 1, host.historyView.measurementMotionState()["operationGeneration"])
    }

    @Test
    fun stoppedOriginSurvivesDelayedInputsButActualHostSizeIsNotFrozen() {
        val host = preparedHost()
        host.dispatchNavigationStarted(CanvasMotionSource.ManualPan, CanvasMotionPhase.Contact, contact = true)
        host.dispatchNavigationContactEnded()
        val final = CanvasViewportTransform(1f, 0f, -20f)
        host.dispatchFinalStoppedMotion("touch_stop", final)
        host.measure(android.view.View.MeasureSpec.makeMeasureSpec(200, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(100, android.view.View.MeasureSpec.EXACTLY))
        host.layout(0, 0, 200, 100)
        val rect = RectF(0f, 20f, 200f, 120f)
        host.dispatchRenderState(testScene(final, rect), CanvasLiveViewport(final, rect),
            false, false, CanvasRuntimeState.VisibleFocused)
        listOf(host.backgroundView, host.historyView).forEach {
            assertEquals(listOf(-0.0, 20.0, 200.0, 120.0), it.measurementMotionState()["viewport"])
            assertEquals(rect, it.snapshotRenderState()!!.viewportRect)
            assertEquals("Settled", it.measurementMotionState()["state"])
        }
    }

    /**
     * Turning the device resizes the host and the viewport controller fits the viewport to it, moving its
     * origin. Background and ink take that viewport, as images and math do, not the origin of the last stop.
     */
    @Test
    fun aResizeHandsTheFittedViewportToBackgroundAndInkInsteadOfTheLastStop() {
        val host = preparedHost()
        host.dispatchNavigationStarted(CanvasMotionSource.ManualPan, CanvasMotionPhase.Contact, contact = true)
        host.dispatchNavigationContactEnded()
        host.dispatchFinalStoppedMotion("touch_stop", CanvasViewportTransform(1f, 0f, -20f))
        host.measure(android.view.View.MeasureSpec.makeMeasureSpec(200, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(100, android.view.View.MeasureSpec.EXACTLY))
        host.layout(0, 0, 200, 100)
        val fitted = CanvasViewportTransform(1f, 30f, -50f)
        val rect = RectF(-30f, 50f, 170f, 150f)
        // As the surface update applies its inputs before dispatching.
        listOf(host.backgroundView, host.historyView).forEach {
            it.setViewportTransform(fitted)
            it.viewportRect = rect
        }
        host.dispatchRenderState(testScene(fitted, rect), CanvasLiveViewport(fitted, rect),
            false, false, CanvasRuntimeState.VisibleFocused)
        listOf(host.backgroundView, host.historyView).forEach {
            assertEquals(fitted, it.snapshotRenderState()!!.viewportTransform)
            assertEquals(rect, it.snapshotRenderState()!!.viewportRect)
            assertEquals(listOf(-30.0, 50.0, 170.0, 150.0), it.measurementMotionState()["viewport"])
        }
    }

    @Test
    fun stoppedMotionSignatureOnlyMatchesTheLatchedViewportAndScales() {
        val signature = CanvasPersistentLayerHost.StoppedMotionSignature(
            viewport = RectF(0f, 100f, 400f, 700f),
            stableScale = 1f,
            liveScale = 1f,
        )

        assertEquals(true, signature.matches(RectF(0f, 100f, 400f, 700f), 1f, 1f))
        assertEquals(false, signature.matches(RectF(0f, 120f, 400f, 720f), 1f, 1f))
        assertEquals(false, signature.matches(RectF(0f, 100f, 400f, 700f), 1.25f, 1f))
    }

    @Test
    fun persistentChildrenHaveFixedPhysicalOrder() {
        val host = preparedHost()

        assertEquals(3, host.childCount)
        assertSame(host.backgroundView, host.getChildAt(0))
        assertSame(host.contentView, host.getChildAt(1))
        assertSame(host.historyView, host.getChildAt(2))
        assertEquals(HistoryCanvasView::class.java, host.getChildAt(0)::class.java)
        assertEquals(CanvasDocumentContentView::class.java, host.getChildAt(1)::class.java)
        assertEquals(HistoryCanvasView::class.java, host.getChildAt(2)::class.java)
    }

    @Test
    fun imageLayerReportsItsEndOfRecordingToTheDrawStampOnlyWhileMeasuring() {
        val host = preparedHost()
        assertNotNull("the image layer feeds the draw stamp like PDF and ink", host.contentView.onMeasurementDrawn)

        val view = CanvasDocumentContentView(RuntimeEnvironment.getApplication())
        val reported = mutableListOf<Long>()
        view.onMeasurementDrawn = { _, endedAt -> reported += endedAt }
        val canvas = android.graphics.Canvas(android.graphics.Bitmap.createBitmap(10, 10, android.graphics.Bitmap.Config.ARGB_8888))
        val field = com.lavacrafter.notes.performance.CanvasPerformanceMetrics::class.java
            .getDeclaredField("measurement").apply { isAccessible = true }
        val previous = field.get(com.lavacrafter.notes.performance.CanvasPerformanceMetrics)
        try {
            field.set(com.lavacrafter.notes.performance.CanvasPerformanceMetrics, null)
            view.draw(canvas)
            assertEquals("no recorder, no report", 0, reported.size)
            field.set(com.lavacrafter.notes.performance.CanvasPerformanceMetrics,
                com.lavacrafter.notes.performance.CanvasMeasurementRecorder(android.os.SystemClock::elapsedRealtimeNanos))
            val before = android.os.SystemClock.elapsedRealtimeNanos()
            view.draw(canvas)
            assertEquals(1, reported.size)
            assertTrue(reported.single() >= before)
        } finally {
            field.set(com.lavacrafter.notes.performance.CanvasPerformanceMetrics, previous)
        }
    }

    @Test
    fun finalStopPublishesSameExactViewportAndScaleAndDeduplicatesGeneration() {
        val host = preparedHost()
        var history: CanvasViewportMotionSnapshot? = null
        var pdf: CanvasViewportMotionSnapshot? = null
        host.renderCoordinator.register(recording(CanvasRenderResourceKind.InkHistory) { history = it })
        host.renderCoordinator.register(recording(CanvasRenderResourceKind.Pdf) { pdf = it })
        host.dispatchNavigationStarted(CanvasMotionSource.ManualPan, CanvasMotionPhase.Contact, contact = true)
        host.dispatchFinalStoppedMotion("premature", CanvasViewportTransform(10f, 0f, 0f))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(CanvasMotionPhase.Contact, history!!.phase)
        host.dispatchNavigationContactEnded()
        val final = CanvasViewportTransform(10f, 0f, -1000f)
        host.dispatchFinalStoppedMotion("pinch_end", final)
        shadowOf(Looper.getMainLooper()).idle()
        assertSame(history, pdf)
        assertEquals(RectF(0f, 100f, 10f, 110f), history!!.currentViewportRect)
        assertEquals(10f, history!!.liveScale, 0f)
        assertEquals(10f, history!!.rasterTargetScale, 0f)
        val anchor = history!!.anchorGeneration
        host.dispatchFinalStoppedMotion("duplicate", final)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(anchor, host.renderCoordinator.currentAnchorGeneration())
    }

    @Test
    fun oldStopCannotTerminateNewContactOrContinuingFling() {
        val host = preparedHost()
        var motion: CanvasViewportMotionSnapshot? = null
        host.renderCoordinator.register(recording(CanvasRenderResourceKind.InkHistory) { motion = it })
        val old = host.motionOperationGeneration
        host.dispatchNavigationStarted(CanvasMotionSource.Fling, CanvasMotionPhase.Fling)
        host.dispatchFinalStoppedMotion("touch_up_during_fling")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(CanvasMotionPhase.Fling, motion!!.phase)
        host.dispatchNavigationAnimationEnded()
        host.dispatchNavigationStarted(CanvasMotionSource.ManualPan, CanvasMotionPhase.Contact, contact = true)
        host.dispatchFinalStoppedMotion("old_timer", expectedOperationGeneration = old)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(CanvasMotionPhase.Contact, motion!!.phase)
    }

    @Test
    fun enteringPdfPagePublishesPdfPlanBeforeTheFrameDrawsButSamePagesStayCoalesced() {
        val host = preparedHost()
        val pdf = com.lavacrafter.notes.data.PageContentData(pageIndex = 0,
            type = com.lavacrafter.notes.data.PageContentType.PDF, sourcePath = "pdf/source.pdf",
            sourcePageWidth = 100f, sourcePageHeight = 100f)
        val pages = listOf(pdf, pdf.copy(pageIndex = 1))
        val layout = com.lavacrafter.notes.model.PageLayout.build(pages, 100f, 100f, 0f)
        var publications = 0
        host.backgroundView.onMeasurementDemandPublished = { layer, _, _ -> if (layer == "pdf") publications++ }
        fun moveTo(top: Float, transforming: Boolean = true) {
            val transform = CanvasViewportTransform(1f, 0f, -top)
            val rect = RectF(0f, top, 100f, top + 100f)
            host.backgroundView.applyRenderInputs(HistoryCanvasRenderInputs(
                drawingData = DrawingData(), activeBranchId = "main", allowInteractiveTileMissRenders = false,
                canvasConfig = CanvasConfig(), canvasDimensions = null, viewportTransform = transform,
                renderScaleBucket = 1f, minimumReachableViewportScale = 1f, renderPageBackgrounds = true,
                viewportRect = rect, pageLayout = layout, pageGapPx = 0f, noteId = 1L,
                pageContents = pages, noteContentFileStore = null,
            ))
            host.dispatchRenderState(testScene(transform, rect), CanvasLiveViewport(transform, rect),
                transforming, false, CanvasRuntimeState.VisibleFocused)
        }
        // Opening a document populates an empty viewport: that stays on the coalesced path.
        val beforeOpen = publications
        moveTo(0f, transforming = false)
        assertEquals("Opening must not plan its transient viewport synchronously", beforeOpen, publications)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(0), host.backgroundView.visiblePdfPageIndices())

        // A programmatic jump (no admitted navigation) also stays coalesced.
        val beforeJump = publications
        moveTo(50f, transforming = false)
        assertEquals("A programmatic jump must not plan synchronously", beforeJump, publications)
        shadowOf(Looper.getMainLooper()).idle()
        moveTo(0f, transforming = false)
        shadowOf(Looper.getMainLooper()).idle()

        host.dispatchNavigationStarted(CanvasMotionSource.ManualPan, CanvasMotionPhase.Contact, contact = true)

        val beforeEntry = publications
        moveTo(50f)
        assertEquals(listOf(0, 1), host.backgroundView.visiblePdfPageIndices())
        assertEquals("Page 1 must have a PDF plan before this frame draws", beforeEntry + 1, publications)
        shadowOf(Looper.getMainLooper()).idle()

        val samePages = publications
        moveTo(60f)
        assertEquals("No page entered: PDF planning stays on the coalesced path", samePages, publications)
        shadowOf(Looper.getMainLooper()).idle()

        val leaving = publications
        moveTo(100f)
        assertEquals("A page leaving the viewport needs no synchronous plan", leaving, publications)
    }

    private fun recording(kind: CanvasRenderResourceKind, consume: (CanvasViewportMotionSnapshot) -> Unit) = object : CanvasRenderParticipant {
        override val resourceKind = kind
        override fun onRenderEvent(context: CanvasRenderContext, event: CanvasRenderEvent): CanvasRenderUiUpdate {
            consume(context.motion)
            return CanvasRenderUiUpdate()
        }
        override fun onDetached() = Unit
        override fun trimMemory(level: Int) = Unit
    }

    private fun preparedHost(): CanvasPersistentLayerHost {
        val host = CanvasPersistentLayerHost(RuntimeEnvironment.getApplication(), historyViewFactory = {
            HistoryCanvasView(it, historyRenderer = InkBackendFactory.createBackgroundOnlyHistoryRenderer())
        })
        val activity = Robolectric.buildActivity(Activity::class.java).setup().also { activities += it }
        activity.get().setContentView(host, android.view.ViewGroup.LayoutParams(100, 100))
        host.layout(0, 0, 100, 100)
        host.backgroundView.initData(DrawingData())
        host.historyView.initData(DrawingData())
        val transform = CanvasViewportTransform(1f, 0f, 0f)
        val rect = RectF(0f, 0f, 100f, 100f)
        val scene = testScene(transform, rect)
        host.dispatchRenderState(scene, CanvasLiveViewport(transform, rect), false, false, CanvasRuntimeState.VisibleFocused)
        shadowOf(Looper.getMainLooper()).idle()
        return host
    }

    private fun testScene(transform: CanvasViewportTransform, rect: RectF) =
        CanvasSceneCoordinator().snapshot(CanvasSceneInput(
            noteId = 1L, branchId = "main", drawingData = DrawingData(), sceneContentRevision = 0L,
            layoutRevision = 0L, canvasConfig = CanvasConfig(), canvasDimensions = null,
            pageLayout = null, pageGapPx = 0f, pageContents = emptyList(), imageObjects = emptyList(),
            mathWidgets = emptyList(), noteContentFileStore = null, viewportTransform = transform,
            viewportRect = rect, isInteracting = false,
        ))
}
