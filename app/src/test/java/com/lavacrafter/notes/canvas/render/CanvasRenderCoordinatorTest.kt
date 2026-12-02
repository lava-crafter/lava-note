// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.render

import android.graphics.RectF
import com.lavacrafter.notes.canvas.scene.CanvasSceneCoordinator
import com.lavacrafter.notes.canvas.scene.CanvasSceneInput
import com.lavacrafter.notes.canvas.scene.CanvasSceneLayerKind
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasRenderCoordinatorTest {
    @Test
    fun workerResourceReadyMustNotMutateTheUiEventQueue() {
        val fixture = fixture(withPdf = true)
        val participant = RecordingParticipant(CanvasRenderResourceKind.Pdf)
        fixture.coordinator.register(participant)
        fixture.coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motionInput)
        fixture.runUi()
        val pending = CanvasRenderCoordinator::class.java.getDeclaredField("pendingEvents").apply { isAccessible = true }
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val worker = Thread {
            try {
                fixture.coordinator.dispatch(CanvasRenderEvent.ResourceReady(fixture.pdfIdentity(), CanvasRenderWorkClass.VisibleExact))
            } catch (error: Throwable) { failure.set(error) }
        }
        worker.start()
        worker.join(5_000)
        assertFalse(worker.isAlive)
        failure.get()?.let { throw AssertionError(it) }
        assertTrue("Worker completion must be marshalled before touching the UI-owned ArrayList",
            (pending.get(fixture.coordinator) as List<*>).isEmpty())
        assertEquals(1, participant.cycles)
        fixture.runUi()
        assertEquals(2, participant.cycles)
        assertTrue(participant.events.last().single() is CanvasRenderEvent.ResourceReady)
    }

    @Test
    fun queuedWorkerReadyIsDiscardedAfterDetach() {
        val fixture = fixture(withPdf = true)
        val participant = RecordingParticipant(CanvasRenderResourceKind.Pdf)
        fixture.coordinator.register(participant)
        fixture.coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motionInput)
        fixture.runUi()
        val worker = Thread {
            fixture.coordinator.dispatch(CanvasRenderEvent.ResourceReady(fixture.pdfIdentity(), CanvasRenderWorkClass.VisibleExact))
        }
        worker.start()
        worker.join(5_000)
        assertFalse(worker.isAlive)
        fixture.coordinator.detach()
        fixture.runUi()
        assertEquals(1, participant.cycles)
    }

    @Test
    fun multipleEventsInOneUiLoopProduceOnePlanCycle() {
        val fixture = fixture()
        val participant = RecordingParticipant(CanvasRenderResourceKind.InkHistory)
        fixture.coordinator.register(participant)

        fixture.coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motionInput)
        fixture.coordinator.dispatch(CanvasRenderEvent.ViewportChanged(fixture.scene), fixture.motionInput)
        fixture.runUi()

        assertEquals(1, participant.cycles)
        assertEquals(2, participant.events.single().size)
    }

    @Test
    fun sceneAndViewportEventsProduceOnePdfPlan() {
        val fixture = fixture(withPdf = true)
        val participant = RecordingParticipant(CanvasRenderResourceKind.Pdf)
        fixture.coordinator.register(participant)

        fixture.coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motionInput)
        fixture.coordinator.dispatch(CanvasRenderEvent.ViewportChanged(fixture.scene), fixture.motionInput)
        fixture.runUi()

        assertEquals(1, participant.cycles)
        assertEquals(
            listOf(CanvasRenderEvent.ScenePublished::class, CanvasRenderEvent.ViewportChanged::class),
            participant.events.single().map { it::class },
        )
    }

    @Test
    fun interactionEndedReachesPdfParticipantForSettlePlan() {
        val fixture = fixture(withPdf = true)
        val participant = RecordingParticipant(CanvasRenderResourceKind.Pdf)
        fixture.coordinator.register(participant)

        fixture.coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motionInput)
        fixture.runUi()
        fixture.coordinator.dispatch(CanvasRenderEvent.InteractionEnded)
        fixture.runUi()

        assertEquals(2, participant.cycles)
        assertTrue(participant.events.last().contains(CanvasRenderEvent.InteractionEnded))
    }

    @Test
    fun interactionEndedAloneDoesNotGuessSettled() {
        val fixture = fixture(withPdf = true)
        val participant = RecordingParticipant(CanvasRenderResourceKind.Pdf)
        fixture.coordinator.register(participant)
        fixture.coordinator.dispatch(
            CanvasRenderEvent.ScenePublished(fixture.scene),
            fixture.motionInput.copy(isMoving = true, isFastScrolling = true),
        )
        fixture.runUi()

        fixture.coordinator.dispatch(CanvasRenderEvent.InteractionEnded)
        fixture.runUi()

        assertEquals(CanvasViewportMotionState.FarOrFastMove, participant.lastMotion?.state)
    }

    @Test
    fun interactionEndedWithStoppedInputResolvesSettled() {
        val fixture = fixture(withPdf = true)
        val participant = RecordingParticipant(CanvasRenderResourceKind.Pdf)
        fixture.coordinator.register(participant)
        fixture.coordinator.dispatch(
            CanvasRenderEvent.ScenePublished(fixture.scene),
            fixture.motionInput.copy(isMoving = true, isFastScrolling = true),
        )
        fixture.runUi()

        fixture.coordinator.dispatch(
            CanvasRenderEvent.InteractionEnded,
            fixture.motionInput.copy(isMoving = false, isFastScrolling = false),
        )
        fixture.runUi()

        assertEquals(CanvasViewportMotionState.Settled, participant.lastMotion?.state)
    }

    @Test
    fun terminalDemandFlushesQueuedMotionAndOldCallbackCannotReplayIt() {
        val fixture = fixture(withPdf = true)
        val history = RecordingParticipant(CanvasRenderResourceKind.InkHistory)
        val pdf = RecordingParticipant(CanvasRenderResourceKind.Pdf)
        fixture.coordinator.register(history)
        fixture.coordinator.register(pdf)
        fixture.coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene),
            fixture.motionInput.copy(isMoving = true))

        fixture.coordinator.dispatch(CanvasRenderEvent.InteractionEnded,
            fixture.motionInput.copy(liveScale = 10f, stableScale = 10f), immediate = true)
        assertEquals(1, history.cycles) // No UI callback or frame drain needed for final demand.
        assertEquals(history.lastMotion, pdf.lastMotion)
        assertEquals(CanvasViewportMotionState.Settled, pdf.lastMotion?.state)
        assertEquals(10f, pdf.lastMotion?.rasterTargetScale)

        fixture.coordinator.dispatch(CanvasRenderEvent.InteractionStarted,
            fixture.motionInput.copy(isMoving = true, operationGeneration = 2L))
        fixture.runUi()
        assertEquals(2, history.cycles)
        assertEquals(2, pdf.cycles)
        assertTrue(pdf.lastMotion?.state != CanvasViewportMotionState.Settled)
    }

    @Test
    fun immediateTerminalCyclePublishesAllDemandsBeforeCompletionAndAggregatesUpdates() {
        val fixture = fixture(withPdf = true, withImage = true)
        val order = mutableListOf<String>()
        var completions = 0
        val completionInvalidations = setOf(CanvasRenderResourceKind.Pdf, CanvasRenderResourceKind.Image)
        fun participant(kind: CanvasRenderResourceKind, label: String) = object : CanvasRenderParticipant {
            override val resourceKind = kind
            override fun onRenderEvent(context: CanvasRenderContext, event: CanvasRenderEvent): CanvasRenderUiUpdate {
                order += "$label-demand"
                return CanvasRenderUiUpdate(afterDemandPublication = listOf({
                    order += "$label-draw-preparation"
                    completions++
                    CanvasRenderUiUpdate(requestPlanCycle = true, invalidateResources = completionInvalidations)
                }))
            }
            override fun onDetached() = Unit
            override fun onRenderingActiveChanged(active: Boolean) = Unit
            override fun trimMemory(level: Int) = Unit
        }
        fixture.coordinator.register(participant(CanvasRenderResourceKind.InkHistory, "ink"))
        fixture.coordinator.register(participant(CanvasRenderResourceKind.Pdf, "pdf"))
        fixture.coordinator.register(participant(CanvasRenderResourceKind.Image, "image"))

        fixture.coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motionInput)
        fixture.coordinator.dispatch(CanvasRenderEvent.InteractionEnded, immediate = true)

        assertEquals(listOf("ink-demand", "pdf-demand", "image-demand", "ink-draw-preparation",
            "pdf-draw-preparation", "image-draw-preparation"), order)
        assertEquals(3, completions)
        assertEquals(1, fixture.frames.size)
        assertEquals(2, fixture.ui.size) // Old queued callback plus the single aggregated request.
        fixture.ui.removeFirst().run() // The callback invalidated by the immediate cycle is inert.
        assertEquals(3, completions)
        assertEquals(1, fixture.ui.size)
        fixture.runUi()
        assertEquals(3, completions)
        assertEquals(1, fixture.frames.size)
        fixture.runFrames()
        assertEquals(listOf(completionInvalidations), fixture.invalidations)
    }

    @Test
    fun aBurstOfWorkerCompletionsFromBothLayersBatchesIntoOnePlanCycleAndOneInvalidate() {
        val fixture = fixture(withPdf = true)
        val pdf = RecordingParticipant(CanvasRenderResourceKind.Pdf, setOf(CanvasRenderResourceKind.Pdf))
        val ink = RecordingParticipant(CanvasRenderResourceKind.InkHistory, setOf(CanvasRenderResourceKind.InkHistory))
        fixture.coordinator.register(pdf)
        fixture.coordinator.register(ink)
        fixture.coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motionInput)
        fixture.runUi()
        fixture.runFrames()
        fixture.invalidations.clear()

        val worker = Thread {
            repeat(20) {
                fixture.coordinator.dispatch(CanvasRenderEvent.ResourceReady(fixture.pdfIdentity(), CanvasRenderWorkClass.VisibleExact))
                fixture.coordinator.dispatch(CanvasRenderEvent.ResourceReady(fixture.historyIdentity(), CanvasRenderWorkClass.VisibleExact))
            }
        }
        worker.start()
        worker.join(5_000)
        fixture.runUi()
        fixture.runFrames()

        assertEquals(2, pdf.cycles)
        assertEquals(2, ink.cycles)
        assertEquals(20, pdf.events.last().size)
        assertEquals(20, ink.events.last().size)
        assertEquals(listOf(setOf(CanvasRenderResourceKind.Pdf, CanvasRenderResourceKind.InkHistory)), fixture.invalidations)
        fixture.runUi()
        fixture.runFrames()
        assertEquals("nothing further is scheduled once the burst is applied", 2, pdf.cycles)
        assertEquals(1, fixture.invalidations.size)
    }

    @Test
    fun validPdfResourceReadyReachesPdfParticipantAndInvalidatesPdf() {
        val fixture = fixture(withPdf = true)
        val participant = RecordingParticipant(
            resourceKind = CanvasRenderResourceKind.Pdf,
            invalidates = setOf(CanvasRenderResourceKind.Pdf),
        )
        fixture.coordinator.register(participant)
        fixture.coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motionInput)
        fixture.runUi()
        fixture.invalidations.clear()

        fixture.coordinator.dispatch(
            CanvasRenderEvent.ResourceReady(fixture.pdfIdentity(), CanvasRenderWorkClass.VisibleExact),
        )
        fixture.runUi()
        fixture.runFrames()

        assertEquals(2, participant.cycles)
        assertTrue(participant.events.last().single() is CanvasRenderEvent.ResourceReady)
        assertEquals(listOf(setOf(CanvasRenderResourceKind.Pdf)), fixture.invalidations)
    }

    @Test
    fun stalePdfResourceReadyIsDroppedBeforePdfParticipant() {
        val fixture = fixture(withPdf = true)
        val participant = RecordingParticipant(CanvasRenderResourceKind.Pdf)
        fixture.coordinator.register(participant)
        fixture.coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motionInput)
        fixture.runUi()

        fixture.coordinator.dispatch(
            CanvasRenderEvent.ResourceReady(
                fixture.pdfIdentity(sceneGeneration = fixture.scene.generation.value + 1L),
                CanvasRenderWorkClass.VisibleExact,
            ),
        )
        fixture.runUi()

        assertEquals(1, participant.cycles)
    }

    @Test
    fun currentImageResourceReadyReachesImageParticipantAndInvalidatesContent() {
        val fixture = fixture(withImage = true)
        val participant = RecordingParticipant(
            resourceKind = CanvasRenderResourceKind.Image,
            invalidates = setOf(CanvasRenderResourceKind.Image),
        )
        fixture.coordinator.register(participant)
        fixture.coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motionInput)
        fixture.runUi()

        fixture.coordinator.dispatch(
            CanvasRenderEvent.ResourceReady(fixture.imageIdentity(), CanvasRenderWorkClass.VisibleExact),
        )
        fixture.runUi()
        fixture.runFrames()

        assertEquals(2, participant.cycles)
        assertTrue(participant.events.last().single() is CanvasRenderEvent.ResourceReady)
        assertEquals(listOf(setOf(CanvasRenderResourceKind.Image)), fixture.invalidations)
    }

    @Test
    fun staleImageResourceReadyIsDroppedBeforeImageParticipant() {
        val fixture = fixture(withImage = true)
        val participant = RecordingParticipant(CanvasRenderResourceKind.Image)
        fixture.coordinator.register(participant)
        fixture.coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motionInput)
        fixture.runUi()

        fixture.coordinator.dispatch(
            CanvasRenderEvent.ResourceReady(
                fixture.imageIdentity(resourceRevision = fixture.imageIdentity().resourceRevision + 1L),
                CanvasRenderWorkClass.VisibleExact,
            ),
        )
        fixture.runUi()

        assertEquals(1, participant.cycles)
    }

    @Test
    fun historyAndPdfReceiveTheSameCoordinatorMotionSnapshot() {
        val fixture = fixture(withPdf = true)
        val history = RecordingParticipant(CanvasRenderResourceKind.InkHistory)
        val pdf = RecordingParticipant(CanvasRenderResourceKind.Pdf)
        fixture.coordinator.register(history)
        fixture.coordinator.register(pdf)

        fixture.coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motionInput)
        fixture.runUi()

        assertEquals(history.lastMotion, pdf.lastMotion)
    }

    @Test
    fun multipleParticipantUpdatesProduceOneFrameInvalidate() {
        val fixture = fixture()
        fixture.coordinator.register(RecordingParticipant(CanvasRenderResourceKind.InkHistory, setOf(CanvasRenderResourceKind.InkHistory)))
        fixture.coordinator.register(RecordingParticipant(CanvasRenderResourceKind.Pdf, setOf(CanvasRenderResourceKind.Pdf)))

        fixture.coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motionInput)
        fixture.runUi()
        fixture.runFrames()

        assertEquals(listOf(setOf(CanvasRenderResourceKind.InkHistory, CanvasRenderResourceKind.Pdf)), fixture.invalidations)
    }

    @Test
    fun staleResourceReadyIsDroppedBeforeParticipant() {
        val fixture = fixture()
        val participant = RecordingParticipant(CanvasRenderResourceKind.InkHistory)
        fixture.coordinator.register(participant)
        fixture.coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motionInput)
        fixture.runUi()
        val stale = fixture.historyIdentity(sceneGeneration = fixture.scene.generation.value + 1)

        fixture.coordinator.dispatch(CanvasRenderEvent.ResourceReady(stale, CanvasRenderWorkClass.VisibleExact))
        fixture.runUi()

        assertEquals(1, participant.cycles)
    }

    @Test
    fun staleResourceReadyIsReportedToTheMeasurementHook() {
        val fixture = fixture()
        val reported = mutableListOf<CanvasRenderIdentity>()
        val coordinator = CanvasRenderCoordinator(fixture.ui::addLast, fixture.frames::addLast, fixture.invalidations::add,
            onStaleReady = reported::add)
        coordinator.register(RecordingParticipant(CanvasRenderResourceKind.InkHistory))
        coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motionInput)
        fixture.runUi()
        val stale = fixture.historyIdentity(sceneGeneration = fixture.scene.generation.value + 1)

        coordinator.dispatch(CanvasRenderEvent.ResourceReady(stale, CanvasRenderWorkClass.VisibleExact))

        assertEquals(listOf(stale), reported)
    }

    @Test
    fun detachDropsPendingPlanAndInvalidate() {
        val fixture = fixture()
        val participant = RecordingParticipant(CanvasRenderResourceKind.InkHistory, setOf(CanvasRenderResourceKind.InkHistory))
        fixture.coordinator.register(participant)
        fixture.coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motionInput)
        fixture.coordinator.detach()
        fixture.runUi()
        fixture.runFrames()

        assertEquals(0, participant.cycles)
        assertTrue(fixture.invalidations.isEmpty())
    }

    @Test
    fun memoryPressureIsDeliveredToEveryRegisteredParticipant() {
        val fixture = fixture()
        val history = RecordingParticipant(CanvasRenderResourceKind.InkHistory)
        val pdf = RecordingParticipant(CanvasRenderResourceKind.Pdf)
        fixture.coordinator.register(history)
        fixture.coordinator.register(pdf)

        fixture.coordinator.trimMemory(10)

        assertEquals(listOf(10), history.trimLevels)
        assertEquals(listOf(10), pdf.trimLevels)
    }

    @Test
    fun visibleUnfocusedKeepsRenderingAndExactParticipantsActive() {
        val fixture = fixture(withPdf = true)
        val participant = RecordingParticipant(CanvasRenderResourceKind.Pdf)
        fixture.coordinator.register(participant)
        fixture.coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motionInput)
        fixture.runUi()

        fixture.coordinator.setRuntimeState(CanvasRuntimeState.VisibleUnfocused)
        fixture.coordinator.dispatch(CanvasRenderEvent.ViewportChanged(fixture.scene), fixture.motionInput)
        fixture.runUi()

        assertEquals(2, participant.cycles)
        assertTrue(participant.renderingActive.all { it })
        assertTrue(participant.activityChanges.isEmpty())
    }

    @Test
    fun suspendedDropsPendingAndLateEventsThenRebuildsFromCurrentViewport() {
        val fixture = fixture(withPdf = true)
        val participant = RecordingParticipant(CanvasRenderResourceKind.Pdf)
        fixture.coordinator.register(participant)
        fixture.coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motionInput)

        fixture.coordinator.setRuntimeState(CanvasRuntimeState.Suspended)
        fixture.runUi()
        fixture.coordinator.dispatch(CanvasRenderEvent.ViewportChanged(fixture.scene), fixture.motionInput)
        fixture.coordinator.dispatch(
            CanvasRenderEvent.ResourceReady(fixture.pdfIdentity(), CanvasRenderWorkClass.VisibleExact),
        )
        fixture.runUi()

        assertEquals(0, participant.cycles)
        assertEquals(listOf(false), participant.activityChanges)

        val resumedViewport = RectF(100f, 200f, 300f, 400f)
        val resumedMotion = fixture.motionInput.copy(viewportRect = resumedViewport)
        fixture.coordinator.setRuntimeState(CanvasRuntimeState.VisibleUnfocused)
        fixture.coordinator.dispatch(CanvasRenderEvent.ViewportChanged(fixture.scene), resumedMotion)
        fixture.runUi()

        assertEquals(1, participant.cycles)
        assertTrue(participant.renderingActive.single())
        assertEquals(resumedViewport, participant.lastMotion?.currentViewportRect)
        assertEquals(listOf(false, true), participant.activityChanges)
    }

    @Test
    fun viewportDispatchRepeatingTheLastPlanIsCoalescedOnlyWhenTheCallerSaysItsInputsAreUnchanged() {
        val fixture = fixture(withPdf = true)
        val participant = RecordingParticipant(CanvasRenderResourceKind.InkHistory)
        fixture.coordinator.register(participant)
        fixture.coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motionInput)
        fixture.runUi()
        assertEquals(1, participant.cycles)

        // An unrelated recomposition (the scrollbar fading out after a stop) re-runs the host update.
        fixture.coordinator.dispatch(CanvasRenderEvent.ViewportChanged(fixture.scene), fixture.motionInput, coalesceUnchanged = true)
        fixture.runUi()
        assertEquals(1, participant.cycles)

        fixture.coordinator.dispatch(CanvasRenderEvent.ViewportChanged(fixture.scene), fixture.motionInput)
        fixture.runUi()
        assertEquals("View inputs changed: the same scene and motion must still be planned", 2, participant.cycles)

        val moved = fixture.motionInput.copy(viewportRect = RectF(0f, 10f, 100f, 110f))
        fixture.coordinator.dispatch(CanvasRenderEvent.ViewportChanged(fixture.scene), moved, coalesceUnchanged = true)
        fixture.runUi()
        assertEquals(3, participant.cycles)
        assertEquals(RectF(0f, 10f, 100f, 110f), participant.lastMotion?.currentViewportRect)
    }

    @Test
    fun coalescingStillResolvesMotionAndARuntimeChangeForcesTheNextPlan() {
        val fixture = fixture(withPdf = true)
        val resolved = mutableListOf<CanvasViewportMotionSnapshot>()
        val coordinator = CanvasRenderCoordinator(fixture.ui::addLast, fixture.frames::addLast, fixture.invalidations::add,
            onMotionResolved = { resolved += it })
        val participant = RecordingParticipant(CanvasRenderResourceKind.Pdf)
        coordinator.register(participant)
        coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motionInput)
        fixture.runUi()
        coordinator.dispatch(CanvasRenderEvent.ViewportChanged(fixture.scene), fixture.motionInput, coalesceUnchanged = true)
        fixture.runUi()
        assertEquals(1, participant.cycles)
        assertEquals("Views clear their shared motion on every input pass; it must be reinstalled", 2, resolved.size)

        coordinator.setRuntimeState(CanvasRuntimeState.VisibleUnfocused)
        coordinator.dispatch(CanvasRenderEvent.ViewportChanged(fixture.scene), fixture.motionInput, coalesceUnchanged = true)
        fixture.runUi()
        assertEquals(2, participant.cycles)

        coordinator.dispatch(CanvasRenderEvent.ViewportChanged(fixture.scene), fixture.motionInput, coalesceUnchanged = true,
            immediate = true)
        assertEquals("A terminal flush is never coalesced", 3, participant.cycles)
    }

    @Test
    fun aTrimThatClearedDemandsForcesTheNextPlanOfAnUnchangedViewport() {
        val fixture = fixture(withPdf = true)
        var demandClearingTrims = 0L
        val coordinator = CanvasRenderCoordinator(fixture.ui::addLast, fixture.frames::addLast, fixture.invalidations::add,
            demandClearingTrims = { demandClearingTrims })
        val participant = RecordingParticipant(CanvasRenderResourceKind.Image)
        coordinator.register(participant)
        coordinator.dispatch(CanvasRenderEvent.ScenePublished(fixture.scene), fixture.motionInput)
        fixture.runUi()
        coordinator.dispatch(CanvasRenderEvent.ViewportChanged(fixture.scene), fixture.motionInput, coalesceUnchanged = true)
        fixture.runUi()
        assertEquals(1, participant.cycles)

        demandClearingTrims += 1L
        coordinator.dispatch(CanvasRenderEvent.ViewportChanged(fixture.scene), fixture.motionInput, coalesceUnchanged = true)
        fixture.runUi()
        assertEquals(2, participant.cycles)

        coordinator.dispatch(CanvasRenderEvent.ViewportChanged(fixture.scene), fixture.motionInput, coalesceUnchanged = true)
        fixture.runUi()
        assertEquals("The replanned demands stand until the next trim", 2, participant.cycles)
    }

    @Test
    fun runtimePolicySuspendsOnlyWhenNotVisible() {
        assertEquals(CanvasRuntimeState.VisibleFocused, CanvasRuntimeState.resolve(visible = true, focused = true))
        assertEquals(CanvasRuntimeState.VisibleUnfocused, CanvasRuntimeState.resolve(visible = true, focused = false))
        assertEquals(CanvasRuntimeState.Suspended, CanvasRuntimeState.resolve(visible = false, focused = true))
        assertFalse(CanvasRuntimeState.Suspended.renderingActive)
    }

    private class Fixture(withPdf: Boolean = false, withImage: Boolean = false) {
        val ui = ArrayDeque<Runnable>()
        val frames = ArrayDeque<Runnable>()
        val invalidations = mutableListOf<Set<CanvasRenderResourceKind>>()
        private val pageContents = if (withPdf) {
            listOf(
                PageContentData(
                    pageIndex = 0,
                    type = PageContentType.PDF,
                    sourcePath = "doc.pdf",
                    sourcePageWidth = 100f,
                    sourcePageHeight = 100f,
                ),
            )
        } else {
            emptyList()
        }
        private val pageLayout = pageContents.takeIf { it.isNotEmpty() }?.let {
            PageLayout.build(
                pageContents = it,
                defaultPageWidthPx = 100f,
                defaultPageHeightPx = 100f,
                pageGapPx = 0f,
            )
        }
        val scene = CanvasSceneCoordinator().snapshot(
            CanvasSceneInput(
                noteId = 1L, branchId = "main", drawingData = DrawingData(), sceneContentRevision = 0L, layoutRevision = 0L,
                canvasConfig = CanvasConfig(), canvasDimensions = null, pageLayout = pageLayout, pageGapPx = 0f,
                pageContents = pageContents,
                imageObjects = if (withImage) {
                    listOf(
                        ImageObjectData(
                            id = 7L,
                            pageIndex = 0,
                            sourcePath = "image.png",
                            xOnPage = 10f,
                            yOnPage = 10f,
                            width = 20f,
                            height = 20f,
                        ),
                    )
                } else {
                    emptyList()
                },
                mathWidgets = emptyList(), noteContentFileStore = null,
                viewportTransform = CanvasViewportTransform(1f, 0f, 0f), viewportRect = RectF(0f, 0f, 100f, 100f), isInteracting = false,
            ),
        )
        val motionInput = CanvasViewportMotionInput(RectF(0f, 0f, 100f, 100f), 1f, 1f, false, false, false, false)
        val coordinator = CanvasRenderCoordinator(ui::addLast, frames::addLast, invalidations::add)

        fun pdfIdentity(sceneGeneration: Long = scene.generation.value): CanvasRenderIdentity {
            val layer = scene.layers.single { it.kind == CanvasSceneLayerKind.Pdf }
            return CanvasRenderIdentity(1L, "main", sceneGeneration, 1L, CanvasRenderResourceKind.Pdf, layer.stableResourceId, layer.revision)
        }

        fun runUi() { while (ui.isNotEmpty()) ui.removeFirst().run() }
        fun runFrames() { while (frames.isNotEmpty()) frames.removeFirst().run() }
        fun historyIdentity(sceneGeneration: Long = scene.generation.value): CanvasRenderIdentity {
            val layer = scene.layers.single { it.kind.name == "InkHistory" }
            return CanvasRenderIdentity(1L, "main", sceneGeneration, 1L, CanvasRenderResourceKind.InkHistory, layer.stableResourceId, layer.revision)
        }
        fun imageIdentity(resourceRevision: Long? = null): CanvasRenderIdentity {
            val layer = scene.layers.single { it.kind == CanvasSceneLayerKind.Image }
            return CanvasRenderIdentity(
                1L,
                "main",
                scene.generation.value,
                1L,
                CanvasRenderResourceKind.Image,
                layer.stableResourceId,
                resourceRevision ?: layer.revision,
            )
        }
    }

    private fun fixture(withPdf: Boolean = false, withImage: Boolean = false) = Fixture(withPdf, withImage)

    private class RecordingParticipant(
        override val resourceKind: CanvasRenderResourceKind,
        private val invalidates: Set<CanvasRenderResourceKind> = emptySet(),
    ) : CanvasRenderParticipant {
        var cycles = 0
        val events = mutableListOf<List<CanvasRenderEvent>>()
        val trimLevels = mutableListOf<Int>()
        val renderingActive = mutableListOf<Boolean>()
        val activityChanges = mutableListOf<Boolean>()
        var lastMotion: CanvasViewportMotionSnapshot? = null
        override fun onRenderEvent(context: CanvasRenderContext, event: CanvasRenderEvent): CanvasRenderUiUpdate {
            cycles++
            lastMotion = context.motion
            renderingActive += context.renderingActive
            events += (event as CanvasRenderEvent.Batch).events
            return CanvasRenderUiUpdate(invalidateResources = invalidates)
        }
        override fun onDetached() = Unit
        override fun onRenderingActiveChanged(active: Boolean) { activityChanges += active }
        override fun trimMemory(level: Int) { trimLevels += level }
    }
}
