package com.lavacrafter.notes.canvas.render

import android.graphics.RectF
import com.lavacrafter.notes.canvas.scene.CanvasSceneCoordinator
import com.lavacrafter.notes.canvas.scene.CanvasSceneInput
import com.lavacrafter.notes.canvas.scene.CanvasSceneLayerKind
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.ink.image.ImageDemand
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
class ImageRenderParticipantTest {
    @Test
    fun interactionEndedAfterZoomPublishesSettledDemand() {
        val published = mutableListOf<ImageDemand>()
        val participant = ImageRenderParticipant(ImageRenderPlanner(), published::add)

        participant.onRenderEvent(
            context(CanvasViewportMotionState.ZoomUnsettled, scale = 2f),
            CanvasRenderEvent.ViewportChanged(scene()),
        )
        assertEquals(1, published.size)
        assertTrue(published.single().requiredRequests.isNotEmpty())
        val update = participant.onRenderEvent(context(CanvasViewportMotionState.Settled, scale = 2f), CanvasRenderEvent.InteractionEnded)

        assertEquals(2, published.size)
        assertTrue(published.last().requiredRequests.isNotEmpty())
        assertEquals(setOf(CanvasRenderResourceKind.Image), update.invalidateResources)
    }

    @Test
    fun acceptedImageReadyRequestsImageInvalidation() {
        val participant = ImageRenderParticipant(ImageRenderPlanner(), {})
        val update = participant.onRenderEvent(
            context(CanvasViewportMotionState.Settled),
            CanvasRenderEvent.ResourceReady(identity(), CanvasRenderWorkClass.VisibleExact),
        )

        assertEquals(setOf(CanvasRenderResourceKind.Image), update.invalidateResources)
    }

    @Test
    fun viewportChangeInvalidatesImageLayerEvenWhenRasterIsAlreadyCached() {
        val participant = ImageRenderParticipant(ImageRenderPlanner(), {})

        val update = participant.onRenderEvent(
            context(CanvasViewportMotionState.MediumMove),
            CanvasRenderEvent.ViewportChanged(scene()),
        )

        assertEquals(setOf(CanvasRenderResourceKind.Image), update.invalidateResources)
    }

    @Test
    fun inactiveClearsDemandWhileDetachClosesAndTrimIsForwarded() {
        var inactive = 0
        var detached = 0
        var trimLevel = -1
        val participant = ImageRenderParticipant(
            planner = ImageRenderPlanner(),
            publishDemand = {},
            onTrimMemory = { trimLevel = it },
            onInactiveCallback = { inactive += 1 },
            onDetachedCallback = { detached += 1 },
        )

        participant.trimMemory(42)
        participant.onRenderingActiveChanged(false)
        participant.onDetached()

        assertEquals(42, trimLevel)
        assertEquals(1, inactive)
        assertEquals(1, detached)
    }

    private fun context(state: CanvasViewportMotionState, scale: Float = 1f): CanvasRenderContext {
        val scene = scene()
        return CanvasRenderContext(
            scene,
            CanvasViewportMotionSnapshot(state, RectF(0f, 0f, 100f, 100f), RectF(0f, 0f, 100f, 100f), scale, scale, 0f, 0f, 0f, 1L),
            1L,
            true,
            1L,
        )
    }

    private fun identity(): CanvasRenderIdentity {
        val scene = scene()
        val layer = scene.layers.single { it.kind == CanvasSceneLayerKind.Image }
        return CanvasRenderIdentity(
            scene.noteId, scene.branchId, scene.generation.value, 1L, CanvasRenderResourceKind.Image,
            layer.stableResourceId, layer.revision,
        )
    }

    private fun scene() = CanvasSceneCoordinator().snapshot(
        CanvasSceneInput(
            noteId = 1L, branchId = "main", drawingData = DrawingData(), layoutRevision = 0L,
            canvasConfig = CanvasConfig(), canvasDimensions = null, pageLayout = null, pageGapPx = 0f,
            pageContents = emptyList(),
            imageObjects = listOf(ImageObjectData(1L, 0, sourcePath = "image.png", xOnPage = 20f, yOnPage = 20f, width = 20f, height = 20f)),
            mathWidgets = emptyList(), noteContentFileStore = null,
            viewportTransform = CanvasViewportTransform(1f, 0f, 0f), viewportRect = RectF(0f, 0f, 100f, 100f), isInteracting = false,
        ),
    )
}
