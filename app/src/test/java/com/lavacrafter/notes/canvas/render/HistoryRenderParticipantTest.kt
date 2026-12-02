// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.render

import android.graphics.RectF
import com.lavacrafter.notes.canvas.scene.CanvasSceneCoordinator
import com.lavacrafter.notes.canvas.scene.CanvasSceneInput
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
    fun cacheHitCoverageInvalidationIsForwardedWithoutResourceReadyAndOnlyOncePerBatch() {
        var requests = 0
        val motion = CanvasViewportMotionTracker().resolve(
            CanvasViewportMotionInput(RectF(0f, 0f, 100f, 100f), 1f, 1f, true, false, false, false),
        )
        val context = CanvasRenderContext(testScene(), motion, motion.anchorGeneration, true, 1L)
        val participant = HistoryRenderParticipant(onCoveragePlanRequested = { _, _ ->
            requests += 1
            CanvasRenderUiUpdate(invalidateResources = setOf(CanvasRenderResourceKind.InkHistory))
        })

        val update = participant.onRenderEvent(context, CanvasRenderEvent.Batch(listOf(
            CanvasRenderEvent.ViewportChanged(context.sceneSnapshot), CanvasRenderEvent.InteractionEnded,
        )))

        assertEquals(1, requests)
        assertEquals(setOf(CanvasRenderResourceKind.InkHistory), update.invalidateResources)
        assertTrue(update.requestPlanCycle.not())
    }

    @Test
    fun cacheOnlyPlanChangePostsSingleBatchedFrameWithoutFurtherInput() {
        val uiTasks = ArrayDeque<Runnable>()
        val frameTasks = ArrayDeque<Runnable>()
        val delivered = mutableListOf<Set<CanvasRenderResourceKind>>()
        val coordinator = CanvasRenderCoordinator(
            postToUi = uiTasks::addLast,
            postToFrame = frameTasks::addLast,
            postFrameInvalidate = { delivered += it },
        )
        var presentationChanged = false
        coordinator.register(HistoryRenderParticipant(onCoveragePlanRequested = { _, _ ->
            CanvasRenderUiUpdate(invalidateResources = if (presentationChanged) {
                setOf(CanvasRenderResourceKind.InkHistory)
            } else emptySet())
        }))
        val scene = testScene()
        val motion = CanvasViewportMotionInput(RectF(0f, 0f, 100f, 100f), 1f, 1f, true, false, false, false)
        coordinator.dispatch(CanvasRenderEvent.ScenePublished(scene), motion)
        uiTasks.removeFirst().run()
        assertTrue(frameTasks.isEmpty())

        presentationChanged = true // Existing HIGH was admitted by the next viewport plan, not rasterized.
        coordinator.dispatch(CanvasRenderEvent.ViewportChanged(scene), motion)
        uiTasks.removeFirst().run()
        assertEquals(1, frameTasks.size)
        frameTasks.removeFirst().run()
        assertEquals(listOf(setOf(CanvasRenderResourceKind.InkHistory)), delivered)
        assertTrue(uiTasks.isEmpty())
        coordinator.detach()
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

    @Test
    fun carriesAfterDemandCallbacksFromEventAndCoverageUpdates() {
        var eventCompletion = 0
        var coverageCompletion = 0
        val motion = CanvasViewportMotionTracker().resolve(
            CanvasViewportMotionInput(RectF(0f, 0f, 100f, 100f), 1f, 1f, false, false, false, false),
        )
        val context = CanvasRenderContext(testScene(), motion, motion.anchorGeneration, true, 1L)
        val participant = HistoryRenderParticipant(
            onEvent = { _, _ -> CanvasRenderUiUpdate(afterDemandPublication = listOf({
                eventCompletion++
                CanvasRenderUiUpdate()
            })) },
            onCoveragePlanRequested = { _, _ -> CanvasRenderUiUpdate(afterDemandPublication = listOf({
                coverageCompletion++
                CanvasRenderUiUpdate()
            })) },
        )

        val update = participant.onRenderEvent(context, CanvasRenderEvent.InteractionEnded)
        update.afterDemandPublication.forEach { it() }

        assertEquals(2, update.afterDemandPublication.size)
        assertEquals(1, eventCompletion)
        assertEquals(1, coverageCompletion)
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
