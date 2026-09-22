package com.lavacrafter.notes.canvas.render

import android.graphics.RectF
import com.lavacrafter.notes.canvas.scene.CanvasSceneCoordinator
import com.lavacrafter.notes.canvas.scene.CanvasSceneInput
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryRenderParticipantTest {
    @Test
    fun historyAndPdfReceiveSameMotionSnapshot() {
        var historyMotion: CanvasViewportMotionSnapshot? = null
        var pdfMotion: CanvasViewportMotionSnapshot? = null
        val motion = CanvasViewportMotionTracker().resolve(
            CanvasViewportMotionInput(null, 1f, 1f, false, false, false, false),
        )
        val context = CanvasRenderContext(testScene(), motion, motion.anchorGeneration, true, 1L)
        val event = CanvasRenderEvent.Batch(listOf(CanvasRenderEvent.Attached))
        HistoryRenderParticipant(onEvent = { received, _ -> historyMotion = received.motion; CanvasRenderUiUpdate() })
            .onRenderEvent(context, event)
        PdfRenderParticipant(onEvent = { received, _ -> pdfMotion = received.motion; CanvasRenderUiUpdate() })
            .onRenderEvent(context, event)

        assertEquals(historyMotion, pdfMotion)
    }

    @Test
    fun stableCoverageScheduleIsCoalesced() {
        var coverageRequests = 0
        val motion = CanvasViewportMotionTracker().resolve(
            CanvasViewportMotionInput(RectF(0f, 0f, 100f, 100f), 1f, 1f, false, false, false, false),
        )
        val context = CanvasRenderContext(testScene(), motion, motion.anchorGeneration, true, 1L)
        val participant = HistoryRenderParticipant(
            onCoveragePlanRequested = { _, _ ->
                coverageRequests += 1
                CanvasRenderUiUpdate()
            },
        )

        participant.onRenderEvent(
            context,
            CanvasRenderEvent.Batch(
                listOf(
                    CanvasRenderEvent.ScenePublished(context.sceneSnapshot),
                    CanvasRenderEvent.ContentInvalidated(context.sceneSnapshot),
                    CanvasRenderEvent.ViewportChanged(context.sceneSnapshot),
                ),
            ),
        )

        assertEquals(1, coverageRequests)
    }

    @Test
    fun realtimeInkEndedRequestsCoveragePlan() {
        var coverageRequests = 0
        val motion = CanvasViewportMotionTracker().resolve(
            CanvasViewportMotionInput(RectF(0f, 0f, 100f, 100f), 2f, 2f, false, false, false, false),
        )
        val context = CanvasRenderContext(testScene(), motion, motion.anchorGeneration, true, 1L)
        val participant = HistoryRenderParticipant(
            onCoveragePlanRequested = { _, _ ->
                coverageRequests += 1
                CanvasRenderUiUpdate()
            },
        )

        val update = participant.onRenderEvent(context, CanvasRenderEvent.RealtimeInkEnded)

        assertEquals(1, coverageRequests)
        assertEquals(setOf(CanvasRenderResourceKind.InkHistory), update.invalidateResources)
    }

    @Test
    fun resourceReadyDoesNotReplanAnAlreadyPublishedDemand() {
        var coverageRequests = 0
        val motion = CanvasViewportMotionTracker().resolve(
            CanvasViewportMotionInput(RectF(0f, 0f, 100f, 100f), 1f, 1f, false, false, false, false),
        )
        val context = CanvasRenderContext(testScene(), motion, motion.anchorGeneration, true, 1L)
        val participant = HistoryRenderParticipant(
            onEvent = { _, _ ->
                CanvasRenderUiUpdate(invalidateResources = setOf(CanvasRenderResourceKind.InkHistory))
            },
            onCoveragePlanRequested = { _, _ ->
                coverageRequests += 1
                CanvasRenderUiUpdate()
            },
        )

        val update = participant.onRenderEvent(
            context,
            CanvasRenderEvent.ResourceReady(
                identity = CanvasRenderIdentity(
                    noteId = 1L,
                    branchId = "main",
                    sceneGeneration = context.sceneSnapshot.generation.value,
                    anchorGeneration = context.motion.anchorGeneration,
                    resourceKind = CanvasRenderResourceKind.InkHistory,
                    stableResourceId = "history:1:main",
                    resourceRevision = 0L,
                ),
                workClass = CanvasRenderWorkClass.VisibleExact,
            ),
        )

        assertEquals(0, coverageRequests)
        assertEquals(setOf(CanvasRenderResourceKind.InkHistory), update.invalidateResources)
    }

    private fun testScene() = CanvasSceneCoordinator().snapshot(
        CanvasSceneInput(
            noteId = 1L, branchId = "main", drawingData = DrawingData(), sceneContentRevision = 0L, layoutRevision = 0L,
            canvasConfig = CanvasConfig(), canvasDimensions = null, pageLayout = null, pageGapPx = 0f,
            pageContents = emptyList(), imageObjects = emptyList(), mathWidgets = emptyList(), noteContentFileStore = null,
            viewportTransform = CanvasViewportTransform(1f, 0f, 0f), viewportRect = RectF(0f, 0f, 1f, 1f), isInteracting = false,
        ),
    )
}
