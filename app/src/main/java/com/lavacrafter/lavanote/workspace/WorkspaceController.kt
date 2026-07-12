package com.lavacrafter.notes.workspace

class WorkspaceController(initialState: WorkspaceState = WorkspaceState()) {
    var state: WorkspaceState = initialState
        private set

    fun openNote(noteId: Long, title: String? = null, targetPaneId: PaneId = ROOT_PANE_ID): OpenNoteResult {
        val pane = state.panes[targetPaneId] ?: return OpenNoteResult.MaxDocuments
        if (noteId in pane.tabs) {
            state = state.copy(
                panes = state.panes + (targetPaneId to pane.copy(activeNoteId = noteId)),
                focusedPaneId = targetPaneId,
            )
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

    fun updateDocumentTitle(noteId: Long, title: String) {
        val document = state.documents[noteId] ?: return
        state = state.copy(documents = state.documents + (noteId to document.copy(title = title)))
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

    fun setTabBarCollapsed(paneId: PaneId, collapsed: Boolean) {
        val pane = state.panes[paneId] ?: return
        state = state.copy(panes = state.panes + (paneId to pane.copy(isTabBarCollapsed = collapsed)))
    }

    fun updateViewState(paneId: PaneId, noteId: Long, transform: (PaneDocumentViewState) -> PaneDocumentViewState) {
        val key = PaneDocumentKey(paneId, noteId)
        val current = state.viewStates[key] ?: return
        state = state.copy(viewStates = state.viewStates + (key to transform(current)))
    }

    fun closeTab(paneId: PaneId, noteId: Long): Boolean {
        val pane = state.panes[paneId] ?: return false
        val index = pane.tabs.indexOf(noteId)
        if (index < 0) return false
        val document = state.documents[noteId] ?: return false
        val key = PaneDocumentKey(paneId, noteId)
        val remaining = pane.tabs.toMutableList().also { it.removeAt(index) }
        val nextActive = remaining.getOrNull(index) ?: remaining.lastOrNull()
        val referencedElsewhere = state.panes.any { (otherPaneId, otherPane) ->
            otherPaneId != paneId && noteId in otherPane.tabs
        }
        val snapshot = ClosedTabSnapshot(
            paneId = paneId,
            originalIndex = index,
            noteId = noteId,
            viewState = state.viewStates[key] ?: PaneDocumentViewState(),
            document = document,
        )
        state = state.copy(
            documents = if (referencedElsewhere) state.documents else state.documents - noteId,
            panes = state.panes + (paneId to pane.copy(tabs = remaining, activeNoteId = nextActive)),
            viewStates = state.viewStates - key,
            recentlyClosed = snapshot,
        )
        return true
    }

    fun restoreRecentlyClosed(): Boolean {
        val snapshot = state.recentlyClosed ?: return false
        val pane = state.panes[snapshot.paneId] ?: return false
        if (snapshot.noteId !in state.documents && state.documents.size >= MAX_OPEN_DOCUMENTS) return false
        if (snapshot.noteId in pane.tabs) {
            state = state.copy(
                panes = state.panes + (snapshot.paneId to pane.copy(activeNoteId = snapshot.noteId)),
                recentlyClosed = null,
            )
            return true
        }
        val tabs = pane.tabs.toMutableList().also {
            it.add(snapshot.originalIndex.coerceIn(0, it.size), snapshot.noteId)
        }
        state = state.copy(
            documents = state.documents + (snapshot.noteId to snapshot.document),
            panes = state.panes + (snapshot.paneId to pane.copy(tabs = tabs, activeNoteId = snapshot.noteId)),
            viewStates = state.viewStates + (PaneDocumentKey(snapshot.paneId, snapshot.noteId) to snapshot.viewState),
            focusedPaneId = snapshot.paneId,
            recentlyClosed = null,
        )
        return true
    }

    fun dismissRecentlyClosed() {
        state = state.copy(recentlyClosed = null)
    }
}
