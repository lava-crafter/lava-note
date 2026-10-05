package com.lavacrafter.notes.canvas.ui

import android.graphics.RectF
import com.lavacrafter.notes.HistoryCanvasView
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
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasPersistentLayerHostTest {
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
        val host = CanvasPersistentLayerHost(
            context = RuntimeEnvironment.getApplication(),
            historyViewFactory = { context ->
                HistoryCanvasView(
                    context = context,
                    historyRenderer = InkBackendFactory.createBackgroundOnlyHistoryRenderer(),
                )
            },
        )

        assertEquals(3, host.childCount)
        assertSame(host.backgroundView, host.getChildAt(0))
        assertSame(host.contentView, host.getChildAt(1))
        assertSame(host.historyView, host.getChildAt(2))
        assertEquals(HistoryCanvasView::class.java, host.getChildAt(0)::class.java)
        assertEquals(CanvasDocumentContentView::class.java, host.getChildAt(1)::class.java)
        assertEquals(HistoryCanvasView::class.java, host.getChildAt(2)::class.java)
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
        Robolectric.buildActivity(Activity::class.java).setup().get().setContentView(host, android.view.ViewGroup.LayoutParams(100, 100))
        host.layout(0, 0, 100, 100)
        host.backgroundView.initData(DrawingData())
        host.historyView.initData(DrawingData())
        val transform = CanvasViewportTransform(1f, 0f, 0f)
        val rect = RectF(0f, 0f, 100f, 100f)
        val scene = CanvasSceneCoordinator().snapshot(CanvasSceneInput(
            noteId = 1L, branchId = "main", drawingData = DrawingData(), sceneContentRevision = 0L,
            layoutRevision = 0L, canvasConfig = CanvasConfig(), canvasDimensions = null,
            pageLayout = null, pageGapPx = 0f, pageContents = emptyList(), imageObjects = emptyList(),
            mathWidgets = emptyList(), noteContentFileStore = null, viewportTransform = transform,
            viewportRect = rect, isInteracting = false,
        ))
        host.dispatchRenderState(scene, CanvasLiveViewport(transform, rect), false, false, CanvasRuntimeState.VisibleFocused)
        shadowOf(Looper.getMainLooper()).idle()
        return host
    }
}
