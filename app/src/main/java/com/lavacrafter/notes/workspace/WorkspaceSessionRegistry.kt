package com.lavacrafter.notes.workspace

/**
 * Runtime state retained by [WorkspaceViewModel], separate from the immutable workspace model.
 * Sessions exist only for documents and pane/document pairs represented by the current state.
 */
internal class WorkspaceSessionRegistry {
    private val documentStates = mutableMapOf<Long, WorkspaceRetainedDocumentState>()
    private val paneStates = mutableMapOf<PaneDocumentKey, WorkspaceRetainedPaneState>()

    fun documentState(noteId: Long): WorkspaceRetainedDocumentState =
        documentStates.getOrPut(noteId) { WorkspaceRetainedDocumentState() }

    fun paneState(key: PaneDocumentKey): WorkspaceRetainedPaneState =
        paneStates.getOrPut(key) { WorkspaceRetainedPaneState() }

    fun removeBranch(noteId: Long, branchId: String) {
        documentStates[noteId]?.removeBranch(branchId)
    }

    fun prune(state: WorkspaceState) {
        documentStates.keys.retainAll(state.documents.keys)
        paneStates.keys.retainAll(state.viewStates.keys)
    }
}
