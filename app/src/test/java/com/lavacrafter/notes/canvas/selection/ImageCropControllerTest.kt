// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.selection

import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.CanvasElementSelection
import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.StrokeSelectionState
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.CanvasHistoryState
import com.lavacrafter.notes.canvas.history.CoalescingHistoryRedrawScheduler
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.HistoryAction
import com.lavacrafter.notes.data.ImageCropRect
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ImageCropControllerTest {
    @Test fun singleImageDeleteClearsClipboardUnlessCutKeepsIt() {
        for (keepClipboard in listOf(false, true)) {
            val fixture = Fixture()
            val image = fixture.images.single()
            fixture.selection.clipboardImageObject = image
            assertTrue(fixture.controller.deleteSelection(image.id, keepClipboard))
            assertEquals(if (keepClipboard) image else null, fixture.selection.clipboardImageObject)
        }
    }

    @Test fun completedCropIsOneHistoryStepAndDraftNeverMutatesOrPersistsDocument() {
        val fixture = Fixture()
        val original = fixture.images.single()
        assertTrue(fixture.controller.beginImageCrop())
        fixture.dragLeft()
        assertEquals(original, fixture.images.single())
        assertTrue(fixture.saves.isEmpty())
        assertTrue(fixture.historyState.undoStack.isEmpty())
        fixture.controller.finishImageCrop(commit = true)
        val cropped = fixture.images.single()
        assertEquals(ImageCropRect(left = 0.25f), cropped.crop)
        assertEquals(1, fixture.saves.size)
        assertEquals(1, fixture.historyState.undoStack.size)
        assertEquals(cropped.id, fixture.selectedImageId)
        fixture.history.performUndo()
        assertEquals(original, fixture.images.single())
        fixture.history.performRedo()
        assertEquals(cropped, fixture.images.single())
    }

    @Test fun cancelAndUnchangedCompletionKeepExistingRedoAndDoNotSave() {
        val fixture = Fixture()
        val original = fixture.images.single()
        val redo = HistoryAction.AddImageObject(original.copy(id = 2L))
        fixture.historyState.redoStack += redo
        fixture.controller.beginImageCrop()
        fixture.dragLeft()
        fixture.controller.finishImageCrop(commit = false)
        fixture.controller.beginImageCrop()
        fixture.controller.finishImageCrop(commit = true)
        assertEquals(listOf(original), fixture.images)
        assertEquals(listOf(redo), fixture.historyState.redoStack)
        assertTrue(fixture.historyState.undoStack.isEmpty())
        assertTrue(fixture.saves.isEmpty())
    }

    @Test fun cropRequiresOneImageAndRejectsMixedAndMultipleSelections() {
        val fixture = Fixture()
        listOf(
            CanvasElementSelection(imageObjectIds = setOf(1L, 2L)),
            CanvasElementSelection(imageObjectIds = setOf(1L), strokeIds = setOf(3)),
            CanvasElementSelection(imageObjectIds = setOf(1L), mathWidgetIds = setOf(4L)),
            CanvasElementSelection(),
        ).forEach {
            fixture.selection.setElementSelection(it)
            assertFalse(fixture.controller.beginImageCrop())
        }
    }

    @Test fun clearingSelectionDiscardsDraftAndPreventsLaterCommit() {
        val fixture = Fixture()
        fixture.controller.beginImageCrop()
        fixture.dragLeft()
        assertFalse(fixture.controller.deleteSelection(1L))
        assertFalse(fixture.controller.copySelection(1L) { error("not a stroke") })
        fixture.controller.clearSelectionUi()
        fixture.controller.finishImageCrop(commit = true)
        assertNull(fixture.controller.imageCropSession.draft)
        assertEquals(ImageCropRect(), fixture.images.single().crop)
        assertTrue(fixture.saves.isEmpty())
    }

    private class Fixture {
        val images = mutableListOf(ImageObjectData(1L, 0, 10L, "images/a.png", 100f, 200f, 400f, 200f, 400, 200))
        val selection = StrokeSelectionState().apply { setElementSelection(CanvasElementSelection(imageObjectIds = setOf(1L))) }
        val historyState = CanvasHistoryState()
        val drawing = DrawingData()
        val history = CanvasHistoryController(drawing, images, historyStateProvider = { historyState })
        val saves = mutableListOf<List<ImageObjectData>>()
        var selectedImageId: Long? = 1L
        private val frame = SelectionController()
        private val imageSelection = ImageSelectionController(images)
        val controller = CanvasSelectionController(
            selectionController = frame,
            strokeSelectionState = selection,
            historyCanvasViewProvider = { null },
            historyRedrawScheduler = CoalescingHistoryRedrawScheduler(onScheduledRedraw = { _: String -> }),
            selectionOverlayViewProvider = { null },
            documentContentViewProvider = { null },
            selectedImageObjectIdSetter = { selectedImageId = it },
            imageTransformStartObjectSetter = {},
            selectionMenuVisibleSetter = {},
            selectionMenuAnchorSetter = {},
            activeLassoPageIndexSetter = {},
            activeLassoPageIndexProvider = { null },
            currentPageLayoutProvider = { null },
            viewportTransformProvider = { CanvasViewportTransform(1f, 0f, 0f) },
            selectedToolTypeProvider = { ToolType.LASSO },
            selectionSessionController = SelectionSessionController(drawing, images, selectionController = frame, strokeSelectionState = selection, historyController = history),
            strokeIntersectsLasso = { _, _ -> false },
            selectionBoundsFromStrokeDataProvider = { null },
            selectionBoundsFromStrokesProvider = { null },
            selectedStrokesProvider = { emptyList() },
            imageObjectsProvider = { images },
            mathWidgetsProvider = { emptyList() },
            imageSelectionController = imageSelection,
            historyController = history,
            persistImageObjects = { saves += images.toList() },
            persistMathWidgets = {},
            removeMathWidgetById = { false },
            replaceImageObject = imageSelection::replaceImageObject,
            updateMathWidgetById = { _, _ -> },
            persistSelectionMutation = { _, _ -> },
            imageCropSession = ImageCropSession(),
        )
        fun dragLeft() {
            controller.imageCropSession.beginDrag(Offset(100f, 300f), 5f)
            controller.imageCropSession.updateDrag(Offset(200f, 300f))
            controller.imageCropSession.endDrag()
        }
    }
}
