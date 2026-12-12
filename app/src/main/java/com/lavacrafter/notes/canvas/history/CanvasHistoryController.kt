// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.history

import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.HistoryAction
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.performance.MeasurementTrace

private const val MAX_UNDO_STEPS = 50

/** Whether the active branch's history has a step that [CanvasHistoryController.performUndo] or redo would apply. */
internal data class HistoryAvailability(
    val canUndo: Boolean,
    val canRedo: Boolean,
) {
    companion object {
        val None = HistoryAvailability(canUndo = false, canRedo = false)
    }
}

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

    /** Everything the eraser removes until [endEraseGesture] is one undo step. */
    fun beginEraseGesture() {
        finishEraseGesture()
        eraseGesture = EraseGestureUndo()
    }

    fun endEraseGesture() {
        finishEraseGesture()
    }

    /**
     * Merges the gesture's buffered hits into its entry in the history that entry was pushed to, not the one the
     * active branch now names: a branch switch during the gesture must not leave its later hits out of undo.
     */
    private fun finishEraseGesture() {
        val gesture = eraseGesture ?: return
        eraseGesture = null
        detachEraseGesture(gesture)
    }

    private fun detachEraseGesture(gesture: EraseGestureUndo) {
        val state = gesture.state ?: return
        synchronized(state.mutationLock) {
            gesture.flushInto(state)
            state.openEraseGestures.remove(gesture)
        }
        gesture.state = null
    }

    /**
     * Removes strokes the eraser hit and records the removal for undo. Caller holds [DrawingData.lock].
     *
     * Each stroke's order is read before the removal drops it, so the undo entry keeps the erased strokes in their
     * original stacking order however the gesture crossed them, and undo (which appends) restores them in that order.
     */
    fun eraseStrokes(removed: List<Stroke>) {
        if (removed.isEmpty()) return
        val orders = LongArray(removed.size) { drawingData.strokes.historyOrderFor(removed[it]) ?: Long.MAX_VALUE }
        MeasurementTrace.section("p8c:eraser-remove") { removeStrokesById(removed) }
        recordErasedStrokes(removed, orders)
    }

    /**
     * Inside a gesture the first removal pushes one [HistoryAction.RemoveStrokes] and later ones join it, as long as it
     * is still the top of the undo stack; anything pushed or undone in between starts a new entry. Outside a gesture
     * each call is its own step.
     *
     * Later hits are only buffered; the entry is rebuilt with the union merged by stroke order once, when the gesture
     * ends or before any pane sharing this history next reads or changes its stacks (rebuilding it on
     * every hit made a gesture O(n²) in the strokes it erased; the buffer is in [CanvasHistoryState] so other panes see it).
     */
    private fun recordErasedStrokes(removed: List<Stroke>, removedOrders: LongArray) {
        val byOrder = removed.indices.sortedBy { removedOrders[it] }
        val batch = byOrder.map { removed[it] }
        val batchOrders = LongArray(byOrder.size) { removedOrders[byOrder[it]] }
        val gesture = eraseGesture
        coordinator.clearRedo(currentBranchId())
        val state = historyState()
        // The active branch changed during the gesture: its entry stays, complete, in the earlier history, and the
        // hits from here on start a new entry in this one.
        if (gesture != null && gesture.state != null && gesture.state !== state) {
            detachEraseGesture(gesture)
            gesture.action = null
        }
        synchronized(state.mutationLock) {
            val open = gesture?.action
            val undoStack = state.undoStack
            if (gesture != null && open != null && undoStack.lastOrNull() === open) {
                gesture.buffer(batch, batchOrders)
            } else {
                state.flushPendingErases()
                val action = HistoryAction.RemoveStrokes(batch)
                appendUndo(action, state)
                if (gesture != null) {
                    gesture.action = action
                    gesture.orders = batchOrders
                    gesture.state = state
                    if (state.openEraseGestures.none { it === gesture }) state.openEraseGestures += gesture
                }
            }
        }
        coordinator.notifyDocumentChanged(currentBranchId(), sourceRuntimeId)
    }

    fun addUndoAction(action: HistoryAction) {
        coordinator.clearRedo(currentBranchId())
        val state = historyState()
        synchronized(state.mutationLock) {
            state.flushPendingErases()
            appendUndo(action, state)
        }
        coordinator.notifyDocumentChanged(currentBranchId(), sourceRuntimeId)
    }

    fun clearRedo() {
        coordinator.clearRedo(currentBranchId())
    }

    fun clearHistory() {
        val state = historyState()
        synchronized(state.mutationLock) {
            state.openEraseGestures.forEach { it.pending.clear() }
            state.undoStack.clear()
            state.redoStack.clear()
        }
        coordinator.markHistoryChanged()
    }

    /** Changes whenever [availability] may give another answer. */
    val revision get() = coordinator.revision

    /**
     * Whether undo and redo would apply a step now. Entries the document no longer matches (another pane removed
     * their strokes) are skipped by undo and redo, so they do not count; buffered eraser hits only grow an entry
     * that is already valid, so they need no merge here.
     */
    fun availability(): HistoryAvailability {
        synchronized(drawingData.lock) {
            val state = historyState()
            synchronized(state.mutationLock) {
                return HistoryAvailability(
                    canUndo = state.undoStack.any(::canUndo),
                    canRedo = state.redoStack.any(::canRedo),
                )
            }
        }
    }

    fun referencedPageIds(): Set<Long> {
        val state = historyState()
        return synchronized(state.mutationLock) {
            state.flushPendingErases()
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
        // Positional removal, not a scan of the whole document for the index.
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
                state.flushPendingErases()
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
                state.flushPendingErases()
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

    /**
     * Removes entries from the top of [stack] until one is valid. When none is, the stale entries are gone but no
     * step was applied, so the revision is advanced here: undo and redo publish nothing else in that case.
     */
    private fun popLastValid(
        stack: MutableList<HistoryAction>,
        isValid: (HistoryAction) -> Boolean,
    ): HistoryAction? {
        var dropped = false
        while (stack.isNotEmpty()) {
            val action = stack.removeAt(stack.lastIndex)
            if (isValid(action)) return action
            dropped = true
        }
        if (dropped) coordinator.markHistoryChanged()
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
