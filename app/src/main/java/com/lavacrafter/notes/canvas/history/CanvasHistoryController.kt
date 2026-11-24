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
import com.lavacrafter.notes.performance.MeasurementTrace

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

        /** The stroke order ([com.lavacrafter.notes.data.PageIndexedStrokeList.historyOrderFor]) of each of [action]'s strokes, ascending. */
        var orders: LongArray = LongArray(0)

        /**
         * Hits after the first, not yet in [action], in arrival order (Phase 10 W5). They are merged into [action] once,
         * by [flushPendingErase], instead of rebuilding the whole entry on every hit.
         */
        val pending = ArrayList<Stroke>()
        var pendingOrders = LongArray(16)
    }

    /** Everything the eraser removes until [endEraseGesture] is one undo step (Phase 8C record §3.6). */
    fun beginEraseGesture() {
        eraseGesture = EraseGestureUndo()
    }

    fun endEraseGesture() {
        val state = historyState()
        synchronized(state.mutationLock) { flushPendingErase(state) }
        eraseGesture = null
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
     * ends or before this controller next reads or changes the undo stack (Phase 10 W5: rebuilding it on every hit
     * made a gesture O(n²) in the strokes it erased).
     */
    private fun recordErasedStrokes(removed: List<Stroke>, removedOrders: LongArray) {
        val byOrder = removed.indices.sortedBy { removedOrders[it] }
        val batch = byOrder.map { removed[it] }
        val batchOrders = LongArray(byOrder.size) { removedOrders[byOrder[it]] }
        val gesture = eraseGesture
        coordinator.clearRedo(currentBranchId())
        val state = historyState()
        synchronized(state.mutationLock) {
            val open = gesture?.action
            val undoStack = state.undoStack
            if (gesture != null && open != null && undoStack.lastOrNull() === open) {
                val start = gesture.pending.size
                if (gesture.pendingOrders.size < start + batch.size) {
                    gesture.pendingOrders = gesture.pendingOrders.copyOf(maxOf(gesture.pendingOrders.size * 2, start + batch.size))
                }
                batchOrders.copyInto(gesture.pendingOrders, start)
                gesture.pending.addAll(batch)
            } else {
                flushPendingErase(state)
                val action = HistoryAction.RemoveStrokes(batch)
                appendUndo(action, state)
                gesture?.action = action
                gesture?.orders = batchOrders
            }
        }
        coordinator.notifyDocumentChanged(currentBranchId(), sourceRuntimeId)
    }

    /**
     * Merges the open gesture's buffered hits into its undo entry, wherever that entry now is. Caller holds
     * [CanvasHistoryState.mutationLock]. An entry no longer on either stack (dropped by the undo limit) takes nothing.
     */
    private fun flushPendingErase(state: CanvasHistoryState) {
        val gesture = eraseGesture ?: return
        val open = gesture.action ?: return
        if (gesture.pending.isEmpty()) return
        val count = gesture.pending.size
        val byOrder = (0 until count).sortedBy { gesture.pendingOrders[it] }
        val (mergedStrokes, mergedOrders) = mergeByOrder(
            open.strokes,
            gesture.orders,
            byOrder.map { gesture.pending[it] },
            LongArray(count) { gesture.pendingOrders[byOrder[it]] },
        )
        gesture.pending.clear()
        val merged = HistoryAction.RemoveStrokes(mergedStrokes)
        listOf(state.undoStack, state.redoStack).forEach { stack ->
            val index = stack.indexOfLast { it === open }
            if (index >= 0) stack[index] = merged
        }
        gesture.action = merged
        gesture.orders = mergedOrders
    }

    /** Merges two lists already sorted by their orders; on a tie the earlier list's stroke comes first. */
    private fun mergeByOrder(
        first: List<Stroke>,
        firstOrders: LongArray,
        second: List<Stroke>,
        secondOrders: LongArray,
    ): Pair<List<Stroke>, LongArray> {
        val strokes = ArrayList<Stroke>(first.size + second.size)
        val orders = LongArray(first.size + second.size)
        var i = 0
        var j = 0
        while (i < first.size || j < second.size) {
            val takeFirst = j >= second.size || (i < first.size && firstOrders[i] <= secondOrders[j])
            if (takeFirst) {
                orders[strokes.size] = firstOrders[i]
                strokes += first[i++]
            } else {
                orders[strokes.size] = secondOrders[j]
                strokes += second[j++]
            }
        }
        return strokes to orders
    }

    fun addUndoAction(action: HistoryAction) {
        coordinator.clearRedo(currentBranchId())
        val state = historyState()
        synchronized(state.mutationLock) {
            flushPendingErase(state)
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
            eraseGesture?.pending?.clear()
            state.undoStack.clear()
            state.redoStack.clear()
        }
    }

    fun referencedPageIds(): Set<Long> {
        val state = historyState()
        return synchronized(state.mutationLock) {
            flushPendingErase(state)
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
                flushPendingErase(state)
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
                flushPendingErase(state)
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
