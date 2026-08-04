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
    private val clearFinishedStrokeHandoffOverlay: () -> Unit,
) {
    fun performUndo() {
        flushPendingShapeStrokes("undo")
        val result = historyController.performUndo() ?: return
        clearFinishedStrokeHandoffOverlay()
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
        flushPendingShapeStrokes("redo")
        val result = historyController.performRedo() ?: return
        clearFinishedStrokeHandoffOverlay()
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
