package com.lavacrafter.notes.canvas

import android.util.Log
import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.StrokeSelectionState
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.data.NoteLoadResult

internal data class CanvasLoadResult(
    val savedCanvasWidth: Float?,
    val savedCanvasHeight: Float?,
    val savedCanvasPageHeight: Float?,
    val pendingOperationCount: Int,
    val previewMissing: Boolean,
    val contentLoaded: Boolean,
)

internal class CanvasLoadController(
    private val noteId: Long,
    private val noteDao: NoteDao,
    private val contentRepository: DocumentSource,
    private val documentState: CanvasDocumentState,
    private val historyController: CanvasHistoryController,
    private val historyRedrawScheduler: HistoryRedrawScheduler,
    private val selectionController: SelectionController,
    private val strokeSelectionState: StrokeSelectionState,
    private val persistenceController: CanvasPersistenceController,
    private val currentBranchId: () -> String,
    private val historyCanvasViewProvider: () -> com.lavacrafter.notes.HistoryCanvasView?,
) {
    suspend fun loadNote(): CanvasLoadResult {
        val noteEntity = noteDao.getNoteById(noteId)
        val savedCanvasWidth = noteEntity?.canvasWidth
        val savedCanvasHeight = noteEntity?.canvasHeight
        val savedCanvasPageHeight = noteEntity?.canvasPageHeight

        val (loadResult, contentLoaded) = try {
            contentRepository.loadNote(noteId, currentBranchId()) to true
        } catch (t: Throwable) {
            if (t is java.util.concurrent.CancellationException) {
                throw t
            }
            Log.e("CanvasScreen", "loadNote failed noteId=$noteId", t)
            NoteLoadResult(strokes = emptyList(), mathWidgets = emptyList(), pageContents = emptyList(), imageObjects = emptyList(), pendingOperationCount = 0) to false
        }

        documentState.applyLoadResult(loadResult)
        historyController.clearHistory()
        selectionController.clearSelection()
        strokeSelectionState.clearSelectedStrokes()
        historyCanvasViewProvider()?.hiddenStrokeIds = emptySet()
        historyRedrawScheduler.flushNow("load-note")
        persistenceController.setPendingOperationCount(loadResult.pendingOperationCount)

        return CanvasLoadResult(
            savedCanvasWidth = savedCanvasWidth,
            savedCanvasHeight = savedCanvasHeight,
            savedCanvasPageHeight = savedCanvasPageHeight,
            pendingOperationCount = loadResult.pendingOperationCount,
            previewMissing = noteEntity?.previewPath == null,
            contentLoaded = contentLoaded,
        )
    }
}
