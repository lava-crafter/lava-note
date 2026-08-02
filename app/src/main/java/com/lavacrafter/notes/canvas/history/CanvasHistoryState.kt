package com.lavacrafter.notes.canvas.history

import com.lavacrafter.notes.data.HistoryAction

internal class CanvasHistoryState {
    val mutationLock = Any()
    val undoStack = mutableListOf<HistoryAction>()
    val redoStack = mutableListOf<HistoryAction>()
}

/** Coordinates redo invalidation for every pane attached to the same note. */
internal class CanvasHistoryCoordinator {
    private val historiesByBranch = mutableMapOf<String, MutableSet<CanvasHistoryState>>()
    private val runtimesByBranch = mutableMapOf<String, MutableMap<Any, () -> Unit>>()

    @Synchronized
    fun register(branchId: String, state: CanvasHistoryState): CanvasHistoryState {
        historiesByBranch.getOrPut(branchId) { linkedSetOf() }.add(state)
        return state
    }

    @Synchronized
    fun clearRedo(branchId: String) {
        historiesByBranch[branchId].orEmpty().forEach { state ->
            synchronized(state.mutationLock) { state.redoStack.clear() }
        }
    }

    @Synchronized
    fun clearBranch(branchId: String) {
        historiesByBranch[branchId].orEmpty().forEach { state ->
            synchronized(state.mutationLock) {
                state.undoStack.clear()
                state.redoStack.clear()
            }
        }
    }

    @Synchronized
    fun registerRuntime(branchId: String, runtimeId: Any, onDocumentChanged: () -> Unit) {
        runtimesByBranch.getOrPut(branchId) { linkedMapOf() }[runtimeId] = onDocumentChanged
    }

    @Synchronized
    fun unregisterRuntime(branchId: String, runtimeId: Any) {
        runtimesByBranch[branchId]?.remove(runtimeId)
        if (runtimesByBranch[branchId].isNullOrEmpty()) runtimesByBranch.remove(branchId)
    }

    fun notifyDocumentChanged(branchId: String, sourceRuntimeId: Any? = null) {
        val callbacks = synchronized(this) {
            runtimesByBranch[branchId]
                .orEmpty()
                .mapNotNull { (runtimeId, callback) ->
                    if (runtimeId == sourceRuntimeId) null else callback
                }
        }
        callbacks.forEach { it() }
    }
}
