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
import com.lavacrafter.notes.SelectionTransform
import com.lavacrafter.notes.SelectionMenuAnchor
import com.lavacrafter.notes.CanvasElementClipboardPayload
import com.lavacrafter.notes.SelectionOverlayView
import com.lavacrafter.notes.StrokeSelectionState
import com.lavacrafter.notes.imageObjectSelectionBounds
import com.lavacrafter.notes.imageObjectFrameBounds
import com.lavacrafter.notes.imageObjectDocumentPolygon
import com.lavacrafter.notes.lassoIntersectsPolygon
import com.lavacrafter.notes.mathWidgetDocumentPolygon
import com.lavacrafter.notes.mathWidgetFrameBounds
import com.lavacrafter.notes.mathWidgetSelectionBounds
import com.lavacrafter.notes.normalizeRotationDegrees
import com.lavacrafter.notes.selectionContentTransform
import com.lavacrafter.notes.selectionFrameAfterTransform
import com.lavacrafter.notes.selectionMenuAnchorForBounds
import com.lavacrafter.notes.data.HistoryAction
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.canvas.scene.CanvasDocumentContentView
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.matchesCanvasNotePage
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import com.lavacrafter.notes.transformStroke
import com.lavacrafter.notes.buildSelectionMatrix
import com.lavacrafter.notes.buildSelectionDeltaMatrix
import com.lavacrafter.notes.transformImageObject

