package com.lavacrafter.notes.canvas.selection

/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.SelectionBounds
import com.lavacrafter.notes.SelectionOverlayView
import com.lavacrafter.notes.SelectionMenuAnchor
import com.lavacrafter.notes.StrokeSelectionState
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.canvas.scene.CanvasDocumentContentView

internal data class CanvasSelectionSession(
    val uiController: CanvasSelectionController,
    val overlayController: CanvasSelectionOverlayController,
)

@Composable
internal fun rememberCanvasSelectionSession(
    noteId: Long,
    selectionController: SelectionController,
    strokeSelectionState: StrokeSelectionState,
    historyCanvasViewProvider: () -> com.lavacrafter.notes.HistoryCanvasView?,
    selectionOverlayViewProvider: () -> SelectionOverlayView?,
    documentContentViewProvider: () -> CanvasDocumentContentView?,
    selectedImageObjectIdSetter: (Long?) -> Unit,
    imageTransformStartObjectSetter: (ImageObjectData?) -> Unit,
    selectionMenuVisibleSetter: (Boolean) -> Unit,
    selectionMenuVisibleProvider: () -> Boolean,
    selectionMenuAnchorSetter: (SelectionMenuAnchor?) -> Unit,
    activeLassoPageIndexSetter: (Int?) -> Unit,
    activeLassoPageIndexProvider: () -> Int?,
    currentPageLayoutProvider: () -> PageLayout?,
    viewportTransformProvider: () -> CanvasViewportTransform,
    selectedToolTypeProvider: () -> ToolType,
    selectionSessionController: SelectionSessionController,
    strokeIntersectsLasso: (Stroke, List<Offset>) -> Boolean,
    selectionBoundsFromStrokeDataProvider: (List<StrokeData>) -> SelectionBounds?,
    selectionBoundsFromStrokesProvider: (List<Stroke>) -> SelectionBounds?,
    selectedStrokesProvider: () -> List<Stroke>,
    imageSelectionController: ImageSelectionController,
    historyController: CanvasHistoryController,
    persistImageObjects: () -> Unit,
    persistMathWidgets: () -> Unit,
    removeMathWidgetById: (Long) -> Boolean,
    updateMathWidgetById: (Long, (MathWidget) -> MathWidget) -> Unit,
    persistSelectionMutation: (List<Int>, List<Stroke>) -> Unit,
    currentCanvasScaleProvider: () -> Float,
    currentDocumentHeightProvider: () -> Float?,
    canvasConfigProvider: () -> CanvasConfig,
    imageObjectsProvider: () -> List<ImageObjectData>,
    mathWidgetsProvider: () -> List<MathWidget>,
    selectedImageObjectIdProvider: () -> Long?,
    selectedImageObjectProvider: () -> ImageObjectData?,
    imageTransformStartObjectProvider: () -> ImageObjectData?,
    replaceImageObject: (ImageObjectData) -> Unit,
    historyRedrawScheduler: HistoryRedrawScheduler,
    transformStroke: (Stroke, android.graphics.Matrix) -> Stroke?,
    buildStrokeFromData: (StrokeData, Float, Float) -> Stroke?,
): CanvasSelectionSession {
    val imageCropSession = remember(noteId, selectionController) { ImageCropSession() }
    val gestureState = remember(noteId, selectionController) { CanvasSelectionGestureState() }
    val uiController = remember(
        noteId,
        imageCropSession,
        selectionController,
        strokeSelectionState,
        historyCanvasViewProvider,
        selectionOverlayViewProvider,
        documentContentViewProvider,
        selectedImageObjectIdSetter,
        imageTransformStartObjectSetter,
        selectionMenuVisibleSetter,
        selectionMenuVisibleProvider,
        selectionMenuAnchorSetter,
        activeLassoPageIndexSetter,
        activeLassoPageIndexProvider,
        currentPageLayoutProvider,
        viewportTransformProvider,
        selectedToolTypeProvider,
        selectionSessionController,
        strokeIntersectsLasso,
        selectionBoundsFromStrokeDataProvider,
        selectionBoundsFromStrokesProvider,
        selectedStrokesProvider,
        imageSelectionController,
        historyController,
        persistImageObjects,
        persistMathWidgets,
        removeMathWidgetById,
        replaceImageObject,
        updateMathWidgetById,
        persistSelectionMutation,
        historyRedrawScheduler,
        imageObjectsProvider,
        mathWidgetsProvider,
    ) {
        CanvasSelectionController(
            selectionController = selectionController,
            strokeSelectionState = strokeSelectionState,
            historyCanvasViewProvider = historyCanvasViewProvider,
            historyRedrawScheduler = historyRedrawScheduler,
            selectionOverlayViewProvider = selectionOverlayViewProvider,
            documentContentViewProvider = documentContentViewProvider,
            selectedImageObjectIdSetter = selectedImageObjectIdSetter,
            imageTransformStartObjectSetter = imageTransformStartObjectSetter,
            selectionMenuVisibleSetter = selectionMenuVisibleSetter,
            selectionMenuAnchorSetter = selectionMenuAnchorSetter,
            activeLassoPageIndexSetter = activeLassoPageIndexSetter,
            activeLassoPageIndexProvider = activeLassoPageIndexProvider,
            currentPageLayoutProvider = currentPageLayoutProvider,
            viewportTransformProvider = viewportTransformProvider,
            selectedToolTypeProvider = selectedToolTypeProvider,
            selectionSessionController = selectionSessionController,
            strokeIntersectsLasso = strokeIntersectsLasso,
            selectionBoundsFromStrokeDataProvider = selectionBoundsFromStrokeDataProvider,
            selectionBoundsFromStrokesProvider = selectionBoundsFromStrokesProvider,
            selectedStrokesProvider = selectedStrokesProvider,
            imageObjectsProvider = imageObjectsProvider,
            mathWidgetsProvider = mathWidgetsProvider,
            imageSelectionController = imageSelectionController,
            historyController = historyController,
            persistImageObjects = persistImageObjects,
            persistMathWidgets = persistMathWidgets,
            removeMathWidgetById = removeMathWidgetById,
            replaceImageObject = replaceImageObject,
            updateMathWidgetById = updateMathWidgetById,
            persistSelectionMutation = persistSelectionMutation,
            imageCropSession = imageCropSession,
            gestureState = gestureState,
        )
    }

    val overlayController = remember(
        noteId,
        selectionController,
        uiController,
        historyCanvasViewProvider,
        selectionOverlayViewProvider,
        selectedStrokesProvider,
        selectionMenuVisibleSetter,
        selectionMenuVisibleProvider,
        selectionMenuAnchorSetter,
        selectedToolTypeProvider,
        currentCanvasScaleProvider,
        viewportTransformProvider,
        currentPageLayoutProvider,
        currentDocumentHeightProvider,
        canvasConfigProvider,
        imageObjectsProvider,
        selectedImageObjectIdProvider,
        selectedImageObjectProvider,
        imageTransformStartObjectProvider,
        imageTransformStartObjectSetter,
        replaceImageObject,
        historyRedrawScheduler,
        transformStroke,
        buildStrokeFromData,
        selectionBoundsFromStrokeDataProvider,
        selectionBoundsFromStrokesProvider,
    ) {
        CanvasSelectionOverlayController(
            selectionController = selectionController,
            selectionUiController = uiController,
            historyCanvasViewProvider = historyCanvasViewProvider,
            historyRedrawScheduler = historyRedrawScheduler,
            selectionOverlayViewProvider = selectionOverlayViewProvider,
            selectedStrokesProvider = selectedStrokesProvider,
            selectionMenuVisibleProvider = selectionMenuVisibleProvider,
            selectionMenuAnchorSetter = selectionMenuAnchorSetter,
            selectedToolTypeProvider = selectedToolTypeProvider,
            currentCanvasScaleProvider = currentCanvasScaleProvider,
            viewportTransformProvider = viewportTransformProvider,
            currentPageLayoutProvider = currentPageLayoutProvider,
            currentDocumentHeightProvider = currentDocumentHeightProvider,
            canvasConfigProvider = canvasConfigProvider,
            imageObjectsProvider = imageObjectsProvider,
            selectedImageObjectIdProvider = selectedImageObjectIdProvider,
            selectedImageObjectProvider = selectedImageObjectProvider,
            imageTransformStartObjectProvider = imageTransformStartObjectProvider,
            imageTransformStartObjectSetter = imageTransformStartObjectSetter,
            replaceImageObject = replaceImageObject,
            transformStroke = transformStroke,
            buildStrokeFromData = buildStrokeFromData,
            selectionBoundsFromStrokeDataProvider = selectionBoundsFromStrokeDataProvider,
            selectionBoundsFromStrokesProvider = selectionBoundsFromStrokesProvider,
            selectionSessionController = selectionSessionController,
            gestureState = gestureState,
            functionGeometryProvider = { documentContentViewProvider()?.preparedFunctions },
        )
    }

    DisposableEffect(overlayController, uiController) {
        uiController.setRefreshSelectionOverlay(overlayController::refreshSelectionOverlay)
        onDispose {
            uiController.setRefreshSelectionOverlay { _, _ -> }
        }
    }

    return remember(uiController, overlayController) {
        CanvasSelectionSession(
            uiController = uiController,
            overlayController = overlayController,
        )
    }
}
