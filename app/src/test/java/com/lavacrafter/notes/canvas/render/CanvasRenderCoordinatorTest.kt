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
class CanvasRenderCoordinatorTest {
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

    private class Fixture {
        val ui = ArrayDeque<Runnable>()
        val frames = ArrayDeque<Runnable>()
        val invalidations = mutableListOf<Set<CanvasRenderResourceKind>>()
        val scene = CanvasSceneCoordinator().snapshot(
            CanvasSceneInput(
                noteId = 1L, branchId = "main", drawingData = DrawingData(), layoutRevision = 0L,
                canvasConfig = CanvasConfig(), canvasDimensions = null, pageLayout = null, pageGapPx = 0f,
                pageContents = emptyList(), imageObjects = emptyList(), mathWidgets = emptyList(), noteContentFileStore = null,
                viewportTransform = CanvasViewportTransform(1f, 0f, 0f), viewportRect = RectF(0f, 0f, 100f, 100f), isInteracting = false,
            ),
        )
        val motionInput = CanvasViewportMotionInput(RectF(0f, 0f, 100f, 100f), 1f, 1f, false, false, false, false)
        val coordinator = CanvasRenderCoordinator(ui::addLast, frames::addLast, invalidations::add)

        fun runUi() { while (ui.isNotEmpty()) ui.removeFirst().run() }
        fun runFrames() { while (frames.isNotEmpty()) frames.removeFirst().run() }
        fun historyIdentity(sceneGeneration: Long = scene.generation.value): CanvasRenderIdentity {
            val layer = scene.layers.single { it.kind.name == "InkHistory" }
            return CanvasRenderIdentity(1L, "main", sceneGeneration, 1L, CanvasRenderResourceKind.InkHistory, layer.stableResourceId, layer.revision)
        }
    }

    private fun fixture() = Fixture()

    private class RecordingParticipant(
        override val resourceKind: CanvasRenderResourceKind,
        private val invalidates: Set<CanvasRenderResourceKind> = emptySet(),
    ) : CanvasRenderParticipant {
        var cycles = 0
        val events = mutableListOf<List<CanvasRenderEvent>>()
        val trimLevels = mutableListOf<Int>()
        override fun onRenderEvent(context: CanvasRenderContext, event: CanvasRenderEvent): CanvasRenderUiUpdate {
            cycles++
            events += (event as CanvasRenderEvent.Batch).events
            return CanvasRenderUiUpdate(invalidateResources = invalidates)
        }
        override fun onDetached() = Unit
        override fun trimMemory(level: Int) { trimLevels += level }
    }
}
