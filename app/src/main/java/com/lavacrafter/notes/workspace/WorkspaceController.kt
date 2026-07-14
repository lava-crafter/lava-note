package com.lavacrafter.notes.workspace

class WorkspaceController(initialState: WorkspaceState = WorkspaceState()) {
    var state: WorkspaceState = initialState
        private set

    private var nextPaneOrdinal = initialState.panes.keys
        .mapNotNull { it.value.removePrefix("pane-").toIntOrNull() }
        .maxOrNull()?.plus(1) ?: 1

    fun openNote(
        noteId: Long,
        title: String? = null,
        targetPaneId: PaneId = state.focusedPaneId,
    ): OpenNoteResult {
        val pane = state.panes[targetPaneId] ?: return OpenNoteResult.MaxDocuments
        if (noteId in pane.tabs) {
            activate(targetPaneId, noteId)
            return OpenNoteResult.Activated
        }
        if (noteId !in state.documents && state.documents.size >= MAX_OPEN_DOCUMENTS) {
            return OpenNoteResult.MaxDocuments
        }
        val document = state.documents[noteId] ?: WorkspaceDocument(noteId, title ?: "笔记 $noteId")
        state = state.copy(
            documents = state.documents + (noteId to document),
            panes = state.panes + (targetPaneId to pane.copy(tabs = pane.tabs + noteId, activeNoteId = noteId)),
            viewStates = state.viewStates + (PaneDocumentKey(targetPaneId, noteId) to PaneDocumentViewState()),
            focusedPaneId = targetPaneId,
        )
        return OpenNoteResult.Opened
    }

    fun openNoteInFocusedPane(noteId: Long, title: String? = null): OpenNoteResult =
        openNote(noteId, title, state.focusedPaneId)

    fun updateDocumentTitle(noteId: Long, title: String) {
        val document = state.documents[noteId] ?: return
        state = state.copy(documents = state.documents + (noteId to document.copy(title = title)))
    }

    fun focusPane(paneId: PaneId): Boolean {
        if (paneId !in state.panes) return false
        if (state.focusedPaneId == paneId) return false
        state = state.copy(focusedPaneId = paneId)
        return true
    }

    fun activate(paneId: PaneId, noteId: Long): Boolean {
        val pane = state.panes[paneId] ?: return false
        if (noteId !in pane.tabs) return false
        state = state.copy(
            panes = state.panes + (paneId to pane.copy(activeNoteId = noteId)),
            focusedPaneId = paneId,
        )
        return true
    }

    fun activateTab(tab: WorkspaceTabRef): Boolean = activate(tab.paneId, tab.noteId)

    fun setTabBarCollapsed(collapsed: Boolean) {
        state = state.copy(isTabBarCollapsed = collapsed)
    }

    fun updateViewState(
        paneId: PaneId,
        noteId: Long,
        transform: (PaneDocumentViewState) -> PaneDocumentViewState,
    ) {
        val key = PaneDocumentKey(paneId, noteId)
        val current = state.viewStates[key] ?: return
        state = state.copy(viewStates = state.viewStates + (key to transform(current)))
    }

    fun switchPaneBranch(paneId: PaneId, noteId: Long, branchId: String): Boolean {
        val key = PaneDocumentKey(paneId, noteId)
        val viewState = state.viewStates[key] ?: return false
        state = state.copy(viewStates = state.viewStates + (key to viewState.copy(activeBranchId = branchId, branchInitialized = true)))
        return true
    }

    fun initializePaneBranch(paneId: PaneId, noteId: Long, branchId: String): Boolean {
        val key = PaneDocumentKey(paneId, noteId)
        val viewState = state.viewStates[key] ?: return false
        if (viewState.branchInitialized) return false
        state = state.copy(
            viewStates = state.viewStates + (key to viewState.copy(activeBranchId = branchId, branchInitialized = true)),
        )
        return true
    }

    fun replaceDeletedBranch(noteId: Long, deletedBranchId: String, fallbackBranchId: String) {
        val updated = state.viewStates.mapValues { (key, viewState) ->
            if (key.noteId == noteId && viewState.activeBranchId == deletedBranchId) {
                viewState.copy(activeBranchId = fallbackBranchId, branchInitialized = true)
            } else viewState
        }
        state = state.copy(viewStates = updated)
    }

