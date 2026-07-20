package com.lavacrafter.notes.workspace

/** Pure multi-workspace model coordinator. Persistence/runtime attachment is handled in later layers. */
internal class WorkspaceManagerController(
    initialState: WorkspaceManagerState = WorkspaceManagerState(null, emptyMap()),
) {
    var state: WorkspaceManagerState = initialState.normalized()
        private set

    fun createWorkspace(name: String = "Workspace"): WorkspaceId {
        var id = WorkspaceId.random()
        while (id in state.workspaces) id = WorkspaceId.random()
        val workspace = WorkspaceState(
            workspaceId = id,
            metadata = WorkspaceMetadata(name = name),
            workspaceOrderKey = (state.workspaces.values.maxOfOrNull { it.workspaceOrderKey } ?: -1L) + 1L,
        )
        state = state.copy(
            activeWorkspaceId = id,
            workspaces = state.workspaces + (id to workspace),
        ).normalized()
        return id
    }

    fun activateWorkspace(workspaceId: WorkspaceId): Boolean {
        val workspace = state.workspaces[workspaceId] ?: return false
        if (state.activeWorkspaceId == workspaceId) return false
        val now = System.currentTimeMillis()
        state = state.copy(
            activeWorkspaceId = workspaceId,
            workspaces = state.workspaces + (
                workspaceId to workspace.copy(
                    metadata = workspace.metadata.copy(lastActivatedAtUtcMillis = now, updatedAtUtcMillis = now),
                )
            ),
        ).normalized()
        return true
    }

    fun openNote(
        workspaceId: WorkspaceId,
        noteId: Long,
        targetPaneId: PaneId = ROOT_PANE_ID,
        mode: OpenNoteMode = OpenNoteMode.ActivateExisting,
    ): OpenNoteResult {
        val workspace = state.workspaces[workspaceId] ?: return OpenNoteResult.MaxDocuments
        val pane = workspace.panes[targetPaneId] ?: return OpenNoteResult.MaxDocuments
        val activatesExisting = mode == OpenNoteMode.ActivateExisting &&
            pane.tabIds.any { workspace.tabs[it]?.noteId == noteId }
        if (!activatesExisting && state.globalTabCount >= MAX_OPEN_TABS) return OpenNoteResult.MaxDocuments
        val controller = WorkspaceController(workspace)
        val result = controller.openNote(noteId, targetPaneId = targetPaneId, mode = mode)
        replaceWorkspace(controller.state)
        return result
    }

    fun duplicate(tab: WorkspaceTabRef): WorkspaceTabRef? {
        if (state.globalTabCount >= MAX_OPEN_TABS) return null
        val workspace = state.workspaces[tab.workspaceId] ?: return null
        val controller = WorkspaceController(workspace)
        val duplicate = controller.duplicateTab(tab) ?: return null
        replaceWorkspace(controller.state)
        return duplicate
    }

    fun close(tab: WorkspaceTabRef): Boolean {
        val workspace = state.workspaces[tab.workspaceId] ?: return false
        val controller = WorkspaceController(workspace)
        if (!controller.closeTab(tab)) return false
        replaceWorkspace(controller.state)
        return true
    }

    fun orderedWorkspaces(): List<WorkspaceState> {
        val active = state.activeWorkspaceId
        return state.workspaces.values.sortedWith(
            compareByDescending<WorkspaceState> { it.workspaceId == active }
                .thenByDescending { it.metadata.lastActivatedAtUtcMillis }
                .thenBy { it.workspaceOrderKey },
        )
    }

    private fun replaceWorkspace(workspace: WorkspaceState) {
        state = state.copy(workspaces = state.workspaces + (workspace.workspaceId to workspace)).normalized()
    }

    private fun WorkspaceManagerState.normalized(): WorkspaceManagerState = copy(
        activeWorkspaceId = activeWorkspaceId?.takeIf(workspaces::containsKey),
        globalTabCount = workspaces.values.sumOf { it.tabs.size },
    )
}
