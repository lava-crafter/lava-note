package com.lavacrafter.notes.workspace

/**
 * Runtime state retained by [WorkspaceViewModel], separate from the immutable workspace model.
 * Sessions exist only for documents and pane/document pairs represented by the current state.
 */
internal class WorkspaceSessionRegistry {
    private val documentStates = mutableMapOf<Long, WorkspaceRetainedDocumentState>()
    private val tabStates = mutableMapOf<TabId, WorkspaceRetainedPaneState>()
    private val workspaceStates = mutableMapOf<WorkspaceId, WorkspaceRetainedWorkspaceState>()

    fun documentState(noteId: Long): WorkspaceRetainedDocumentState =
        documentStates.getOrPut(noteId) { WorkspaceRetainedDocumentState() }

    fun paneState(key: PaneDocumentKey): WorkspaceRetainedPaneState =
        tabStates.getOrPut(key.tabId) { WorkspaceRetainedPaneState() }

    fun tabRuntime(tabId: TabId): WorkspaceRetainedPaneState =
        tabStates.getOrPut(tabId) { WorkspaceRetainedPaneState() }

    fun workspaceRuntime(workspaceId: WorkspaceId): WorkspaceRetainedWorkspaceState =
        workspaceStates.getOrPut(workspaceId) { WorkspaceRetainedWorkspaceState() }

    fun removeBranch(noteId: Long, branchId: String) {
        documentStates[noteId]?.removeBranch(branchId)
    }

    fun prune(state: WorkspaceState) {
        documentStates.keys.retainAll(state.documents.keys)
        tabStates.keys.retainAll(state.tabs.keys)
        workspaceStates.keys.retainAll(setOf(state.workspaceId))
    }

    fun prune(managerState: WorkspaceManagerState) {
        documentStates.keys.retainAll(
            managerState.workspaces.values.flatMap { it.documents.keys }.toSet()
        )
        tabStates.keys.retainAll(
            managerState.workspaces.values.flatMap { it.tabs.keys }.toSet()
        )
        workspaceStates.keys.retainAll(managerState.workspaces.keys)
    }
}

internal class WorkspaceRetainedWorkspaceState