internal class CanvasSelectionController(
    private val selectionController: SelectionController,
    private val strokeSelectionState: StrokeSelectionState,
    private val historyCanvasViewProvider: () -> HistoryCanvasView?,
    private val historyRedrawScheduler: HistoryRedrawScheduler,
    private val selectionOverlayViewProvider: () -> SelectionOverlayView?,
    private val documentContentViewProvider: () -> CanvasDocumentContentView?,
    private val selectedImageObjectIdSetter: (Long?) -> Unit,
    private val imageTransformStartObjectSetter: (ImageObjectData?) -> Unit,
    private val selectionMenuVisibleSetter: (Boolean) -> Unit,
    private val selectionMenuAnchorSetter: (SelectionMenuAnchor?) -> Unit,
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
    private val imageObjectsProvider: () -> List<ImageObjectData>,
    private val mathWidgetsProvider: () -> List<MathWidget>,
    private val imageSelectionController: ImageSelectionController,
    private val historyController: CanvasHistoryController,
    private val persistImageObjects: () -> Unit,
    private val persistMathWidgets: () -> Unit,
    private val removeMathWidgetById: (Long) -> Boolean,
    private val replaceImageObject: (ImageObjectData) -> Unit,
    private val updateMathWidgetById: (Long, (MathWidget) -> MathWidget) -> Unit,
    private val persistSelectionMutation: (List<Int>, List<Stroke>) -> Unit,
    val imageCropSession: ImageCropSession,
    private val gestureState: CanvasSelectionGestureState = CanvasSelectionGestureState(),
) {
    fun beginImageCrop(): Boolean {
        val elements = strokeSelectionState.elementSelection()
        if (selectedToolTypeProvider() != ToolType.LASSO || elements.size != 1) return false
        val id = elements.imageObjectIds.singleOrNull() ?: return false
        val image = imageObjectsProvider().firstOrNull { it.id == id } ?: return false
        imageCropSession.begin(image)
        openSelectionMenu()
        return true
    }

    fun finishImageCrop(commit: Boolean) {
        val draft = imageCropSession.finish() ?: return
        val current = imageObjectsProvider().firstOrNull { it.id == draft.before.id } ?: return
        val result = if (commit && current == draft.before) draft.result else current
        if (result != current) {
            replaceImageObject(result)
            historyController.addUndoAction(HistoryAction.ReplaceImageObjects(listOf(current), listOf(result)))
            historyController.clearRedo()
            persistImageObjects()
            historyRedrawScheduler.requestRedraw("image-cropped")
        }
        selectImageObject(result, showMenu = true)
    }
    private var refreshSelectionOverlay: (Boolean, Boolean) -> Unit = { _, _ -> }
    private var transformStartImages by gestureState::images
    private var transformStartMathWidgets by gestureState::mathWidgets

    fun mathTransformPreviewWidgets(): List<MathWidget> = transformStartMathWidgets

    private fun setHiddenTransformingMathWidgets(ids: Set<Long>) {
        documentContentViewProvider()?.hiddenMathWidgetIds = ids
    }

    private fun setHistoryHiddenStrokeIds(hiddenStrokeIds: Set<Int>) {
        val historyCanvasView = historyCanvasViewProvider() ?: return
        if (historyCanvasView.hiddenStrokeIds == hiddenStrokeIds) {
            return
        }
        historyCanvasView.hiddenStrokeIds = hiddenStrokeIds
        // The view already recorded the exact hidden-set change (#164); a default Full scope here would merge with it
        // and turn every hide/show of a lasso move into a destructive reload.
        historyRedrawScheduler.requestRedraw("selection-hidden-strokes", HistoryInvalidationScope.None)
    }

    /**
     * Records a stroke edit on the history view now, in the same main-thread step that changed the drawing data. Passing
     * it only to the coalesced redraw (16 ms later) leaves a window in which a history frame sees the new revision with
     * an undeclared journal: a full capture, DESTRUCTIVE, every HIGH tile evicted (#164; same contract as
     * [com.lavacrafter.notes.canvas.stroke.CanvasStrokeController]'s committed strokes).
     */
    private fun declareStrokeMutation(invalidationScope: HistoryInvalidationScope) {
        historyRedrawScheduler.recordInvalidation(invalidationScope)
    }

    fun setRefreshSelectionOverlay(value: (Boolean, Boolean) -> Unit) {
        refreshSelectionOverlay = value
    }

    fun selectedStrokesSnapshot(): List<Stroke> {
        return selectedStrokesProvider()
    }

    fun clearSelectionUi() {
        imageCropSession.cancel()
        selectionController.clearSelection()
        strokeSelectionState.clearElementSelection()
        selectedImageObjectIdSetter(null)
        imageTransformStartObjectSetter(null)
        selectionMenuVisibleSetter(false)
        selectionMenuAnchorSetter(null)
        setHistoryHiddenStrokeIds(emptySet())
        setHiddenTransformingMathWidgets(emptySet())
        transformStartImages = emptyList()
        transformStartMathWidgets = emptyList()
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
        val bounds = imageObjectFrameBounds(imageObject, currentPageLayoutProvider()) ?: return
        strokeSelectionState.setElementSelection(
            com.lavacrafter.notes.CanvasElementSelection(imageObjectIds = setOf(imageObject.id))
        )
        selectedImageObjectIdSetter(imageObject.id)
        imageTransformStartObjectSetter(null)
        selectionController.setSelection(
            bounds,
            SelectionTransform(rotationDegrees = imageObject.rotationDegrees),
        )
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
        sourcePageRectForIndex: (Int) -> RectF?,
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
            sourcePageRectForIndex = sourcePageRectForIndex,
            selectionBoundsFromStrokeData = selectionBoundsFromStrokeData,
            selectionBoundsFromStrokes = selectionBoundsFromStrokes,
            buildStrokeFromData = buildStrokeFromData,
        ) ?: return false
        pastedSelection.pastedImageObject?.let { pastedImage ->
            persistImageObjects()
            historyRedrawScheduler.requestRedraw("selection-mutated")
            selectImageObject(pastedImage, showMenu = true)
            return true
        }
        val pastedMathEmbed = pastedSelection.pastedMathWidgets.singleOrNull()
            ?.takeIf {
                pastedSelection.pastedStrokes.isEmpty() && pastedSelection.pastedImageObjects.isEmpty()
            }
        if (pastedMathEmbed != null) {
            persistMathWidgets()
            selectionController.setSelection(
                mathWidgetFrameBounds(pastedMathEmbed),
                SelectionTransform(rotationDegrees = pastedMathEmbed.rotationDegrees),
                edgeResizeEnabled = false,
            )
            historyRedrawScheduler.requestRedraw("selection-mutated")
            refreshSelectionOverlay(false, selectedToolTypeProvider() == ToolType.LASSO)
            openSelectionMenu()
            return true
        }
        if (pastedSelection.pastedImageObjects.isNotEmpty()) persistImageObjects()
        if (pastedSelection.pastedMathWidgets.isNotEmpty()) persistMathWidgets()
        persistSelectionMutation(emptyList(), pastedSelection.pastedStrokes)
        declareStrokeMutation(HistoryInvalidationScope.strokesAdded(pastedSelection.pastedStrokes))
        setHistoryHiddenStrokeIds(emptySet())
        historyRedrawScheduler.requestRedraw("selection-mutated", HistoryInvalidationScope.None)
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
            selectedImageIds = { pageIndex, lasso ->
                imageObjectsProvider().filter { image ->
                    image.pageIndex == pageIndex && lassoIntersectsPolygon(
                        lasso,
                        imageObjectDocumentPolygon(image, currentPageLayoutProvider()),
                    )
                }.map(ImageObjectData::id)
            },
            selectedMathWidgetIds = { pageIndex, lasso ->
                val layout = currentPageLayoutProvider()
                val pageId = layout?.pageIdForIndex(pageIndex)
                mathWidgetsProvider().filter { widget ->
                    val belongsToPage = if (pageId != null) {
                        widget.matchesCanvasNotePage(pageId, pageIndex)
                    } else {
                        widget.matchesCanvasNotePage(pageIndex)
                    }
                    belongsToPage && widget.isEmbedWidget() && lassoIntersectsPolygon(
                        lasso,
                        mathWidgetDocumentPolygon(widget),
                    )
                }.map(MathWidget::id)
            },
            additionalBounds = { imageIds, mathIds ->
                buildList {
                    imageObjectsProvider().filter { it.id in imageIds }.mapNotNullTo(this) {
                        imageObjectSelectionBounds(it, currentPageLayoutProvider())
                    }
                    mathWidgetsProvider().filter { it.id in mathIds }.forEach { widget ->
                        mathWidgetSelectionBounds(widget)?.let(::add)
                    }
                }
            },
        ) ?: return null
        val onlyImageId = finalizedSelection.elements.imageObjectIds.singleOrNull()
            ?.takeIf { finalizedSelection.elements.strokeIds.isEmpty() && finalizedSelection.elements.mathWidgetIds.isEmpty() }
        selectedImageObjectIdSetter(onlyImageId)
        onlyImageId?.let { imageId ->
            imageObjectsProvider().firstOrNull { it.id == imageId }?.let { image ->
                selectionController.setSelection(
                    imageObjectFrameBounds(image, currentPageLayoutProvider()),
                    SelectionTransform(rotationDegrees = image.rotationDegrees),
                )
            }
        }
        val onlyMathId = finalizedSelection.elements.mathWidgetIds.singleOrNull()
            ?.takeIf {
                finalizedSelection.elements.strokeIds.isEmpty() &&
                    finalizedSelection.elements.imageObjectIds.isEmpty()
            }
        onlyMathId?.let { mathId ->
            mathWidgetsProvider().firstOrNull { it.id == mathId }?.let { widget ->
                selectionController.setSelection(
                    mathWidgetFrameBounds(widget),
                    SelectionTransform(rotationDegrees = widget.rotationDegrees),
                    edgeResizeEnabled = false,
                )
            }
        }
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
        transformStartImages = imageObjectsProvider().filter { it.id in strokeSelectionState.selectedImageObjectIds }
        transformStartMathWidgets = mathWidgetsProvider().filter { it.id in strokeSelectionState.selectedMathWidgetIds }
        setHiddenTransformingMathWidgets(transformStartMathWidgets.mapTo(linkedSetOf(), MathWidget::id))
        selectionController.beginTransform(handle, pointerCanvas)
        setHistoryHiddenStrokeIds(if (selectedImageObjectId == null) strokeSelectionState.selectedStrokeIds.toSet() else emptySet())
        refreshSelectionOverlay(true, selectedToolTypeProvider() == ToolType.LASSO)
    }

    fun previewNonStrokeTransform(transform: SelectionTransform, startBounds: SelectionBounds) {
        transformStartImages.forEach { source ->
            replaceImageObject(transformImageObject(source, startBounds, transform, currentPageLayoutProvider()))
        }
        if (transformStartImages.isNotEmpty()) {
            historyRedrawScheduler.requestRedraw("selection-mutated")
        }
    }

    fun copySelection(selectedImageObjectId: Long?, toStrokeData: (Stroke) -> StrokeData): Boolean {
        if (imageCropSession.draft != null) return false
        val selectedImageObject = imageSelectionController.selectedImageObject(selectedImageObjectId)
        val elementSelection = strokeSelectionState.elementSelection()
        if (selectedImageObject == null && !elementSelection.isEmpty) {
            val copiedAt = System.currentTimeMillis()
            val layout = currentPageLayoutProvider()
            val images = imageObjectsProvider().filter { it.id in elementSelection.imageObjectIds }.map { image ->
                val pageTop = layout?.pageTop(image.pageIndex) ?: 0f
                val pageLeft = layout?.pageSpec(image.pageIndex)?.let { layout.pageLeft(it) } ?: 0f
                image.copy(xOnPage = pageLeft + image.xOnPage, yOnPage = pageTop + image.yOnPage)
            }
            strokeSelectionState.clipboardElements = CanvasElementClipboardPayload(
                strokes = selectedStrokesProvider().map(toStrokeData),
                images = images,
                mathWidgets = mathWidgetsProvider().filter { it.id in elementSelection.mathWidgetIds }.map { it.copy() },
                sourceBounds = selectionController.selectionBounds ?: return false,
                copiedAtMillis = copiedAt,
            )
            strokeSelectionState.clipboardStrokeData = emptyList()
            strokeSelectionState.clipboardImageObject = null
            strokeSelectionState.clipboardCopiedAtMillis = copiedAt
            return true
        }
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
        transformStartImages.forEach { this.replaceImageObject(it) }
        setHiddenTransformingMathWidgets(emptySet())
        transformStartImages = emptyList()
        transformStartMathWidgets = emptyList()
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
        if (imageCropSession.draft != null) return false
        val elements = strokeSelectionState.elementSelection()
        if (selectedImageObjectId == null &&
            (elements.imageObjectIds.isNotEmpty() || elements.mathWidgetIds.isNotEmpty())
        ) {
            if (!keepClipboard) selectionSessionController.clearClipboard()
            val removedImages = imageObjectsProvider().filter { it.id in elements.imageObjectIds }
            val removedStrokes = selectedStrokesProvider()
            val removedMath = mathWidgetsProvider().filter { it.id in elements.mathWidgetIds }
            imageObjectsProvider().let { imageObjects ->
                removedImages.forEach { removed ->
                    (imageObjects as? MutableList<ImageObjectData>)?.removeAll { it.id == removed.id }
                }
            }
            // The provider may expose a snapshot; remove through the shared selection image store as fallback.
            removedImages.forEach { removed ->
                imageSelectionController.removeSelectedImage(removed.id)
            }
            elements.mathWidgetIds.forEach { removeMathWidgetById(it) }
            if (removedStrokes.isNotEmpty()) {
                synchronized(historyController) {
                    historyController.removeStrokesById(removedStrokes)
                }
                persistSelectionMutation(removedStrokes.map(Stroke::id), emptyList())
            }
            if (removedImages.isNotEmpty()) {
                persistImageObjects()
            }
            val historyActions = buildList {
                if (removedStrokes.isNotEmpty()) add(HistoryAction.RemoveStrokes(removedStrokes))
                if (removedImages.isNotEmpty()) add(HistoryAction.RemoveImageObjects(removedImages))
                if (removedMath.isNotEmpty()) add(HistoryAction.RemoveMathWidgets(removedMath))
            }
            if (historyActions.isNotEmpty()) {
                historyController.addUndoAction(
                    if (historyActions.size == 1) historyActions.single() else HistoryAction.Composite(historyActions)
                )
            }
            if (elements.mathWidgetIds.isNotEmpty()) persistMathWidgets()
            clearSelectionUi()
            historyController.clearRedo()
            historyRedrawScheduler.requestRedraw("selection-mutated")
            return true
        }
        if (selectedImageObjectId != null) {
            val removedImage = imageSelectionController.removeSelectedImage(selectedImageObjectId) ?: return false
            if (!keepClipboard) selectionSessionController.clearClipboard()
            synchronized(historyController) {
                historyController.addUndoAction(HistoryAction.RemoveImageObjects(listOf(removedImage)))
                historyController.clearRedo()
            }
            persistImageObjects()
            selectedImageObjectIdSetter(null)
            strokeSelectionState.clearElementSelection()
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
        strokeSelectionState.clearElementSelection()
        declareStrokeMutation(HistoryInvalidationScope.strokesRemoved(deletedSelection.removedStrokes))
        setHistoryHiddenStrokeIds(emptySet())
        historyRedrawScheduler.requestRedraw("selection-mutated", HistoryInvalidationScope.None)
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
        val committedTransform = selectionController.transform
        val gestureStartTransform = selectionController.gestureStart?.transform ?: SelectionTransform()
        val contentTransform = selectionContentTransform(committedTransform, gestureStartTransform)
        val strokeContentMatrix = buildSelectionDeltaMatrix(
            currentBounds,
            gestureStartTransform,
            committedTransform,
        ) ?: Matrix()
        val beforeImages = transformStartImages
        val afterImages = imageObjectsProvider().filter { image -> beforeImages.any { it.id == image.id } }
        val beforeMath = transformStartMathWidgets
        beforeMath.forEach { source ->
            updateMathWidgetById(source.id) {
                transformMathWidgetForCanvasSelection(
                    source = source,
                    startBounds = currentBounds,
                    transform = contentTransform,
                    pageLayout = currentPageLayoutProvider(),
                )
            }
        }
        val afterMath = mathWidgetsProvider().filter { widget -> beforeMath.any { it.id == widget.id } }
        val transformResult = selectionSessionController.commitStrokeTransform(
            transformStroke = { stroke -> transformStroke(stroke, strokeContentMatrix) },
            selectionBoundsFromStrokes = selectionBoundsFromStrokesProvider,
            recordHistory = false,
        )
        if (transformResult == null && beforeImages.isEmpty() && beforeMath.isEmpty()) {
            selectionSessionController.cancelSelectionTransform()
            setHistoryHiddenStrokeIds(emptySet())
            activeLassoPageIndexSetter(null)
            refreshSelectionOverlay(false, selectedToolTypeProvider() == ToolType.LASSO)
            return
        }

        val actions = buildList {
            transformResult?.let { add(HistoryAction.ReplaceStrokes(it.removedStrokes, it.transformedStrokes)) }
            if (beforeImages != afterImages) add(HistoryAction.ReplaceImageObjects(beforeImages, afterImages))
            if (beforeMath != afterMath) add(HistoryAction.ReplaceMathWidgets(beforeMath, afterMath))
        }
        if (actions.isNotEmpty()) {
            historyController.addUndoAction(if (actions.size == 1) actions.single() else HistoryAction.Composite(actions))
            historyController.clearRedo()
        }
        transformResult?.let { persistSelectionMutation(it.removedIds, it.transformedStrokes) }
        if (beforeImages != afterImages) persistImageObjects()
        if (beforeMath != afterMath) persistMathWidgets()
        transformStartImages = emptyList()
        transformStartMathWidgets = emptyList()
        documentContentViewProvider()?.post {
            documentContentViewProvider()?.hiddenMathWidgetIds = emptySet()
        }
        imageTransformStartObjectSetter(null)
        selectionController.finishTransform()
        val committedImage = selectedImageObjectId?.let { imageId ->
            afterImages.singleOrNull { it.id == imageId }
        }
        val committedMath = singleSelectedMathEmbedId(strokeSelectionState.elementSelection(), afterMath)
            ?.let { mathId -> afterMath.singleOrNull { it.id == mathId } }
        if (committedImage != null) {
            selectionController.setSelection(
                imageObjectFrameBounds(committedImage, currentPageLayoutProvider()),
                SelectionTransform(rotationDegrees = committedImage.rotationDegrees),
            )
        } else if (committedMath != null) {
            selectionController.setSelection(
                mathWidgetFrameBounds(committedMath),
                SelectionTransform(rotationDegrees = committedMath.rotationDegrees),
                edgeResizeEnabled = false,
            )
        } else {
            val (transformedBounds, transformedFrame) = selectionFrameAfterTransform(currentBounds, committedTransform)
            selectionController.setSelection(
                transformedBounds,
                transformedFrame,
                edgeResizeEnabled = afterMath.isEmpty(),
            )
        }
        transformResult?.let {
            declareStrokeMutation(HistoryInvalidationScope.strokesReplaced(it.removedStrokes, it.transformedStrokes))
        }
        setHistoryHiddenStrokeIds(emptySet())
        historyRedrawScheduler.requestRedraw(
            reason = "selection-mutated",
            invalidationScope = if (transformResult != null) HistoryInvalidationScope.None else HistoryInvalidationScope.Full,
        )
        activeLassoPageIndexSetter(null)
        refreshSelectionOverlay(false, selectedToolTypeProvider() == ToolType.LASSO)
        openSelectionMenu()
    }
}

