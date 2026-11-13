package com.lavacrafter.notes.canvas.math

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

import com.lavacrafter.notes.canvas.CanvasDocumentState
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.math.MathEditorRequest
import com.lavacrafter.notes.math.MathPointDefinitionMode
import com.lavacrafter.notes.math.defaultMathEditorRequest
import com.lavacrafter.notes.math.selectionChangedComparedTo
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.geometry.Offset

internal class CanvasMathController(
    private val noteId: Long,
    private val state: CanvasMathState,
    private val documentState: CanvasDocumentState,
    private val contentRepository: DocumentSource,
    private val currentBranchId: () -> String,
    private val persistChanges: (String, suspend () -> Unit) -> Job,
    private val scope: CoroutineScope,
) {
    fun currentMathPageWidgets(): List<com.lavacrafter.notes.math.MathWidget> {
        return documentState.currentMathPageWidgets(state.activeMathPageIndex)
    }

    fun currentMainNoteWidgets(): List<com.lavacrafter.notes.math.MathWidget> {
        return documentState.currentMainNoteMathWidgets()
    }

    fun updateMathWidget(index: Int, updater: (com.lavacrafter.notes.math.MathWidget) -> com.lavacrafter.notes.math.MathWidget) {
        val widgetId = currentMathPageWidgets().getOrNull(index)?.id ?: return
        documentState.updateMathWidgetById(widgetId, updater)
    }

    fun updateMathWidgetById(widgetId: Long, updater: (com.lavacrafter.notes.math.MathWidget) -> com.lavacrafter.notes.math.MathWidget) {
        documentState.updateMathWidgetById(widgetId, updater)
    }

    fun removeMathWidget(index: Int): Boolean {
        val widgetId = currentMathPageWidgets().getOrNull(index)?.id ?: return false
        return documentState.removeMathWidgetById(widgetId)
    }

    fun removeMathWidgetById(widgetId: Long): Boolean {
        return documentState.removeMathWidgetById(widgetId)
    }

    fun addMathWidgets(newWidgets: List<com.lavacrafter.notes.math.MathWidget>) {
        documentState.addMathWidgets(newWidgets)
    }

    fun openMathEditor(operation: MathEditorOperation) {
        state.mathEditorOperation = operation
        state.mathEditorRequest = defaultMathEditorRequest(
            operation = operation,
            workspaceOrigin = Offset.Zero,
            selectedWidgetIndex = state.selectedMathWidgetIndex,
            widgets = currentMathPageWidgets(),
        )
        state.mathSelectionPreviewWidgetIndex = null
        state.stylusPointPreviewPinned = false
        state.mathModeEnabled = true
        state.showMathEditor = true
    }

    fun onCurrentPageChanged(pageIndex: Int) {
        state.activeMathPageIndex = pageIndex
        state.selectedMathWidgetIndex = null
        state.mathSelectionPreviewWidgetIndex = null
    }

    fun onMathEditorDismissed() {
        state.showMathEditor = false
        state.mathModeEnabled = false
        state.stylusPointPreviewPinned = false
        state.mathSelectionPreviewWidgetIndex = null
    }

    fun onMathEditorRequestChange(newRequest: MathEditorRequest): Boolean {
        val previous = state.mathEditorRequest
        val selectionChanged = newRequest.selectionChangedComparedTo(previous)
        val supportsPinnedPointHover = newRequest.operation == MathEditorOperation.POINT &&
            newRequest.pointMode in setOf(MathPointDefinitionMode.COORDINATE, MathPointDefinitionMode.INTEGER)
        if (!supportsPinnedPointHover) {
            state.stylusPointPreviewPinned = false
        }
        state.mathEditorRequest = newRequest
        state.mathEditorOperation = newRequest.operation
        state.selectedMathWidgetIndex = newRequest.selectedWidgetIndex
        return selectionChanged
    }

    fun persistMathWidgets() {
        val branchId = currentBranchId()
        val pageIds = documentState.changedMathPageIds()
        val widgets = documentState.mathWidgets.toList()
        documentState.recordMathPersisted(pageIds, widgets)
        persistChanges("saveMathWidgets noteId=$noteId") {
            contentRepository.saveMathWidgetsForPages(noteId, branchId, pageIds, widgets)
        }
    }
}
