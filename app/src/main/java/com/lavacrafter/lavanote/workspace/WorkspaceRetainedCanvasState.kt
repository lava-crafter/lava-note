package com.lavacrafter.notes.workspace

import com.lavacrafter.notes.canvas.CanvasDocumentState
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.session.CanvasDocumentLoadCoordinator

/** Logical state retained by the Activity ViewModel; it deliberately owns no View. */
internal class WorkspaceRetainedDocumentState {
    val canvasDocumentState = CanvasDocumentState()
    val loadCoordinator = CanvasDocumentLoadCoordinator()
}

/** Pane/document view state retained independently from the shared document. */
internal class WorkspaceRetainedPaneState {
    val canvasUiState = CanvasUiState(initialSavedCanvasPageHeight = null)
}
