package com.lavacrafter.notes.canvas.pdf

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

import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.StrokeSelectionState
import com.lavacrafter.notes.canvas.CanvasDocumentState
import com.lavacrafter.notes.canvas.CanvasPersistenceController
import com.lavacrafter.notes.canvas.history.CanvasHistoryRedrawBridge
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.PdfAnnotationSetData
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class PdfAnnotationSetSwitchResult(
    val annotationSets: List<PdfAnnotationSetData>,
    val activeAnnotationSetId: String,
    val pendingOperationCount: Int,
)

internal class CanvasPdfAnnotationSetController(
    private val noteId: Long,
    private val contentRepository: DocumentSource,
    private val documentState: CanvasDocumentState,
    private val historyController: CanvasHistoryController,
    private val historyRedrawBridge: CanvasHistoryRedrawBridge,
    private val selectionController: SelectionController,
    private val strokeSelectionState: StrokeSelectionState,
    private val persistenceController: CanvasPersistenceController,
    private val historyCanvasViewProvider: () -> com.lavacrafter.notes.HistoryCanvasView?,
) {
    private val switchMutex = Mutex()

    suspend fun createAndSwitchTo(name: String): PdfAnnotationSetSwitchResult {
        return switchMutex.withLock {
            persistenceController.compactNow()?.join()
            val created = contentRepository.createPdfAnnotationSet(noteId, name)
            loadAndApply(created.annotationSetId)
        }
    }

    suspend fun switchTo(annotationSetId: String): PdfAnnotationSetSwitchResult? {
        return switchMutex.withLock {
            if (annotationSetId == documentState.activePdfAnnotationSetId) {
                return@withLock null
            }
            persistenceController.compactNow()?.join()
            loadAndApply(annotationSetId)
        }
    }

    suspend fun setVisible(annotationSetId: String, visible: Boolean): List<PdfAnnotationSetData> {
        return switchMutex.withLock {
            val updatedSets = contentRepository.setPdfAnnotationSetVisible(noteId, annotationSetId, visible)
            documentState.pdfAnnotationSets.clear()
            documentState.pdfAnnotationSets.addAll(updatedSets)
            val activeSet = updatedSets.firstOrNull { it.active }
            if (activeSet != null && activeSet.annotationSetId != documentState.activePdfAnnotationSetId) {
                val content = contentRepository.loadPdfAnnotationSetContent(noteId, activeSet.annotationSetId)
                documentState.applyAnnotationSetContent(content, updatedSets)
                persistenceController.setPendingOperationCount(content.pendingOperationCount)
                clearTransientEditState()
            }
            updatedSets
        }
    }

    private suspend fun loadAndApply(annotationSetId: String): PdfAnnotationSetSwitchResult {
        val updatedSets = contentRepository.setActivePdfAnnotationSet(noteId, annotationSetId)
        val activeSetId = updatedSets.firstOrNull { it.active }?.annotationSetId ?: annotationSetId
        val content = contentRepository.loadPdfAnnotationSetContent(noteId, activeSetId)
        documentState.applyAnnotationSetContent(content, updatedSets)
        persistenceController.setPendingOperationCount(content.pendingOperationCount)
        clearTransientEditState()
        return PdfAnnotationSetSwitchResult(
            annotationSets = updatedSets,
            activeAnnotationSetId = content.annotationSetId,
            pendingOperationCount = content.pendingOperationCount,
        )
    }

    private fun clearTransientEditState() {
        historyController.clearHistory()
        selectionController.clearSelection()
        strokeSelectionState.clearSelectedStrokes()
        historyCanvasViewProvider()?.hiddenStrokeIds = emptySet()
        historyRedrawBridge.requestRedraw(reason = "pdf-annotation-set-switch", immediate = true)
    }
}
