package com.lavacrafter.notes.canvas.scene

import android.graphics.RectF
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasSceneCoordinatorTest {
    @Test
    fun gestureFreezesPublishedSceneAndSettlesAtomically() {
        val coordinator = CanvasSceneCoordinator()
        val initialTransform = CanvasViewportTransform(1f, 0f, 0f)
        val movedTransform = CanvasViewportTransform(2f, 30f, 40f)
        val initial = coordinator.snapshot(input(transform = initialTransform))

        val presented = coordinator.snapshot(
            input(transform = movedTransform, interacting = true)
        )

        assertEquals(initial.generation, presented.generation)
        assertEquals(initialTransform, presented.viewport.transform)
        assertEquals(movedTransform, presented.viewport.presentationTransform)

        val settled = coordinator.snapshot(input(transform = movedTransform))

        assertTrue(settled.generation.value > initial.generation.value)
        assertEquals(movedTransform, settled.viewport.transform)
        assertNull(settled.viewport.presentationTransform)
    }

    @Test
    fun branchAndContentChangesPublishNewGenerations() {
        val coordinator = CanvasSceneCoordinator()
        val drawingData = DrawingData()
        val initial = coordinator.snapshot(input(drawingData = drawingData))
        val unchanged = coordinator.snapshot(input(drawingData = drawingData))
        val otherBranch = coordinator.snapshot(input(drawingData = drawingData, branchId = "other"))

        assertEquals(initial.generation, unchanged.generation)
        assertTrue(otherBranch.generation.value > initial.generation.value)
        assertEquals("other", otherBranch.branchId)
        assertTrue(otherBranch.layers.all { it.stableResourceId.contains("branch:other") })
    }

    @Test
    fun allPersistentLayerDescriptorsBelongToOneGenerationSnapshot() {
        val snapshot = CanvasSceneCoordinator().snapshot(input())

        assertEquals(
            setOf(
                CanvasSceneLayerKind.PageBackground,
                CanvasSceneLayerKind.InkHistory,
                CanvasSceneLayerKind.Image,
                CanvasSceneLayerKind.Math,
            ),
            snapshot.layers.mapTo(linkedSetOf()) { it.kind },
        )
        assertTrue(snapshot.layers.map { it.stableResourceId }.distinct().size == snapshot.layers.size)
    }

    private fun input(
        drawingData: DrawingData = DrawingData(),
        branchId: String = "main",
        transform: CanvasViewportTransform = CanvasViewportTransform(1f, 0f, 0f),
        interacting: Boolean = false,
    ): CanvasSceneInput {
        return CanvasSceneInput(
            noteId = 7L,
            branchId = branchId,
            drawingData = drawingData,
            layoutRevision = 0L,
            canvasConfig = CanvasConfig(),
            canvasDimensions = null,
            pageLayout = null,
            pageGapPx = 0f,
            pageContents = emptyList(),
            imageObjects = emptyList(),
            mathWidgets = emptyList(),
            noteContentFileStore = null,
            viewportTransform = transform,
            viewportRect = RectF(0f, 0f, 100f, 100f),
            isInteracting = interacting,
        )
    }
}
