package com.lavacrafter.notes.workspace

import com.lavacrafter.notes.canvas.CanvasDocumentState
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.session.CanvasDocumentLoadCoordinator
import com.lavacrafter.notes.canvas.history.CanvasHistoryCoordinator
import com.lavacrafter.notes.canvas.history.CanvasHistoryState
import com.lavacrafter.notes.math.MathPaneViewportState
import com.lavacrafter.notes.math.MathWorkspacePageSession
import com.lavacrafter.notes.canvas.viewport.PreciseViewportPosition

/** Logical state retained by the Activity ViewModel; it deliberately owns no View. */
internal class WorkspaceRetainedDocumentState {
    private val branchDocumentStates = mutableMapOf<String, CanvasDocumentState>()
    private val branchLoadCoordinators = mutableMapOf<String, CanvasDocumentLoadCoordinator>()
    private val branchHistories = mutableMapOf<String, CanvasHistoryState>()
    private val mathWorkspaceSessions = mutableMapOf<Pair<Long, Long>, MathWorkspacePageSession>()
    val historyCoordinator = CanvasHistoryCoordinator()

    fun branchDocumentState(branchId: String): CanvasDocumentState =
        branchDocumentStates.getOrPut(branchId) { CanvasDocumentState(branchId) }

    fun loadCoordinator(branchId: String): CanvasDocumentLoadCoordinator =
        branchLoadCoordinators.getOrPut(branchId) { CanvasDocumentLoadCoordinator() }

    fun historyState(branchId: String): CanvasHistoryState =
        branchHistories.getOrPut(branchId) {
            historyCoordinator.register(branchId, CanvasHistoryState())
        }

    fun mathWorkspaceSession(workspaceId: Long, pageId: Long): MathWorkspacePageSession =
        mathWorkspaceSessions.getOrPut(workspaceId to pageId) { MathWorkspacePageSession() }

    fun removeBranch(branchId: String) {
        branchDocumentStates.remove(branchId)
        branchLoadCoordinators.remove(branchId)
        branchHistories.remove(branchId)
        historyCoordinator.clearBranch(branchId)
    }
}

/** Pane/document view state retained independently from the shared document. */
internal class WorkspaceRetainedPaneState {
    val canvasUiState = CanvasUiState(initialSavedCanvasPageHeight = null)
    var readingEntryViewport: PreciseViewportPosition? = null
    private val mathViewports = mutableMapOf<Triple<Long, Long, Long>, MathPaneViewportState>()

    fun canvasViewportPositionForPersistence(): PreciseViewportPosition =
        readingEntryViewport ?: canvasUiState.preciseViewportPosition()

    fun mathViewport(noteId: Long, workspaceId: Long, pageId: Long): MathPaneViewportState =
        mathViewports.getOrPut(Triple(noteId, workspaceId, pageId)) { MathPaneViewportState() }
}