internal fun transformMathWidgetForCanvasSelection(
    source: MathWidget,
    startBounds: SelectionBounds,
    transform: SelectionTransform,
    pageLayout: PageLayout?,
): MathWidget {
    val matrix = buildSelectionMatrix(startBounds, transform)
    val center = floatArrayOf(source.bounds.centerX(), source.bounds.centerY()).also(matrix::mapPoints)
    val scale = maxOf(kotlin.math.abs(transform.scaleX), kotlin.math.abs(transform.scaleY))
    val width = (source.bounds.width() * scale).coerceAtLeast(16f)
    val height = (source.bounds.height() * scale).coerceAtLeast(16f)
    val mappedBounds = RectF(
        center[0] - width * 0.5f,
        center[1] - height * 0.5f,
        center[0] + width * 0.5f,
        center[1] + height * 0.5f,
    )
    val targetPage = pageLayout?.pageSpecForCanvasPoint(mappedBounds.centerX(), mappedBounds.centerY())
    return source.copy(
        bounds = mappedBounds,
        rotationDegrees = normalizeRotationDegrees(source.rotationDegrees + transform.rotationDegrees),
        pageIndex = targetPage?.let { notePageIndexToStoredMathPageIndex(it.index) } ?: source.pageIndex,
        notePageId = targetPage?.pageId ?: source.notePageId,
    )
}

internal fun singleSelectedMathEmbedId(
    selection: com.lavacrafter.notes.CanvasElementSelection,
    widgets: List<MathWidget>,
): Long? {
    if (selection.size != 1) return null
    val widgetId = selection.mathWidgetIds.singleOrNull() ?: return null
    return widgets.firstOrNull { it.id == widgetId && it.isEmbedWidget() }?.id
}
