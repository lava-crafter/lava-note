// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.math

import com.lavacrafter.notes.canvas.CanvasDocumentState
import com.lavacrafter.notes.data.DocumentSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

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

    fun onCurrentPageChanged(pageIndex: Int) {
        state.activeMathPageIndex = pageIndex
        state.selectedMathWidgetIndex = null
    }

    fun persistMathWidgets() {
        val branchId = currentBranchId()
        // Widgets added without a layout change (a paste) are tied to their page before they are written.
        documentState.placeMathWidgets()
        val pageIds = documentState.changedMathPageIds()
        val widgets = documentState.mathWidgets.toList()
        persistChanges("saveMathWidgets noteId=$noteId") {
            contentRepository.saveMathWidgetsForPages(noteId, branchId, pageIds, widgets)
            // Saved only once written (back on the main thread): a failed write leaves the pages changed, so the
            // next save writes them again and a refresh does not reload the older version over the edit.
            documentState.recordMathPersisted(pageIds, widgets)
        }
    }
}
