package com.lavacrafter.notes.canvas

import android.util.Log
import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.StrokeSelectionState
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.CanvasHistoryRedrawBridge
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.data.NoteLoadResult
import com.lavacrafter.notes.data.resolvedCanvasConfig
import com.lavacrafter.notes.model.CanvasConfig

internal data class CanvasLoadResult(
    val canvasConfig: CanvasConfig?,
    val savedCanvasWidth: Float?,
    val savedCanvasHeight: Float?,
    val savedCanvasPageHeight: Float?,
    val pendingOperationCount: Int,
)

internal class CanvasLoadController(
    private val noteId: Long,
    private val noteDao: NoteDao,
    private val contentRepository: DocumentSource,
    private val documentState: CanvasDocumentState,
    private val historyController: CanvasHistoryController,
    private val historyRedrawBridge: CanvasHistoryRedrawBridge,
    private val selectionController: SelectionController,
    private val strokeSelectionState: StrokeSelectionState,
    private val persistenceController: CanvasPersistenceController,
    private val historyCanvasViewProvider: () -> com.lavacrafter.notes.HistoryCanvasView?,
) {
    suspend fun loadNote(): CanvasLoadResult {
        val noteEntity = noteDao.getNoteById(noteId)
        val canvasConfig = noteEntity?.resolvedCanvasConfig()
        val savedCanvasWidth = noteEntity?.canvasWidth
        val savedCanvasHeight = noteEntity?.canvasHeight
        val savedCanvasPageHeight = noteEntity?.canvasPageHeight

        val loadResult = try {
            contentRepository.loadNote(noteId)
        } catch (t: Throwable) {
            if (t is java.util.concurrent.CancellationException) {
                throw t
            }
            Log.e("CanvasScreen", "loadNote failed noteId=$noteId", t)
            NoteLoadResult(strokes = emptyList(), mathWidgets = emptyList(), pageContents = emptyList(), imageObjects = emptyList(), pendingOperationCount = 0)
        }

        documentState.applyLoadResult(loadResult)
        historyController.clearHistory()
        selectionController.clearSelection()
        strokeSelectionState.clearSelectedStrokes()
        historyCanvasViewProvider()?.hiddenStrokeIds = emptySet()
        historyRedrawBridge.requestRedraw(reason = "load-note", immediate = true)
        persistenceController.setPendingOperationCount(loadResult.pendingOperationCount)

        return CanvasLoadResult(
            canvasConfig = canvasConfig,
            savedCanvasWidth = savedCanvasWidth,
            savedCanvasHeight = savedCanvasHeight,
            savedCanvasPageHeight = savedCanvasPageHeight,
            pendingOperationCount = loadResult.pendingOperationCount,
        )
    }
}
