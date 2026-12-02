// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.history

import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.ink.HistoryInvalidationScope

internal class CanvasHistoryActions(
    private val historyController: CanvasHistoryController,
    private val historyRedrawScheduler: HistoryRedrawScheduler,
    private val flushPendingShapeStrokes: (String) -> Unit,
    private val setSelectedImageObjectId: (Long?) -> Unit,
    private val persistSelectionMutation: (List<Int>, List<Stroke>) -> Unit,
    private val persistImageObjects: () -> Unit,
    private val persistMathWidgets: () -> Unit,
    private val setSelectionMenuVisible: (Boolean) -> Unit,
    private val rebuildSelectionFromCurrentStrokes: () -> Unit,
    private val clearFinishedStrokeHandoff: () -> Unit,
    private val editingEnabled: () -> Boolean = { true },
) {
    fun performUndo() {
        if (!editingEnabled()) return
        flushPendingShapeStrokes("undo")
        val result = historyController.performUndo() ?: return
        clearFinishedStrokeHandoff()
        historyRedrawScheduler.flushNow(
            reason = "undo",
            invalidationScope = invalidationScopeForHistoryMutation(result),
        )
        if (result.clearSelectedImage) {
            setSelectedImageObjectId(null)
        }
        if (result.removedStrokeIds.isNotEmpty() || result.addedStrokes.isNotEmpty()) {
            persistSelectionMutation(result.removedStrokeIds, result.addedStrokes)
        }
        if (result.imageObjectsChanged) {
            persistImageObjects()
        }
        if (result.mathWidgetsChanged) persistMathWidgets()
        setSelectionMenuVisible(false)
        rebuildSelectionFromCurrentStrokes()
    }

    fun performRedo() {
        if (!editingEnabled()) return
        flushPendingShapeStrokes("redo")
        val result = historyController.performRedo() ?: return
        clearFinishedStrokeHandoff()
        historyRedrawScheduler.flushNow(
            reason = "redo",
            invalidationScope = invalidationScopeForHistoryMutation(result),
        )
        if (result.clearSelectedImage) {
            setSelectedImageObjectId(null)
        }
        if (result.removedStrokeIds.isNotEmpty() || result.addedStrokes.isNotEmpty()) {
            persistSelectionMutation(result.removedStrokeIds, result.addedStrokes)
        }
        if (result.imageObjectsChanged) {
            persistImageObjects()
        }
        if (result.mathWidgetsChanged) persistMathWidgets()
        setSelectionMenuVisible(false)
        rebuildSelectionFromCurrentStrokes()
    }

    private fun invalidationScopeForHistoryMutation(result: HistoryMutationResult): HistoryInvalidationScope {
        return if (result.removedStrokes.isNotEmpty() || result.addedStrokes.isNotEmpty()) {
            HistoryInvalidationScope.strokesReplaced(
                removed = result.removedStrokes,
                added = result.addedStrokes,
            )
        } else {
            HistoryInvalidationScope.Full
        }
    }
}
