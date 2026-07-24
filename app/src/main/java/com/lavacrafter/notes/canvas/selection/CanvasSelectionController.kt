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

import android.graphics.Matrix
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.HistoryCanvasView
import com.lavacrafter.notes.SelectionBounds
import com.lavacrafter.notes.SelectionHandle
import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.SelectionMode
import com.lavacrafter.notes.SelectionOverlayView
import com.lavacrafter.notes.StrokeSelectionState
import com.lavacrafter.notes.imageObjectSelectionBounds
import com.lavacrafter.notes.selectionMenuAnchorForBounds
import com.lavacrafter.notes.data.HistoryAction
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.canvas.page.resolveStrokePageIndex
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.transformStroke

internal class CanvasSelectionController(
    private val selectionController: SelectionController,
    private val strokeSelectionState: StrokeSelectionState,
    private val historyCanvasViewProvider: () -> HistoryCanvasView?,
    private val historyRedrawScheduler: HistoryRedrawScheduler,
    private val selectionOverlayViewProvider: () -> SelectionOverlayView?,
    private val selectedImageObjectIdSetter: (Long?) -> Unit,
    private val imageTransformStartObjectSetter: (ImageObjectData?) -> Unit,
    private val selectionMenuVisibleSetter: (Boolean) -> Unit,
    private val selectionMenuAnchorSetter: (Offset?) -> Unit,
    private val activeLassoPageIndexSetter: (Int?) -> Unit,
    private val activeLassoPageIndexProvider: () -> Int?,
    private val currentPageLayoutProvider: () -> PageLayout?,
    private val viewportTransformProvider: () -> CanvasViewportTransform,
    private val selectedToolTypeProvider: () -> ToolType,
    private val selectionSessionController: SelectionSessionController,
    private val strokeIntersectsLasso: (Stroke, List<Offset>) -> Boolean,
    private val selectionBoundsFromStrokeDataProvider: (List<StrokeData>) -> SelectionBounds?,
    private val selectionBoundsFromStrokesProvider: (List<Stroke>) -> SelectionBounds?,
    private val selectedStrokesProvider: () -> List<Stroke>,
    private val imageSelectionController: ImageSelectionController,
    private val historyController: CanvasHistoryController,
    private val persistImageObjects: () -> Unit,
    private val persistSelectionMutation: (List<Int>, List<Stroke>) -> Unit,
) {
    private var refreshSelectionOverlay: (Boolean, Boolean) -> Unit = { _, _ -> }

    private fun setHistoryHiddenStrokeIds(hiddenStrokeIds: Set<Int>) {
        val historyCanvasView = historyCanvasViewProvider() ?: return
        if (historyCanvasView.hiddenStrokeIds == hiddenStrokeIds) {
            return
        }
        historyCanvasView.hiddenStrokeIds = hiddenStrokeIds
        historyRedrawScheduler.requestRedraw("selection-hidden-strokes")
    }

    fun setRefreshSelectionOverlay(value: (Boolean, Boolean) -> Unit) {
        refreshSelectionOverlay = value
    }

    fun selectedStrokesSnapshot(): List<Stroke> {
        return selectedStrokesProvider()
    }

    fun clearSelectionUi() {
        selectionController.clearSelection()
        strokeSelectionState.clearSelectedStrokes()
        selectedImageObjectIdSetter(null)
        imageTransformStartObjectSetter(null)
        selectionMenuVisibleSetter(false)
        selectionMenuAnchorSetter(null)
        setHistoryHiddenStrokeIds(emptySet())
        selectionOverlayViewProvider()?.clearSelection()
        activeLassoPageIndexSetter(null)
        refreshSelectionOverlay(false, selectedToolTypeProvider() == ToolType.LASSO)
    }

    fun clearActiveLassoPageIndex() {
        activeLassoPageIndexSetter(null)
    }

    fun keepSelectionVisible() {
        selectionMenuVisibleSetter(false)
        selectionMenuAnchorSetter(null)
        refreshSelectionOverlay(
            selectionController.mode == SelectionMode.TRANSFORMING,
            selectedToolTypeProvider() == ToolType.LASSO
        )
    }

    fun openSelectionMenu() {
        val anchor = selectionMenuAnchorForBounds(
            selectionController.selectionBounds,
            selectionController.transform,
            viewportTransformProvider()
        )
        selectionMenuAnchorSetter(anchor)
        selectionMenuVisibleSetter(anchor != null)
    }

    fun selectImageObject(imageObject: ImageObjectData, showMenu: Boolean = false) {
        val bounds = imageObjectSelectionBounds(imageObject, currentPageLayoutProvider()) ?: return
        strokeSelectionState.clearSelectedStrokes()
        selectedImageObjectIdSetter(imageObject.id)
        imageTransformStartObjectSetter(null)
        selectionController.setSelection(bounds)
        setHistoryHiddenStrokeIds(emptySet())
        refreshSelectionOverlay(false, selectedToolTypeProvider() == ToolType.LASSO)
        if (showMenu) {
            val anchor = selectionMenuAnchorForBounds(bounds, selectionController.transform, viewportTransformProvider())
            selectionMenuAnchorSetter(anchor)
            selectionMenuVisibleSetter(anchor != null)
        }
    }

    fun rebuildSelectionFromCurrentStrokes(
        selectedStrokesSnapshot: () -> List<Stroke>,
        selectionBoundsFromStrokes: (List<Stroke>) -> SelectionBounds?,
        showMenu: Boolean = false,
    ) {
        val selectedIds = strokeSelectionState.selectedStrokeIds.toList()
        if (selectedIds.isEmpty()) {
            clearSelectionUi()
            return
        }

        val selectedStrokes = selectedStrokesSnapshot()
        val bounds = selectionBoundsFromStrokes(selectedStrokes)
        if (selectedStrokes.isEmpty() || bounds == null) {
            clearSelectionUi()
            return
        }

        strokeSelectionState.setSelectedStrokeIds(selectedIds)
        selectionController.setSelection(bounds)
        setHistoryHiddenStrokeIds(if (selectionController.mode == SelectionMode.TRANSFORMING) selectedIds.toSet() else emptySet())
        refreshSelectionOverlay(selectionController.mode == SelectionMode.TRANSFORMING, selectedToolTypeProvider() == ToolType.LASSO)

        if (showMenu) {
            val anchor = selectionMenuAnchorForBounds(bounds, selectionController.transform, viewportTransformProvider())
            selectionMenuAnchorSetter(anchor)
            selectionMenuVisibleSetter(true)
        }
    }

    fun pasteSelectionAt(
        anchorDocument: Offset,
        targetPageIndex: Int,
        targetPageId: Long,
        targetPageRect: RectF,
        selectionBoundsFromStrokeData: (List<StrokeData>) -> SelectionBounds?,
        selectionBoundsFromStrokes: (List<Stroke>) -> SelectionBounds?,
        buildStrokeFromData: (StrokeData, Float, Float) -> Stroke?,
    ): Boolean {
        clearSelectionUi()
        val pastedSelection = selectionSessionController.pasteSelectionAt(
            anchorDocument = anchorDocument,
            targetPageIndex = targetPageIndex,
            targetPageId = targetPageId,
            targetPageRect = targetPageRect,
            selectionBoundsFromStrokeData = selectionBoundsFromStrokeData,
            selectionBoundsFromStrokes = selectionBoundsFromStrokes,
            buildStrokeFromData = buildStrokeFromData,
        ) ?: return false
        pastedSelection.pastedImageObject?.let { pastedImage ->
            selectedImageObjectIdSetter(pastedImage.id)
            persistImageObjects()
            historyRedrawScheduler.requestRedraw("selection-mutated")
            refreshSelectionOverlay(false, selectedToolTypeProvider() == ToolType.LASSO)
            openSelectionMenu()
            return true
        }
        persistSelectionMutation(emptyList(), pastedSelection.pastedStrokes)
        setHistoryHiddenStrokeIds(emptySet())
        historyRedrawScheduler.requestRedraw(
            reason = "selection-mutated",
            invalidationScope = HistoryInvalidationScope.strokesAdded(pastedSelection.pastedStrokes),
        )
        refreshSelectionOverlay(false, selectedToolTypeProvider() == ToolType.LASSO)
        openSelectionMenu()
        return true
    }

    fun beginNewLasso(pointerCanvas: Offset, pageIndex: Int) {
        clearSelectionUi()
        activeLassoPageIndexSetter(pageIndex)
        selectionSessionController.beginNewLasso(pointerCanvas)
        refreshSelectionOverlay(false, true)
    }

    fun appendLassoPoint(pointerCanvas: Offset): Boolean {
        val appended = selectionSessionController.appendLassoPoint(pointerCanvas)
        if (appended) {
            refreshSelectionOverlay(false, true)
        }
        return appended
    }

    fun finalizeLassoSelection(): FinalizedLassoSelection? {
        val lassoPageIndex = activeLassoPageIndexProvider()
        activeLassoPageIndexSetter(null)
        val finalizedSelection = selectionSessionController.finalizeLassoSelection(
            activeLassoPageIndex = lassoPageIndex,
            strokeIntersectsLasso = strokeIntersectsLasso,
            selectionBoundsFromStrokes = selectionBoundsFromStrokesProvider,
        ) ?: return null
        setHistoryHiddenStrokeIds(emptySet())
        refreshSelectionOverlay(false, true)
        openSelectionMenu()
        return finalizedSelection
    }

    fun beginSelectionMoveOrTransform(
        handle: SelectionHandle,
        pointerCanvas: Offset,
        selectedImageObjectId: Long?,
        selectedImageObjectProvider: () -> ImageObjectData?,
        isImageTransformHandle: (SelectionHandle) -> Boolean,
        imageTransformStartObjectSetter: (ImageObjectData?) -> Unit,
    ) {
        selectionMenuVisibleSetter(false)
        selectionMenuAnchorSetter(null)
        activeLassoPageIndexSetter(null)
        if (selectedImageObjectId != null && !isImageTransformHandle(handle)) {
            return
        }
        imageTransformStartObjectSetter(selectedImageObjectProvider())
        selectionController.beginTransform(handle, pointerCanvas)
        setHistoryHiddenStrokeIds(if (selectedImageObjectId == null) strokeSelectionState.selectedStrokeIds.toSet() else emptySet())
        refreshSelectionOverlay(true, selectedToolTypeProvider() == ToolType.LASSO)
    }

    fun copySelection(selectedImageObjectId: Long?, toStrokeData: (Stroke) -> StrokeData): Boolean {
        val selectedImageObject = imageSelectionController.selectedImageObject(selectedImageObjectId)
        val copied = selectionSessionController.copySelection(selectedImageObject, toStrokeData)
        if (!copied) {
            return false
        }
        selectionMenuVisibleSetter(false)
        return true
    }

    fun cancelSelectionTransform(
        selectedImageObjectId: Long?,
        startImage: ImageObjectData?,
        replaceImageObject: (ImageObjectData) -> Unit,
        imageTransformStartObjectSetter: (ImageObjectData?) -> Unit,
    ) {
        if (startImage != null && selectedImageObjectId != null) {
            replaceImageObject(startImage)
            historyRedrawScheduler.requestRedraw("selection-mutated")
        }
        imageTransformStartObjectSetter(null)
        selectionSessionController.cancelSelectionTransform()
        setHistoryHiddenStrokeIds(emptySet())
        activeLassoPageIndexSetter(null)
        selectionMenuVisibleSetter(false)
        selectionMenuAnchorSetter(
            selectionMenuAnchorForBounds(
                selectionController.selectionBounds,
                selectionController.transform,
                viewportTransformProvider(),
            )
        )
        refreshSelectionOverlay(false, selectedToolTypeProvider() == ToolType.LASSO)
    }

    fun deleteSelection(selectedImageObjectId: Long?, keepClipboard: Boolean = false): Boolean {
        if (selectedImageObjectId != null) {
            val removedImage = imageSelectionController.removeSelectedImage(selectedImageObjectId) ?: return false
            synchronized(historyController) {
                historyController.addUndoAction(HistoryAction.RemoveImageObjects(listOf(removedImage)))
                historyController.clearRedo()
            }
            persistImageObjects()
            selectedImageObjectIdSetter(null)
            imageTransformStartObjectSetter(null)
            selectionController.clearSelection()
            historyRedrawScheduler.requestRedraw("selection-mutated")
            selectionMenuVisibleSetter(false)
            selectionMenuAnchorSetter(null)
            selectionOverlayViewProvider()?.clearSelection()
            return true
        }
        val deletedSelection = selectionSessionController.deleteSelectedStrokes(keepClipboard) ?: return false
        persistSelectionMutation(deletedSelection.removedStrokes.map { it.id }, emptyList())
        selectionController.clearSelection()
        setHistoryHiddenStrokeIds(emptySet())
        historyRedrawScheduler.requestRedraw(
            reason = "selection-mutated",
            invalidationScope = HistoryInvalidationScope.strokesRemoved(deletedSelection.removedStrokes),
        )
        selectionMenuVisibleSetter(false)
        selectionMenuAnchorSetter(null)
        selectionOverlayViewProvider()?.clearSelection()
        return true
    }

    fun commitSelectionTransform(
        selectedImageObjectId: Long?,
        currentBounds: SelectionBounds,
        imageTransformStartObject: ImageObjectData?,
        selectedImageObjectProvider: () -> ImageObjectData?,
        replaceImageObject: (ImageObjectData) -> Unit,
        currentPageLayoutProvider: () -> PageLayout?,
        transformStroke: (Stroke, Matrix) -> Stroke?,
        imageTransformStartObjectSetter: (ImageObjectData?) -> Unit,
    ) {
        if (selectedImageObjectId != null) {
            val before = imageTransformStartObject
            val after = selectedImageObjectProvider()
            if (before != null && after != null && before != after) {
                synchronized(historyController) {
                    historyController.addUndoAction(HistoryAction.ReplaceImageObject(before, after))
                    historyController.clearRedo()
                }
                persistImageObjects()
            }
            imageTransformStartObjectSetter(null)
            selectionController.finishTransform()
            selectionController.setSelection(after?.let { imageObjectSelectionBounds(it, currentPageLayoutProvider()) } ?: currentBounds)
            historyRedrawScheduler.requestRedraw("selection-mutated")
            activeLassoPageIndexSetter(null)
            refreshSelectionOverlay(false, selectedToolTypeProvider() == ToolType.LASSO)
            return
        }

        val transformResult = selectionSessionController.commitStrokeTransform(
            transformStroke = { stroke, transform ->
                val matrix = Matrix().apply {
                    val selectionMatrix = com.lavacrafter.notes.buildSelectionMatrix(currentBounds, transform)
                    set(selectionMatrix)
                }
                val transformedStroke = transformStroke(stroke, matrix) ?: return@commitStrokeTransform null
                val pageLayout = currentPageLayoutProvider()
                val targetPageIndex = resolveStrokePageIndex(
                    pageLayout = pageLayout,
                    stroke = transformedStroke,
                    fallbackPageIndex = transformedStroke.pageIndex,
                )
                transformedStroke.copy(
                    pageIndex = targetPageIndex,
                    pageId = pageLayout?.pageIdForIndex(targetPageIndex) ?: transformedStroke.pageId,
                )
            },
            selectionBoundsFromStrokes = selectionBoundsFromStrokesProvider,
        )
        if (transformResult == null) {
            selectionSessionController.cancelSelectionTransform()
            setHistoryHiddenStrokeIds(emptySet())
            activeLassoPageIndexSetter(null)
            refreshSelectionOverlay(false, selectedToolTypeProvider() == ToolType.LASSO)
            return
        }

        persistSelectionMutation(transformResult.removedIds, transformResult.transformedStrokes)
        setHistoryHiddenStrokeIds(emptySet())
        historyRedrawScheduler.requestRedraw(
            reason = "selection-mutated",
            invalidationScope = HistoryInvalidationScope.strokesReplaced(
                removed = transformResult.removedStrokes,
                added = transformResult.transformedStrokes,
            ),
        )
        selectionMenuVisibleSetter(false)
        selectionMenuAnchorSetter(null)
        activeLassoPageIndexSetter(null)
        refreshSelectionOverlay(false, selectedToolTypeProvider() == ToolType.LASSO)
    }
}
