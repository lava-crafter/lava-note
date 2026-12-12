// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.history

import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.HistoryAction
import com.lavacrafter.notes.data.ImageObjectData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasHistoryControllerTest {
    @Test fun `new operation only enters initiating pane undo and clears all branch redo`() {
        val drawing = DrawingData()
        val images = mutableListOf<ImageObjectData>()
        val coordinator = CanvasHistoryCoordinator()
        val paneA = coordinator.register("main", CanvasHistoryState())
        val paneB = coordinator.register("main", CanvasHistoryState())
        val oldAction = HistoryAction.AddImageObject(image(1))
        paneA.redoStack += oldAction
        paneB.redoStack += oldAction
        val controllerA = controller(drawing, images, paneA, coordinator)

        controllerA.addUndoAction(HistoryAction.AddImageObject(image(2)))

        assertEquals(1, paneA.undoStack.size)
        assertTrue(paneB.undoStack.isEmpty())
        assertTrue(paneA.redoStack.isEmpty())
        assertTrue(paneB.redoStack.isEmpty())
    }

    @Test fun `new operation skips initiating runtime and notifies sibling pane`() {
        val drawing = DrawingData()
        val images = mutableListOf<ImageObjectData>()
        val coordinator = CanvasHistoryCoordinator()
        val history = coordinator.register("main", CanvasHistoryState())
        val runtimeA = Any()
        val runtimeB = Any()
        var paneARedraws = 0
        var paneBRedraws = 0
        var otherBranchRedraws = 0
        coordinator.registerRuntime("main", runtimeA) { paneARedraws += 1 }
        coordinator.registerRuntime("main", runtimeB) { paneBRedraws += 1 }
        coordinator.registerRuntime("other", Any()) { otherBranchRedraws += 1 }
        val controllerA = controller(
            drawing = drawing,
            images = images,
            history = history,
            coordinator = coordinator,
            sourceRuntimeId = runtimeA,
        )

        controllerA.addUndoAction(HistoryAction.AddImageObject(image(1)))

        assertEquals(0, paneARedraws)
        assertEquals(1, paneBRedraws)
        assertEquals(0, otherBranchRedraws)
    }

    @Test fun `undo and redo skip initiating runtime and notify sibling pane`() {
        val drawing = DrawingData()
        val images = mutableListOf(image(1))
        val coordinator = CanvasHistoryCoordinator()
        val history = coordinator.register("main", CanvasHistoryState())
        val runtimeA = Any()
        var paneARedraws = 0
        var paneBRedraws = 0
        coordinator.registerRuntime("main", runtimeA) { paneARedraws += 1 }
        coordinator.registerRuntime("main", Any()) { paneBRedraws += 1 }
        val controllerA = controller(
            drawing = drawing,
            images = images,
            history = history,
            coordinator = coordinator,
            sourceRuntimeId = runtimeA,
        )
        controllerA.addUndoAction(HistoryAction.AddImageObject(image(1)))
        paneBRedraws = 0

        controllerA.performUndo()

        assertEquals(0, paneARedraws)
        assertEquals(1, paneBRedraws)
        assertTrue(images.isEmpty())

        paneBRedraws = 0
        controllerA.performRedo()

        assertEquals(0, paneARedraws)
        assertEquals(1, paneBRedraws)
        assertEquals(listOf(1L), images.map { it.id })
    }

    @Test fun `notification without source still reaches every runtime`() {
        val coordinator = CanvasHistoryCoordinator()
        var paneARedraws = 0
        var paneBRedraws = 0
        coordinator.registerRuntime("main", Any()) { paneARedraws += 1 }
        coordinator.registerRuntime("main", Any()) { paneBRedraws += 1 }

        coordinator.notifyDocumentChanged("main")

        assertEquals(1, paneARedraws)
        assertEquals(1, paneBRedraws)
    }

    @Test fun `pane cannot undo another pane operation`() {
        val drawing = DrawingData()
        val images = mutableListOf(image(1))
        val coordinator = CanvasHistoryCoordinator()
        val paneA = coordinator.register("main", CanvasHistoryState())
        val paneB = coordinator.register("main", CanvasHistoryState())
        controller(drawing, images, paneA, coordinator).addUndoAction(HistoryAction.AddImageObject(image(1)))

        assertNull(controller(drawing, images, paneB, coordinator).performUndo())
        assertEquals(listOf(1L), images.map { it.id })
    }

    @Test fun `stale undo items are removed and next valid item executes`() {
        val drawing = DrawingData()
        val images = mutableListOf(image(1))
        val coordinator = CanvasHistoryCoordinator()
        val history = coordinator.register("main", CanvasHistoryState())
        history.undoStack += HistoryAction.AddImageObject(image(1))
        history.undoStack += HistoryAction.AddImageObject(image(404))

        controller(drawing, images, history, coordinator).performUndo()

        assertTrue(images.isEmpty())
        assertTrue(history.undoStack.isEmpty())
        assertEquals(1, history.redoStack.size)
    }

    @Test fun `branch histories remain independent`() {
        val drawing = DrawingData()
        val images = mutableListOf<ImageObjectData>()
        val coordinator = CanvasHistoryCoordinator()
        val histories = mapOf(
            "main" to coordinator.register("main", CanvasHistoryState()),
            "other" to coordinator.register("other", CanvasHistoryState()),
        )
        var branch = "main"
        val controller = CanvasHistoryController(
            drawingData = drawing,
            imageObjects = images,
            historyStateProvider = { histories.getValue(branch) },
            currentBranchId = { branch },
            coordinator = coordinator,
        )
        controller.addUndoAction(HistoryAction.AddImageObject(image(1)))
        branch = "other"
        controller.addUndoAction(HistoryAction.AddImageObject(image(2)))
        branch = "main"

        assertEquals(1L, (histories.getValue("main").undoStack.single() as HistoryAction.AddImageObject).imageObject.id)
        assertEquals(2L, (histories.getValue("other").undoStack.single() as HistoryAction.AddImageObject).imageObject.id)
    }

    @Test fun `composite image transform undoes and redoes as one step`() {
        val drawing = DrawingData()
        val before = listOf(image(1), image(2))
        val after = before.map { it.copy(xOnPage = it.xOnPage + 30f, rotationDegrees = 25f) }
        val images = after.toMutableList()
        val history = CanvasHistoryState()
        val coordinator = CanvasHistoryCoordinator()
        val controller = controller(drawing, images, history, coordinator)
        controller.addUndoAction(
            HistoryAction.Composite(listOf(HistoryAction.ReplaceImageObjects(before, after)))
        )

        assertTrue(controller.performUndo()?.imageObjectsChanged == true)
        assertEquals(before, images)
        assertTrue(controller.performRedo()?.imageObjectsChanged == true)
        assertEquals(after, images)
    }

    @Test fun `availability follows new operations, undo and redo`() {
        val drawing = DrawingData()
        val images = mutableListOf<ImageObjectData>()
        val coordinator = CanvasHistoryCoordinator()
        val history = coordinator.register("main", CanvasHistoryState())
        val controller = controller(drawing, images, history, coordinator)

        assertEquals(HistoryAvailability.None, controller.availability())

        images += image(1)
        controller.addUndoAction(HistoryAction.AddImageObject(image(1)))
        assertEquals(HistoryAvailability(canUndo = true, canRedo = false), controller.availability())

        controller.performUndo()
        assertEquals(HistoryAvailability(canUndo = false, canRedo = true), controller.availability())

        controller.performRedo()
        assertEquals(HistoryAvailability(canUndo = true, canRedo = false), controller.availability())

        controller.performUndo()
        images += image(2)
        controller.addUndoAction(HistoryAction.AddImageObject(image(2)))
        assertEquals(HistoryAvailability(canUndo = true, canRedo = false), controller.availability())
    }

    @Test fun `availability skips stale entries the way undo does`() {
        val drawing = DrawingData()
        val images = mutableListOf(image(1))
        val coordinator = CanvasHistoryCoordinator()
        val history = coordinator.register("main", CanvasHistoryState())
        val controller = controller(drawing, images, history, coordinator)
        history.undoStack += HistoryAction.AddImageObject(image(1))
        history.undoStack += HistoryAction.AddImageObject(image(404))

        assertTrue(controller.availability().canUndo)

        images.clear()
        assertFalse(controller.availability().canUndo)
        assertNull(controller.performUndo())
    }

    @Test fun `every history change advances the revision`() {
        val drawing = DrawingData()
        val images = mutableListOf(image(1), image(2))
        val coordinator = CanvasHistoryCoordinator()
        val history = coordinator.register("main", CanvasHistoryState())
        val controller = controller(drawing, images, history, coordinator)
        fun advances(change: () -> Unit) {
            val before = controller.revision.value
            change()
            assertNotEquals(before, controller.revision.value)
        }

        advances { controller.addUndoAction(HistoryAction.AddImageObject(image(1))) }
        advances { controller.performUndo() }
        advances { controller.performRedo() }
        controller.performUndo()
        advances { controller.clearRedo() }
        advances { controller.addUndoAction(HistoryAction.AddImageObject(image(2))) }
        advances { controller.clearHistory() }
        controller.addUndoAction(HistoryAction.AddImageObject(image(2)))
        advances { coordinator.clearBranch("main") }
        advances { coordinator.notifyDocumentChanged("main", sourceRuntimeId = Any()) }
    }

    @Test fun `undo and redo that find only stale entries advance the revision`() {
        val drawing = DrawingData()
        val images = mutableListOf<ImageObjectData>()
        val coordinator = CanvasHistoryCoordinator()
        val history = coordinator.register("main", CanvasHistoryState())
        val controller = controller(drawing, images, history, coordinator)
        // Undo needs image 1 present, redo needs image 2 present: neither is.
        history.undoStack += HistoryAction.AddImageObject(image(1))
        history.redoStack += HistoryAction.ReplaceImageObject(before = image(2), after = image(3))

        val beforeUndo = controller.revision.value
        assertNull(controller.performUndo())
        assertNotEquals(beforeUndo, controller.revision.value)
        assertTrue(history.undoStack.isEmpty())

        val beforeRedo = controller.revision.value
        assertNull(controller.performRedo())
        assertNotEquals(beforeRedo, controller.revision.value)
        assertTrue(history.redoStack.isEmpty())

        val beforeEmpty = controller.revision.value
        assertNull(controller.performUndo())
        assertEquals(beforeEmpty, controller.revision.value)
    }

    @Test fun `a change in another pane advances the revision this pane watches`() {
        val drawing = DrawingData()
        val images = mutableListOf(image(1))
        val coordinator = CanvasHistoryCoordinator()
        val paneA = controller(drawing, images, coordinator.register("main", CanvasHistoryState()), coordinator, Any())
        val paneB = controller(drawing, images, coordinator.register("main", CanvasHistoryState()), coordinator, Any())
        val before = paneB.revision.value

        paneA.addUndoAction(HistoryAction.AddImageObject(image(1)))

        assertNotEquals(before, paneB.revision.value)
        assertFalse(paneB.availability().canUndo)
    }

    private fun controller(
        drawing: DrawingData,
        images: MutableList<ImageObjectData>,
        history: CanvasHistoryState,
        coordinator: CanvasHistoryCoordinator,
        sourceRuntimeId: Any? = null,
    ) = CanvasHistoryController(
        drawingData = drawing,
        imageObjects = images,
        historyStateProvider = { history },
        currentBranchId = { "main" },
        coordinator = coordinator,
        sourceRuntimeId = sourceRuntimeId,
    )

    private fun image(id: Long) = ImageObjectData(
        id = id,
        pageIndex = 0,
        sourcePath = "images/$id.png",
        xOnPage = 0f,
        yOnPage = 0f,
        width = 10f,
        height = 10f,
    )
}
