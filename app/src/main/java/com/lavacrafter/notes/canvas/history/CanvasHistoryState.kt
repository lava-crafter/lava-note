// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.history

import com.lavacrafter.notes.data.HistoryAction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

internal class CanvasHistoryState {
    val mutationLock = Any()
    val undoStack = mutableListOf<HistoryAction>()
    val redoStack = mutableListOf<HistoryAction>()

    /**
     * Eraser gestures whose open undo entry is in this history and may still have hits buffered. Panes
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
    private val revisionFlow = MutableStateFlow(0L)

    /**
     * Increases whenever a history of this note or the document it guards may have changed, from any pane and any
     * thread. Panes re-read whether they can undo or redo when it changes; it says nothing about which branch changed.
     */
    val revision: StateFlow<Long> = revisionFlow

    fun markHistoryChanged() {
        revisionFlow.update { it + 1 }
    }

    @Synchronized
    fun register(branchId: String, state: CanvasHistoryState): CanvasHistoryState {
        historiesByBranch.getOrPut(branchId) { linkedSetOf() }.add(state)
        return state
    }

    @Synchronized
    fun clearRedo(branchId: String) {
        var cleared = false
        historiesByBranch[branchId].orEmpty().forEach { state ->
            synchronized(state.mutationLock) {
                if (state.redoStack.isNotEmpty()) {
                    state.redoStack.clear()
                    cleared = true
                }
            }
        }
        if (cleared) markHistoryChanged()
    }

    @Synchronized
    fun clearBranch(branchId: String) {
        historiesByBranch[branchId].orEmpty().forEach { state ->
            synchronized(state.mutationLock) {
                state.undoStack.clear()
                state.redoStack.clear()
            }
        }
        markHistoryChanged()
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
        markHistoryChanged()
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
