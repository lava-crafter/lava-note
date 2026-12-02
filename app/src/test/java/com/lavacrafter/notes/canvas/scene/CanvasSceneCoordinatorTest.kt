// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.scene

import android.graphics.RectF
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasSceneCoordinatorTest {
    @Test fun cropPreviewRebuildsRuntimeSceneWithoutChangingDocumentOrLayerOrder() {
        val coordinator = CanvasSceneCoordinator()
        val committed = image(11L).copy(crop = com.lavacrafter.notes.data.ImageCropRect(left = 0.5f))
        val source = input(imageObjects = listOf(committed, image(12L)))
        val initial = coordinator.snapshot(source)
        val full = committed.copy(xOnPage = -20f, width = 40f, crop = com.lavacrafter.notes.data.ImageCropRect())
        val preview = coordinator.snapshot(source.copy(imagePreviewOverride = full))
        assertTrue(preview.generation.value > initial.generation.value)
        assertEquals(full, preview.imageObjects.first())
        assertEquals(initial.contentNodes.map { it.contentId }, preview.contentNodes.map { it.contentId })
        assertEquals(committed, source.imageObjects.first())
        assertEquals(source.sceneContentRevision, preview.sceneContentRevision)
        val cancelled = coordinator.snapshot(source)
        assertTrue(cancelled.generation.value > preview.generation.value)
        assertEquals(initial.imageObjects, cancelled.imageObjects)
    }

    @Test
    fun gestureFreezesPublishedSceneAndSettlesAtomically() {
        val coordinator = CanvasSceneCoordinator()
        val drawingData = DrawingData()
        val initialTransform = CanvasViewportTransform(1f, 0f, 0f)
        val movedTransform = CanvasViewportTransform(2f, 30f, 40f)
        val initial = coordinator.snapshot(input(drawingData = drawingData, transform = initialTransform))

        val presented = coordinator.snapshot(
            input(drawingData = drawingData, transform = movedTransform, interacting = true)
        )

        assertEquals(initial.generation, presented.generation)
        assertEquals(initialTransform, presented.viewport.transform)
        assertEquals(movedTransform, presented.viewport.presentationTransform)

        val settled = coordinator.snapshot(input(drawingData = drawingData, transform = movedTransform))

        assertTrue(settled.generation.value > initial.generation.value)
        assertEquals(movedTransform, settled.viewport.transform)
        assertNull(settled.viewport.presentationTransform)
    }

    @Test
    fun imageMutationPublishesDuringGestureWithoutAdvancingFrozenViewport() {
        val coordinator = CanvasSceneCoordinator()
        val initialTransform = CanvasViewportTransform(1f, 0f, 0f)
        val presentedTransform = CanvasViewportTransform(1f, -30f, -40f)
        val initial = coordinator.snapshot(
            input(transform = initialTransform, imageObjects = listOf(image(11L)))
        )
        val movedImage = image(11L).copy(xOnPage = 80f, yOnPage = 90f)

        val updated = coordinator.snapshot(
            input(
                transform = presentedTransform,
                interacting = true,
                imageObjects = listOf(movedImage),
                sceneContentRevision = 1L,
            )
        )

        assertTrue(updated.generation.value > initial.generation.value)
        assertEquals(movedImage, updated.imageObjects.single())
        assertEquals(initialTransform, updated.viewport.transform)
        assertEquals(presentedTransform, updated.viewport.presentationTransform)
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
    fun viewportOnlyUpdatesReusePublishedContentAndOnlySettledViewportAdvancesGeneration() {
        val coordinator = CanvasSceneCoordinator()
        val drawingData = DrawingData()
        val image = image(11L)
        val initial = coordinator.snapshot(
            input(drawingData = drawingData, imageObjects = listOf(image), sceneContentRevision = 4L)
        )

        val presented = coordinator.snapshot(
            input(
                transform = CanvasViewportTransform(1.5f, -20f, -30f),
                interacting = true,
                drawingData = drawingData,
                imageObjects = listOf(image),
                sceneContentRevision = 4L,
            )
        )
        val settled = coordinator.snapshot(
            input(
                transform = CanvasViewportTransform(1.5f, -20f, -30f),
                drawingData = drawingData,
                imageObjects = listOf(image),
                sceneContentRevision = 4L,
            )
        )

        assertEquals(initial.generation, presented.generation)
        assertTrue(settled.generation.value > initial.generation.value)
        assertSame(initial.layers, presented.layers)
        assertSame(initial.layers, settled.layers)
        assertSame(initial.contentNodes, settled.contentNodes)
        assertSame(initial.hitTestNodes, settled.hitTestNodes)
        assertSame(initial.imageObjects, settled.imageObjects)
    }

    @Test
    fun authoritativeContentRevisionPublishesNewGeneration() {
        val coordinator = CanvasSceneCoordinator()
        val initial = coordinator.snapshot(
            input(imageObjects = listOf(image(11L)), sceneContentRevision = 8L)
        )
        val updatedImage = image(11L).copy(xOnPage = 60f)

        val updated = coordinator.snapshot(
            input(imageObjects = listOf(updatedImage), sceneContentRevision = 9L)
        )

        assertTrue(updated.generation.value > initial.generation.value)
        assertEquals(9L, updated.sceneContentRevision)
        assertEquals(updatedImage, updated.imageObjects.single())
    }

    @Test
    fun allPersistentLayerDescriptorsBelongToOneGenerationSnapshot() {
        val snapshot = CanvasSceneCoordinator().snapshot(input())

        assertEquals(
            setOf(
                CanvasSceneLayerKind.PageBackground,
                CanvasSceneLayerKind.InkHistory,
            ),
            snapshot.layers.mapTo(linkedSetOf()) { it.kind },
        )
        assertTrue(snapshot.layers.map { it.stableResourceId }.distinct().size == snapshot.layers.size)
    }

    @Test
    fun instanceLayersUseFixedBandsAndStableContentOrder() {
        val snapshot = CanvasSceneCoordinator().snapshot(
            input(
                imageObjects = listOf(image(11L), image(12L)),
                mathWidgets = listOf(
                    MathWidget(id = 21L, bounds = RectF(0f, 0f, 20f, 20f)),
                    MathWidget(id = 22L, bounds = RectF(10f, 10f, 30f, 30f)),
                ),
            )
        )

        assertEquals(
            listOf(
                CanvasSceneLayerKind.PageBackground,
                CanvasSceneLayerKind.Image,
                CanvasSceneLayerKind.Image,
                CanvasSceneLayerKind.Math,
                CanvasSceneLayerKind.Math,
                CanvasSceneLayerKind.InkHistory,
            ),
            snapshot.layers.map { it.kind },
        )
        assertTrue(snapshot.layers.filter { it.kind == CanvasSceneLayerKind.Image }.all {
            it.band == CanvasSceneLayerBand.Content
        })
        assertTrue(snapshot.layers.filter { it.kind == CanvasSceneLayerKind.Math }.all {
            it.band == CanvasSceneLayerBand.Content
        })
        assertEquals(CanvasSceneLayerBand.InkHistory, snapshot.layers.last().band)
        assertEquals(listOf(22L, 21L, 12L, 11L), CanvasDocumentCompositor().hitTestNodes(snapshot).map { it.contentId })
        assertSame(snapshot.contentNodes, CanvasDocumentCompositor().contentNodes(snapshot))
        assertSame(snapshot.hitTestNodes, CanvasDocumentCompositor().hitTestNodes(snapshot))
    }

    @Test
    fun compositorVisitsDocumentNodesInSceneOrder() {
        val snapshot = CanvasSceneCoordinator().snapshot(
            input(
                imageObjects = listOf(image(11L)),
                mathWidgets = listOf(MathWidget(id = 21L)),
            )
        )
        val visited = mutableListOf<CanvasSceneLayerKind>()

        CanvasDocumentCompositor().compose(snapshot) { node -> visited += node.kind }

        assertEquals(
            listOf(
                CanvasSceneLayerKind.PageBackground,
                CanvasSceneLayerKind.Image,
                CanvasSceneLayerKind.Math,
                CanvasSceneLayerKind.InkHistory,
            ),
            visited,
        )
    }

    private fun input(
        drawingData: DrawingData = DrawingData(),
        branchId: String = "main",
        transform: CanvasViewportTransform = CanvasViewportTransform(1f, 0f, 0f),
        interacting: Boolean = false,
        imageObjects: List<ImageObjectData> = emptyList(),
        mathWidgets: List<MathWidget> = emptyList(),
        sceneContentRevision: Long = 0L,
    ): CanvasSceneInput {
        return CanvasSceneInput(
            noteId = 7L,
            branchId = branchId,
            drawingData = drawingData,
            sceneContentRevision = sceneContentRevision,
            layoutRevision = 0L,
            canvasConfig = CanvasConfig(),
            canvasDimensions = null,
            pageLayout = null,
            pageGapPx = 0f,
            pageContents = emptyList(),
            imageObjects = imageObjects,
            mathWidgets = mathWidgets,
            noteContentFileStore = null,
            viewportTransform = transform,
            viewportRect = RectF(0f, 0f, 100f, 100f),
            isInteracting = interacting,
        )
    }

    private fun image(id: Long): ImageObjectData {
        return ImageObjectData(
            id = id,
            pageIndex = 0,
            sourcePath = "images/$id.png",
            xOnPage = 0f,
            yOnPage = 0f,
            width = 20f,
            height = 20f,
        )
    }
}
