// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.selection

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lavacrafter.notes.CanvasElementSelection
import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.StrokeSelectionState
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.CoalescingHistoryRedrawScheduler
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ImageCropCompositionTest {
    @get:Rule val composeRule = createComposeRule()

    @Test fun viewportRecompositionRetainsDraftEvenWhenSelectionControllersAreRecreated() {
        val drawing = DrawingData()
        val images = mutableListOf(ImageObjectData(1L, 0, 10L, "a.png", 100f, 200f, 400f, 200f, 400, 200))
        val frame = SelectionController()
        val selection = StrokeSelectionState().apply { setElementSelection(CanvasElementSelection(imageObjectIds = setOf(1L))) }
        val history = CanvasHistoryController(drawing, images)
        val selectionSession = SelectionSessionController(drawing, images, selectionController = frame, strokeSelectionState = selection, historyController = history)
        val imageSelection = ImageSelectionController(images)
        val scheduler = CoalescingHistoryRedrawScheduler(onScheduledRedraw = { _: String -> })
        val viewport = mutableStateOf(CanvasViewportTransform(1f, 0f, 0f))
        lateinit var controller: CanvasSelectionController
        composeRule.setContent {
            val currentViewport = viewport.value
            controller = rememberCanvasSelectionSession(
                noteId = 7L, selectionController = frame, strokeSelectionState = selection,
                historyCanvasViewProvider = { null }, selectionOverlayViewProvider = { null }, documentContentViewProvider = { null },
                selectedImageObjectIdSetter = {}, imageTransformStartObjectSetter = {}, selectionMenuVisibleSetter = {},
                selectionMenuVisibleProvider = { true }, selectionMenuAnchorSetter = {}, activeLassoPageIndexSetter = {}, activeLassoPageIndexProvider = { 0 },
                currentPageLayoutProvider = { null }, viewportTransformProvider = { currentViewport }, selectedToolTypeProvider = { ToolType.LASSO },
                selectionSessionController = selectionSession, strokeIntersectsLasso = { _, _ -> false },
                selectionBoundsFromStrokeDataProvider = { null }, selectionBoundsFromStrokesProvider = { null }, selectedStrokesProvider = { emptyList() },
                imageSelectionController = imageSelection, historyController = history, persistImageObjects = {}, persistMathWidgets = {},
                removeMathWidgetById = { false }, updateMathWidgetById = { _, _ -> }, persistSelectionMutation = { _, _ -> },
                currentCanvasScaleProvider = { currentViewport.safeScale }, currentDocumentHeightProvider = { 1_000f }, canvasConfigProvider = { CanvasConfig() },
                imageObjectsProvider = { images }, mathWidgetsProvider = { emptyList() }, selectedImageObjectIdProvider = { 1L }, selectedImageObjectProvider = { images.single() },
                imageTransformStartObjectProvider = { null }, replaceImageObject = imageSelection::replaceImageObject,
                historyRedrawScheduler = scheduler, transformStroke = { stroke, _ -> stroke }, buildStrokeFromData = { _, _, _ -> null },
            ).uiController
        }
        composeRule.waitForIdle()
        val originalController = controller
        composeRule.runOnIdle {
            controller.beginImageCrop()
            controller.imageCropSession.beginDrag(Offset(100f, 300f), 5f)
            controller.imageCropSession.updateDrag(Offset(200f, 300f))
            controller.imageCropSession.endDrag()
        }
        val cropSession = controller.imageCropSession
        val draft = cropSession.draft
        composeRule.runOnIdle { viewport.value = CanvasViewportTransform(2f, -100f, -200f) }
        composeRule.waitForIdle()
        assertNotSame(originalController, controller)
        assertSame(cropSession, controller.imageCropSession)
        assertEquals(draft, controller.imageCropSession.draft)
        assertEquals(images.single(), draft!!.before)
    }

    @Test fun normalImageTransformSurvivesControllerRecreationAndKeepsOriginalHistory() = verifyNormalTransform(cancel = false)

    @Test fun cancellingImageTransformAfterControllerRecreationRestoresOriginalWithoutHistory() = verifyNormalTransform(cancel = true)

    private fun verifyNormalTransform(cancel: Boolean) {
        val drawing = DrawingData()
        val images = mutableListOf(ImageObjectData(1L, 0, 10L, "a.png", 100f, 200f, 400f, 200f, 400, 200))
        val frame = SelectionController()
        val selection = StrokeSelectionState().apply { setElementSelection(CanvasElementSelection(imageObjectIds = setOf(1L))) }
        val history = CanvasHistoryController(drawing, images)
        val selectionSession = SelectionSessionController(drawing, images, selectionController = frame, strokeSelectionState = selection, historyController = history)
        val imageSelection = ImageSelectionController(images)
        val scheduler = CoalescingHistoryRedrawScheduler(onScheduledRedraw = { _: String -> })
        val viewport = mutableStateOf(CanvasViewportTransform(1f, 0f, 0f))
        lateinit var controllers: CanvasSelectionSession
        composeRule.setContent {
            val currentViewport = viewport.value
            controllers = rememberCanvasSelectionSession(
                noteId = 7L, selectionController = frame, strokeSelectionState = selection,
                historyCanvasViewProvider = { null }, selectionOverlayViewProvider = { null }, documentContentViewProvider = { null },
                selectedImageObjectIdSetter = {}, imageTransformStartObjectSetter = {}, selectionMenuVisibleSetter = {},
                selectionMenuVisibleProvider = { true }, selectionMenuAnchorSetter = {}, activeLassoPageIndexSetter = {}, activeLassoPageIndexProvider = { 0 },
                currentPageLayoutProvider = { null }, viewportTransformProvider = { currentViewport }, selectedToolTypeProvider = { ToolType.LASSO },
                selectionSessionController = selectionSession, strokeIntersectsLasso = { _, _ -> false },
                selectionBoundsFromStrokeDataProvider = { null }, selectionBoundsFromStrokesProvider = { null }, selectedStrokesProvider = { emptyList() },
                imageSelectionController = imageSelection, historyController = history, persistImageObjects = {}, persistMathWidgets = {},
                removeMathWidgetById = { false }, updateMathWidgetById = { _, _ -> }, persistSelectionMutation = { _, _ -> },
                currentCanvasScaleProvider = { currentViewport.safeScale }, currentDocumentHeightProvider = { 1_000f }, canvasConfigProvider = { CanvasConfig() },
                imageObjectsProvider = { images }, mathWidgetsProvider = { emptyList() }, selectedImageObjectIdProvider = { 1L }, selectedImageObjectProvider = { images.single() },
                imageTransformStartObjectProvider = { null }, replaceImageObject = imageSelection::replaceImageObject,
                historyRedrawScheduler = scheduler, transformStroke = { stroke, _ -> stroke }, buildStrokeFromData = { _, _, _ -> null },
            )
        }
        composeRule.waitForIdle()
        val original = images.single()
        composeRule.runOnIdle {
            controllers.uiController.selectImageObject(original)
            controllers.overlayController.beginSelectionMoveOrTransform(com.lavacrafter.notes.SelectionHandle.RIGHT_CENTER, Offset(500f, 300f))
            controllers.overlayController.updateTransformingMove(Offset(540f, 300f)) { null }
        }
        assertEquals(440f, images.single().width, 0.01f)
        val previous = controllers.uiController
        composeRule.runOnIdle { viewport.value = CanvasViewportTransform(2f, -100f, -200f) }
        composeRule.waitForIdle()
        assertNotSame(previous, controllers.uiController)
        composeRule.runOnIdle {
            controllers.overlayController.updateTransformingMove(Offset(600f, 300f)) { null }
            if (cancel) controllers.overlayController.cancelSelectionTransform()
            else controllers.overlayController.commitSelectionTransform(requireNotNull(frame.selectionBounds)) { null }
        }
        if (cancel) {
            assertEquals(original, images.single())
            org.junit.Assert.assertNull(history.performUndo())
            return
        }
        assertEquals(500f, images.single().width, 0.01f)
        assertEquals(original.height, images.single().height, 0.01f)
        history.performUndo()
        assertEquals(original, images.single())
        history.performRedo()
        assertEquals(500f, images.single().width, 0.01f)
    }

}
