package com.lavacrafter.notes.canvas.history

import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.HistoryAction
import com.lavacrafter.notes.data.ImageObjectData
import org.junit.Assert.assertEquals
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

    private fun controller(
        drawing: DrawingData,
        images: MutableList<ImageObjectData>,
        history: CanvasHistoryState,
        coordinator: CanvasHistoryCoordinator,
    ) = CanvasHistoryController(
        drawingData = drawing,
        imageObjects = images,
        historyStateProvider = { history },
        currentBranchId = { "main" },
        coordinator = coordinator,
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
