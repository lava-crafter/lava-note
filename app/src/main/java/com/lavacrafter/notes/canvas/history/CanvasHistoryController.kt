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

private const val MAX_UNDO_STEPS = 50

internal data class HistoryMutationResult(
    val removedStrokeIds: List<Int> = emptyList(),
    val removedStrokes: List<Stroke> = emptyList(),
    val addedStrokes: List<Stroke> = emptyList(),
    val imageObjectsChanged: Boolean = false,
    val clearSelectedImage: Boolean = false,
)

internal class CanvasHistoryController(
    private val drawingData: DrawingData,
    private val imageObjects: MutableList<ImageObjectData>,
    historyStateProvider: (() -> CanvasHistoryState)? = null,
    private val currentBranchId: () -> String = { "default" },
    private val coordinator: CanvasHistoryCoordinator = CanvasHistoryCoordinator(),
    private val sourceRuntimeId: Any? = null,
) {
    private val fallbackHistoryState = CanvasHistoryState()
    private val historyState: () -> CanvasHistoryState = historyStateProvider ?: { fallbackHistoryState }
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

    fun removeStrokeById(id: Int) {
        val idx = drawingData.strokes.indexOfFirst { it.id == id }
        if (idx != -1) {
            drawingData.strokes.removeAt(idx)
        }
    }

    fun removeStrokesById(toRemove: List<Stroke>) {
        if (toRemove.isEmpty()) {
            return
        }
        val ids = toRemove.map { it.id }.toHashSet()
        drawingData.strokes.removeAll { it.id in ids }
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
        is HistoryAction.AddStroke -> drawingData.strokes.any { it.id == action.stroke.id }
        is HistoryAction.RemoveStrokes -> action.strokes.none { removed -> drawingData.strokes.any { it.id == removed.id } }
        is HistoryAction.ReplaceStrokes -> action.added.all { added -> drawingData.strokes.any { it.id == added.id } }
        is HistoryAction.AddImageObject -> imageObjects.any { it.id == action.imageObject.id }
        is HistoryAction.RemoveImageObjects -> action.imageObjects.none { removed -> imageObjects.any { it.id == removed.id } }
        is HistoryAction.ReplaceImageObject -> imageObjects.any { it.id == action.after.id }
    }

    private fun canRedo(action: HistoryAction): Boolean = when (action) {
        is HistoryAction.AddStroke -> drawingData.strokes.none { it.id == action.stroke.id }
        is HistoryAction.RemoveStrokes -> action.strokes.any { removed -> drawingData.strokes.any { it.id == removed.id } }
        is HistoryAction.ReplaceStrokes -> action.removed.all { removed -> drawingData.strokes.any { it.id == removed.id } }
        is HistoryAction.AddImageObject -> imageObjects.none { it.id == action.imageObject.id }
        is HistoryAction.RemoveImageObjects -> action.imageObjects.any { removed -> imageObjects.any { it.id == removed.id } }
        is HistoryAction.ReplaceImageObject -> imageObjects.any { it.id == action.before.id }
    }

    private fun replaceImageObject(updated: ImageObjectData) {
        val index = imageObjects.indexOfFirst { it.id == updated.id }
        if (index != -1) {
            imageObjects[index] = updated
        }
    }
}
