package com.lavacrafter.notes.workspace

import com.lavacrafter.notes.canvas.CanvasDocumentState
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.session.CanvasDocumentLoadCoordinator
import com.lavacrafter.notes.canvas.history.CanvasHistoryCoordinator
import com.lavacrafter.notes.canvas.history.CanvasHistoryState
import com.lavacrafter.notes.math.MathPaneViewportState
import com.lavacrafter.notes.math.MathWorkspacePageSession
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Logical state retained by the Activity ViewModel; it deliberately owns no View. */
internal class WorkspaceRetainedDocumentState {
    private val branchDocumentStates = mutableMapOf<String, CanvasDocumentState>()
    private val branchLoadCoordinators = mutableMapOf<String, CanvasDocumentLoadCoordinator>()
    private val mathWorkspaceSessions = mutableMapOf<Pair<Long, Long>, MathWorkspacePageSession>()
    val historyCoordinator = CanvasHistoryCoordinator()

    fun branchDocumentState(branchId: String): CanvasDocumentState =
        branchDocumentStates.getOrPut(branchId) { CanvasDocumentState(branchId) }

    fun loadCoordinator(branchId: String): CanvasDocumentLoadCoordinator =
        branchLoadCoordinators.getOrPut(branchId) { CanvasDocumentLoadCoordinator() }

    fun mathWorkspaceSession(workspaceId: Long, pageId: Long): MathWorkspacePageSession =
        mathWorkspaceSessions.getOrPut(workspaceId to pageId) { MathWorkspacePageSession() }

    fun removeBranch(branchId: String) {
        branchDocumentStates.remove(branchId)
        branchLoadCoordinators.remove(branchId)
        historyCoordinator.clearBranch(branchId)
    }
}

/** Pane/document view state retained independently from the shared document. */
internal class WorkspaceRetainedPaneState {
    val canvasUiState = CanvasUiState(initialSavedCanvasPageHeight = null)
    private val histories = mutableMapOf<String, CanvasHistoryState>()
    private val mathViewports = mutableMapOf<Triple<Long, Long, Long>, MathPaneViewportState>()
    var sidebarDragSourceRetained by mutableStateOf(false)

    fun historyState(branchId: String, coordinator: CanvasHistoryCoordinator): CanvasHistoryState =
        histories.getOrPut(branchId) {
            coordinator.register(branchId, CanvasHistoryState())
        }

    fun mathViewport(noteId: Long, workspaceId: Long, pageId: Long): MathPaneViewportState =
        mathViewports.getOrPut(Triple(noteId, workspaceId, pageId)) { MathPaneViewportState() }
}
