package com.lavacrafter.notes.canvas.history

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

import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.HistoryAction
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.math.MathWidget

private const val MAX_UNDO_STEPS = 50

internal data class HistoryMutationResult(
    val removedStrokeIds: List<Int> = emptyList(),
    val removedStrokes: List<Stroke> = emptyList(),
    val addedStrokes: List<Stroke> = emptyList(),
    val imageObjectsChanged: Boolean = false,
    val clearSelectedImage: Boolean = false,
    val mathWidgetsChanged: Boolean = false,
)

internal class CanvasHistoryController(
    private val drawingData: DrawingData,
    private val imageObjects: MutableList<ImageObjectData>,
    private val mathWidgets: MutableList<MathWidget> = mutableListOf(),
    historyStateProvider: (() -> CanvasHistoryState)? = null,
    private val currentBranchId: () -> String = { "default" },
    private val coordinator: CanvasHistoryCoordinator = CanvasHistoryCoordinator(),
    private val sourceRuntimeId: Any? = null,
) {
    private val fallbackHistoryState = CanvasHistoryState()
    private val historyState: () -> CanvasHistoryState = historyStateProvider ?: { fallbackHistoryState }

    /** The undo entry of the eraser gesture in progress; non-null between [beginEraseGesture] and [endEraseGesture]. */
    private var eraseGesture: EraseGestureUndo? = null

    private class EraseGestureUndo {
        var action: HistoryAction.RemoveStrokes? = null
    }

    /** Everything the eraser removes until [endEraseGesture] is one undo step (Phase 8C record §3.6). */
    fun beginEraseGesture() {
        eraseGesture = EraseGestureUndo()
    }

    fun endEraseGesture() {
        eraseGesture = null
    }

    /**
     * Records strokes the eraser just removed. Inside a gesture the first removal pushes one [HistoryAction.RemoveStrokes]
     * and later ones replace it with the union, as long as it is still the top of the undo stack; anything pushed or
     * undone in between starts a new entry. Outside a gesture each call is its own step.
     */
    fun recordErasedStrokes(removed: List<Stroke>) {
        if (removed.isEmpty()) return
        val gesture = eraseGesture
        coordinator.clearRedo(currentBranchId())
        val state = historyState()
        synchronized(state.mutationLock) {
            val open = gesture?.action
            val undoStack = state.undoStack
            if (open != null && undoStack.lastOrNull() === open) {
                val merged = HistoryAction.RemoveStrokes(open.strokes + removed)
                undoStack[undoStack.lastIndex] = merged
                gesture?.action = merged
            } else {
                val action = HistoryAction.RemoveStrokes(removed)
                appendUndo(action, state)
                gesture?.action = action
            }
        }
        coordinator.notifyDocumentChanged(currentBranchId(), sourceRuntimeId)
    }
    fun addUndoAction(action: HistoryAction) {
        coordinator.clearRedo(currentBranchId())
        val state = historyState()
        synchronized(state.mutationLock) { appendUndo(action, state) }
        coordinator.notifyDocumentChanged(currentBranchId(), sourceRuntimeId)
    }

    fun clearRedo() {
        coordinator.clearRedo(currentBranchId())
    }

    fun clearHistory() {
        val state = historyState()
        synchronized(state.mutationLock) {
            state.undoStack.clear()
            state.redoStack.clear()
        }
    }

    fun referencedPageIds(): Set<Long> {
        val state = historyState()
        return synchronized(state.mutationLock) {
            buildSet {
                state.undoStack.forEach { action -> addHistoryPageIds(action) }
                state.redoStack.forEach { action -> addHistoryPageIds(action) }
            }
        }
    }

    private fun MutableSet<Long>.addHistoryPageIds(action: HistoryAction) {
        fun addStroke(stroke: Stroke) { stroke.pageId.takeIf { it > 0L }?.let(::add) }
        fun addImage(image: ImageObjectData) { image.pageId.takeIf { it > 0L }?.let(::add) }
        fun addMath(widget: MathWidget) { widget.notePageId?.takeIf { it > 0L }?.let(::add) }
        when (action) {
            is HistoryAction.AddStroke -> addStroke(action.stroke)
            is HistoryAction.RemoveStrokes -> action.strokes.forEach(::addStroke)
            is HistoryAction.ReplaceStrokes -> (action.removed + action.added).forEach(::addStroke)
            is HistoryAction.AddImageObject -> addImage(action.imageObject)
            is HistoryAction.RemoveImageObjects -> action.imageObjects.forEach(::addImage)
            is HistoryAction.ReplaceImageObject -> { addImage(action.before); addImage(action.after) }
            is HistoryAction.ReplaceImageObjects -> (action.before + action.after).forEach(::addImage)
            is HistoryAction.ReplaceMathWidgets -> (action.before + action.after).forEach(::addMath)
            is HistoryAction.AddMathWidgets -> action.widgets.forEach(::addMath)
            is HistoryAction.RemoveMathWidgets -> action.widgets.forEach(::addMath)
            is HistoryAction.Composite -> action.actions.forEach { addHistoryPageIds(it) }
        }
    }

    fun removeStrokeById(id: Int) {
        // Positional removal (Phase 8C), not a scan of the whole document for the index.
        drawingData.strokes.removeAllById(setOf(id))
    }

    fun removeStrokesById(toRemove: List<Stroke>) {
        if (toRemove.isEmpty()) {
            return
        }
        drawingData.strokes.removeAllById(toRemove.mapTo(HashSet(toRemove.size * 2)) { it.id })
    }

    fun performUndo(): HistoryMutationResult? {
        synchronized(drawingData.lock) {
            val state = historyState()
            val result = synchronized(state.mutationLock) {
                val action = popLastValid(state.undoStack, ::canUndo) ?: return null
                val mutation = when (action) {
                is HistoryAction.AddStroke -> {
                    removeStrokeById(action.stroke.id)
                    HistoryMutationResult(
                        removedStrokeIds = listOf(action.stroke.id),
                        removedStrokes = listOf(action.stroke),
                    )
                }

                is HistoryAction.RemoveStrokes -> {
                    drawingData.strokes.addAll(action.strokes)
                    HistoryMutationResult(addedStrokes = action.strokes)
                }

                is HistoryAction.ReplaceStrokes -> {
                    removeStrokesById(action.added)
                    drawingData.strokes.addAll(action.removed)
                    HistoryMutationResult(
                        removedStrokeIds = action.added.map { it.id },
                        removedStrokes = action.added,
                        addedStrokes = action.removed,
                    )
                }

                is HistoryAction.AddImageObject -> {
                    imageObjects.removeAll { it.id == action.imageObject.id }
                    HistoryMutationResult(imageObjectsChanged = true, clearSelectedImage = true)
                }

                is HistoryAction.RemoveImageObjects -> {
                    imageObjects.addAll(action.imageObjects)
                    HistoryMutationResult(imageObjectsChanged = true)
                }

                is HistoryAction.ReplaceImageObject -> {
                    replaceImageObject(action.before)
                    HistoryMutationResult(imageObjectsChanged = true)
                }
                is HistoryAction.ReplaceImageObjects -> {
                    action.before.forEach(::replaceImageObject)
                    HistoryMutationResult(imageObjectsChanged = true)
                }
                is HistoryAction.ReplaceMathWidgets -> {
                    action.before.forEach(::replaceMathWidget)
                    HistoryMutationResult(mathWidgetsChanged = true)
                }
                is HistoryAction.AddMathWidgets -> {
                    mathWidgets.removeAll { current -> action.widgets.any { it.id == current.id } }
                    HistoryMutationResult(mathWidgetsChanged = true)
                }
                is HistoryAction.RemoveMathWidgets -> {
                    mathWidgets.addAll(action.widgets)
                    HistoryMutationResult(mathWidgetsChanged = true)
                }
                is HistoryAction.Composite -> mergeMutations(action.actions.map(::undoNested))
            }
                state.redoStack.add(action)
                mutation
            }
            coordinator.notifyDocumentChanged(currentBranchId(), sourceRuntimeId)
            return result
        }
    }

    fun performRedo(): HistoryMutationResult? {
        synchronized(drawingData.lock) {
            val state = historyState()
            val result = synchronized(state.mutationLock) {
                val action = popLastValid(state.redoStack, ::canRedo) ?: return null
                val mutation = when (action) {
                is HistoryAction.AddStroke -> {
                    drawingData.strokes.add(action.stroke)
                    HistoryMutationResult(addedStrokes = listOf(action.stroke))
                }

                is HistoryAction.RemoveStrokes -> {
                    removeStrokesById(action.strokes)
                    HistoryMutationResult(
                        removedStrokeIds = action.strokes.map { it.id },
                        removedStrokes = action.strokes,
                    )
                }

                is HistoryAction.ReplaceStrokes -> {
                    removeStrokesById(action.removed)
                    drawingData.strokes.addAll(action.added)
                    HistoryMutationResult(
                        removedStrokeIds = action.removed.map { it.id },
                        removedStrokes = action.removed,
                        addedStrokes = action.added,
                    )
                }

                is HistoryAction.AddImageObject -> {
                    imageObjects.add(action.imageObject)
                    HistoryMutationResult(imageObjectsChanged = true)
                }

                is HistoryAction.RemoveImageObjects -> {
                    imageObjects.removeAll { existing -> action.imageObjects.any { it.id == existing.id } }
                    HistoryMutationResult(imageObjectsChanged = true, clearSelectedImage = true)
                }

                is HistoryAction.ReplaceImageObject -> {
                    replaceImageObject(action.after)
                    HistoryMutationResult(imageObjectsChanged = true)
                }
                is HistoryAction.ReplaceImageObjects -> {
                    action.after.forEach(::replaceImageObject)
                    HistoryMutationResult(imageObjectsChanged = true)
                }
                is HistoryAction.ReplaceMathWidgets -> {
                    action.after.forEach(::replaceMathWidget)
                    HistoryMutationResult(mathWidgetsChanged = true)
                }
                is HistoryAction.AddMathWidgets -> {
                    mathWidgets.addAll(action.widgets)
                    HistoryMutationResult(mathWidgetsChanged = true)
                }
                is HistoryAction.RemoveMathWidgets -> {
                    mathWidgets.removeAll { current -> action.widgets.any { it.id == current.id } }
                    HistoryMutationResult(mathWidgetsChanged = true)
                }
                is HistoryAction.Composite -> mergeMutations(action.actions.map(::redoNested))
            }
                appendUndo(action, state)
                mutation
            }
            coordinator.notifyDocumentChanged(currentBranchId(), sourceRuntimeId)
            return result
        }
    }

    private fun appendUndo(action: HistoryAction, state: CanvasHistoryState) {
        val undoStack = state.undoStack
        undoStack.add(action)
        while (undoStack.size > MAX_UNDO_STEPS) undoStack.removeAt(0)
    }

    private fun popLastValid(
        stack: MutableList<HistoryAction>,
        isValid: (HistoryAction) -> Boolean,
    ): HistoryAction? {
        while (stack.isNotEmpty()) {
            val action = stack.removeAt(stack.lastIndex)
            if (isValid(action)) return action
        }
        return null
    }

    private fun canUndo(action: HistoryAction): Boolean = when (action) {
        is HistoryAction.AddStroke -> drawingData.strokes.containsHistoryStrokeId(action.stroke.id)
        is HistoryAction.RemoveStrokes -> action.strokes.none { removed -> drawingData.strokes.containsHistoryStrokeId(removed.id) }
        is HistoryAction.ReplaceStrokes -> action.added.all { added -> drawingData.strokes.containsHistoryStrokeId(added.id) }
        is HistoryAction.AddImageObject -> imageObjects.any { it.id == action.imageObject.id }
        is HistoryAction.RemoveImageObjects -> action.imageObjects.none { removed -> imageObjects.any { it.id == removed.id } }
        is HistoryAction.ReplaceImageObject -> imageObjects.any { it.id == action.after.id }
        is HistoryAction.ReplaceImageObjects -> action.after.all { after -> imageObjects.any { it.id == after.id } }
        is HistoryAction.ReplaceMathWidgets -> action.after.all { after -> mathWidgets.any { it.id == after.id } }
        is HistoryAction.AddMathWidgets -> action.widgets.all { added -> mathWidgets.any { it.id == added.id } }
        is HistoryAction.RemoveMathWidgets -> action.widgets.none { removed -> mathWidgets.any { it.id == removed.id } }
        is HistoryAction.Composite -> action.actions.all(::canUndo)
    }

    private fun canRedo(action: HistoryAction): Boolean = when (action) {
        is HistoryAction.AddStroke -> !drawingData.strokes.containsHistoryStrokeId(action.stroke.id)
        is HistoryAction.RemoveStrokes -> action.strokes.any { removed -> drawingData.strokes.containsHistoryStrokeId(removed.id) }
        is HistoryAction.ReplaceStrokes -> action.removed.all { removed -> drawingData.strokes.containsHistoryStrokeId(removed.id) }
        is HistoryAction.AddImageObject -> imageObjects.none { it.id == action.imageObject.id }
        is HistoryAction.RemoveImageObjects -> action.imageObjects.any { removed -> imageObjects.any { it.id == removed.id } }
        is HistoryAction.ReplaceImageObject -> imageObjects.any { it.id == action.before.id }
        is HistoryAction.ReplaceImageObjects -> action.before.all { before -> imageObjects.any { it.id == before.id } }
        is HistoryAction.ReplaceMathWidgets -> action.before.all { before -> mathWidgets.any { it.id == before.id } }
        is HistoryAction.AddMathWidgets -> action.widgets.none { added -> mathWidgets.any { it.id == added.id } }
        is HistoryAction.RemoveMathWidgets -> action.widgets.any { removed -> mathWidgets.any { it.id == removed.id } }
        is HistoryAction.Composite -> action.actions.all(::canRedo)
    }

    private fun replaceImageObject(updated: ImageObjectData) {
        val index = imageObjects.indexOfFirst { it.id == updated.id }
        if (index != -1) {
            imageObjects[index] = updated
        }
    }

    private fun replaceMathWidget(updated: MathWidget) {
        val index = mathWidgets.indexOfFirst { it.id == updated.id }
        if (index != -1) mathWidgets[index] = updated
    }

    private fun undoNested(action: HistoryAction): HistoryMutationResult = when (action) {
        is HistoryAction.AddStroke -> { removeStrokeById(action.stroke.id); HistoryMutationResult(listOf(action.stroke.id), listOf(action.stroke)) }
        is HistoryAction.RemoveStrokes -> { drawingData.strokes.addAll(action.strokes); HistoryMutationResult(addedStrokes = action.strokes) }
        is HistoryAction.ReplaceStrokes -> {
            removeStrokesById(action.added)
            drawingData.strokes.addAll(action.removed)
            HistoryMutationResult(action.added.map(Stroke::id), action.added, action.removed)
        }
        is HistoryAction.ReplaceImageObject -> { replaceImageObject(action.before); HistoryMutationResult(imageObjectsChanged = true) }
        is HistoryAction.ReplaceImageObjects -> { action.before.forEach(::replaceImageObject); HistoryMutationResult(imageObjectsChanged = true) }
        is HistoryAction.ReplaceMathWidgets -> { action.before.forEach(::replaceMathWidget); HistoryMutationResult(mathWidgetsChanged = true) }
        is HistoryAction.AddImageObject -> { imageObjects.removeAll { it.id == action.imageObject.id }; HistoryMutationResult(imageObjectsChanged = true) }
        is HistoryAction.RemoveImageObjects -> { imageObjects.addAll(action.imageObjects); HistoryMutationResult(imageObjectsChanged = true) }
        is HistoryAction.AddMathWidgets -> { mathWidgets.removeAll { current -> action.widgets.any { it.id == current.id } }; HistoryMutationResult(mathWidgetsChanged = true) }
        is HistoryAction.RemoveMathWidgets -> { mathWidgets.addAll(action.widgets); HistoryMutationResult(mathWidgetsChanged = true) }
        is HistoryAction.Composite -> mergeMutations(action.actions.map(::undoNested))
        else -> error("Unsupported nested history action: $action")
    }

    private fun redoNested(action: HistoryAction): HistoryMutationResult = when (action) {
        is HistoryAction.AddStroke -> { drawingData.strokes.add(action.stroke); HistoryMutationResult(addedStrokes = listOf(action.stroke)) }
        is HistoryAction.RemoveStrokes -> { removeStrokesById(action.strokes); HistoryMutationResult(action.strokes.map(Stroke::id), action.strokes) }
        is HistoryAction.ReplaceStrokes -> {
            removeStrokesById(action.removed)
            drawingData.strokes.addAll(action.added)
            HistoryMutationResult(action.removed.map(Stroke::id), action.removed, action.added)
        }
        is HistoryAction.ReplaceImageObject -> { replaceImageObject(action.after); HistoryMutationResult(imageObjectsChanged = true) }
        is HistoryAction.ReplaceImageObjects -> { action.after.forEach(::replaceImageObject); HistoryMutationResult(imageObjectsChanged = true) }
        is HistoryAction.ReplaceMathWidgets -> { action.after.forEach(::replaceMathWidget); HistoryMutationResult(mathWidgetsChanged = true) }
        is HistoryAction.AddImageObject -> { imageObjects.add(action.imageObject); HistoryMutationResult(imageObjectsChanged = true) }
        is HistoryAction.RemoveImageObjects -> { imageObjects.removeAll { current -> action.imageObjects.any { it.id == current.id } }; HistoryMutationResult(imageObjectsChanged = true) }
        is HistoryAction.AddMathWidgets -> { mathWidgets.addAll(action.widgets); HistoryMutationResult(mathWidgetsChanged = true) }
        is HistoryAction.RemoveMathWidgets -> { mathWidgets.removeAll { current -> action.widgets.any { it.id == current.id } }; HistoryMutationResult(mathWidgetsChanged = true) }
        is HistoryAction.Composite -> mergeMutations(action.actions.map(::redoNested))
        else -> error("Unsupported nested history action: $action")
    }

    private fun mergeMutations(results: List<HistoryMutationResult>): HistoryMutationResult = HistoryMutationResult(
        removedStrokeIds = results.flatMap(HistoryMutationResult::removedStrokeIds),
        removedStrokes = results.flatMap(HistoryMutationResult::removedStrokes),
        addedStrokes = results.flatMap(HistoryMutationResult::addedStrokes),
        imageObjectsChanged = results.any(HistoryMutationResult::imageObjectsChanged),
        clearSelectedImage = results.any(HistoryMutationResult::clearSelectedImage),
        mathWidgetsChanged = results.any(HistoryMutationResult::mathWidgetsChanged),
    )
}