    fun splitPaneWithNote(
        paneId: PaneId,
        direction: SplitDirection,
        noteId: Long,
        title: String? = null,
    ): PaneId? {
        if (direction !in state.layout.allowedSplitDirections(paneId)) return null
        if (noteId !in state.documents && state.documents.size >= MAX_OPEN_DOCUMENTS) return null
        val newPaneId = generatePaneId()
        val updatedLayout = state.layout.replacePaneWithSplit(paneId, direction, newPaneId) ?: return null
        if (!updatedLayout.validateLayoutInvariants()) return null
        val document = state.documents[noteId] ?: WorkspaceDocument(noteId, title ?: "笔记 $noteId")
        val colorSlot = (0 until MAX_VISIBLE_PANES).first { slot -> state.panes.values.none { it.colorSlot == slot } }
        state = state.copy(
            documents = state.documents + (noteId to document),
            panes = state.panes + (newPaneId to WorkspacePaneState(newPaneId, listOf(noteId), noteId, colorSlot)),
            viewStates = state.viewStates + (PaneDocumentKey(newPaneId, noteId) to PaneDocumentViewState()),
            layout = updatedLayout,
            focusedPaneId = newPaneId,
        )
        return newPaneId
    }

    fun allowedDropTargets(paneId: PaneId, noteId: Long): Set<SplitDirection> {
        if (noteId !in state.documents && state.documents.size >= MAX_OPEN_DOCUMENTS) return emptySet()
        return state.layout.allowedSplitDirections(paneId)
    }

    fun updateSplitRatio(path: WorkspaceLayoutPath, ratio: Float) {
        state = state.copy(layout = state.layout.updateSplitRatio(path, ratio))
    }

    fun closeTab(tab: WorkspaceTabRef): Boolean = closeTab(tab.paneId, tab.noteId)

    fun closeTab(paneId: PaneId, noteId: Long): Boolean {
        val pane = state.panes[paneId] ?: return false
        val index = pane.tabs.indexOf(noteId)
        if (index < 0) return false
        val remaining = pane.tabs.toMutableList().also { it.removeAt(index) }
        val nextActive = remaining.getOrNull(index) ?: remaining.lastOrNull()
        val key = PaneDocumentKey(paneId, noteId)
        state = state.copy(
            panes = state.panes + (paneId to pane.copy(tabs = remaining, activeNoteId = nextActive)),
            viewStates = state.viewStates - key,
        )
        if (remaining.isEmpty() && state.panes.size > 1) removePane(paneId)
        releaseUnreferencedDocument(noteId)
        return true
    }

    fun closeFocusedTab(): Boolean {
        val pane = state.panes[state.focusedPaneId] ?: return false
        return pane.activeNoteId?.let { closeTab(pane.paneId, it) } ?: false
    }

    fun removePane(paneId: PaneId): Boolean {
        if (state.panes.size <= 1 || paneId !in state.panes) return false
        val removedPane = state.panes.getValue(paneId)
        val layout = state.layout.removePaneAndCollapseParent(paneId) ?: return false
        val panes = state.panes - paneId
        val focusedPaneId = if (state.focusedPaneId == paneId) {
            layout.leafPaneIdsInVisualOrder().first()
        } else state.focusedPaneId
        state = state.copy(
            panes = panes,
            viewStates = state.viewStates.filterKeys { it.paneId != paneId },
            layout = layout,
            focusedPaneId = focusedPaneId,
        )
        removedPane.tabs.forEach(::releaseUnreferencedDocument)
        return true
    }

    fun closeWorkspace() {
        state = WorkspaceState(isTabBarCollapsed = state.isTabBarCollapsed)
    }

    fun orderedTabsForGlobalBar(): List<WorkspaceTabRef> = state.layout
        .leafPaneIdsInVisualOrder()
        .flatMap { paneId -> state.panes[paneId].orEmptyTabs().map { WorkspaceTabRef(paneId, it) } }

    fun validateStateInvariants(): Boolean {
        val layoutPanes = state.layout.leafPaneIdsInVisualOrder().toSet()
        return state.layout.validateLayoutInvariants() &&
            layoutPanes == state.panes.keys &&
            state.focusedPaneId in state.panes &&
            state.panes.values.all { pane ->
                pane.tabs.distinct().size == pane.tabs.size &&
                    (pane.activeNoteId == null || pane.activeNoteId in pane.tabs)
            } &&
            state.documents.keys == state.panes.values.flatMap { it.tabs }.toSet() &&
            state.viewStates.keys.all { key -> key.paneId in state.panes && key.noteId in state.panes.getValue(key.paneId).tabs }
    }

    private fun generatePaneId(): PaneId {
        while (PaneId("pane-$nextPaneOrdinal") in state.panes) nextPaneOrdinal += 1
        return PaneId("pane-${nextPaneOrdinal++}")
    }

    private fun releaseUnreferencedDocument(noteId: Long) {
        if (state.panes.values.any { noteId in it.tabs }) return
        state = state.copy(documents = state.documents - noteId)
    }

    private fun WorkspacePaneState?.orEmptyTabs(): List<Long> = this?.tabs.orEmpty()
}
