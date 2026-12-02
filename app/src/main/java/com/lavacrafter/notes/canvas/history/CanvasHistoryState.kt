// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.history

import com.lavacrafter.notes.data.HistoryAction

internal class CanvasHistoryState {
    val mutationLock = Any()
    val undoStack = mutableListOf<HistoryAction>()
    val redoStack = mutableListOf<HistoryAction>()

    /**
     * Eraser gestures whose open undo entry is in this history and may still have hits buffered (Phase 10 W5). Panes
     * showing the same note and branch share this history, so the buffer lives here: every pane merges all of them
     * before it reads or changes the stacks, and an undo in another pane sees the whole gesture. Guarded by
     * [mutationLock].
     */
    internal val openEraseGestures = ArrayList<EraseGestureUndo>(1)

    /** Merges every open gesture's buffered hits into its entry. Caller holds [mutationLock]. */
    internal fun flushPendingErases() {
        openEraseGestures.forEach { it.flushInto(this) }
    }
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
