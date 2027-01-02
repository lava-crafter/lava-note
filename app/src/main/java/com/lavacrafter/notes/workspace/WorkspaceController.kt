// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace

class WorkspaceController(
    initialState: WorkspaceState = WorkspaceState(),
    private val tabIdFactory: () -> TabId = TabId::random,
) {
    var state: WorkspaceState = initialState
        private set

    private var nextPaneOrdinal = initialState.panes.keys
        .mapNotNull { it.value.removePrefix("pane-").toIntOrNull() }
        .maxOrNull()?.plus(1) ?: 1

    fun openNote(
        noteId: Long,
        title: String? = null,
        targetPaneId: PaneId = state.focusedPaneId,
        mode: OpenNoteMode = OpenNoteMode.ActivateExisting,
    ): OpenNoteResult {
        val pane = state.panes[targetPaneId] ?: return OpenNoteResult.MaxDocuments
        val existingTabId = tabOfNote(targetPaneId, noteId)
        if (mode == OpenNoteMode.ActivateExisting && existingTabId != null) {
            activate(targetPaneId, existingTabId)
            return OpenNoteResult.Activated
        }
        if (state.tabs.size >= MAX_OPEN_TABS) return OpenNoteResult.MaxDocuments

        val tabId = uniqueTabId()
        val resolvedTitle = title ?: state.documents[noteId]?.title ?: "笔记 $noteId"
        val tab = WorkspaceTabState(
            tabId = tabId,
            noteId = noteId,
            title = resolvedTitle,
            tabOrderKey = nextTabOrderKey(),
        )
        state = state.copy(
            tabs = state.tabs + (tabId to tab),
            documents = state.documents + (noteId to WorkspaceDocument(noteId, resolvedTitle)),
            panes = state.panes + (targetPaneId to pane.copy(tabIds = pane.tabIds + tabId, activeTabId = tabId)),
            focusedPaneId = targetPaneId,
        )
        return OpenNoteResult.Opened
    }

    fun openNoteInFocusedPane(noteId: Long, title: String? = null): OpenNoteResult =
        openNote(noteId, title, state.focusedPaneId)

    fun createNewTab(noteId: Long, title: String? = null, targetPaneId: PaneId = state.focusedPaneId): OpenNoteResult =
        openNote(noteId, title, targetPaneId, OpenNoteMode.CreateNewTab)

    fun duplicateTab(source: WorkspaceTabRef): WorkspaceTabRef? {
        if (state.tabs.size >= MAX_OPEN_TABS || source.workspaceId != state.workspaceId) return null
        val pane = state.panes[source.paneId] ?: return null
        val sourceTab = state.tabs[source.tabId] ?: return null
        if (source.tabId !in pane.tabIds) return null
        val newTabId = uniqueTabId()
        val insertionIndex = pane.tabIds.indexOf(source.tabId) + 1
        val reordered = pane.tabIds.toMutableList().apply { add(insertionIndex, newTabId) }
        val duplicate = sourceTab.copy(tabId = newTabId, tabOrderKey = nextTabOrderKey())
        state = state.copy(
            tabs = state.tabs + (newTabId to duplicate),
            panes = state.panes + (pane.paneId to pane.copy(tabIds = reordered, activeTabId = newTabId)),
            focusedPaneId = pane.paneId,
        )
        return tabRef(pane.paneId, duplicate)
    }

    fun updateDocumentTitle(noteId: Long, title: String) {
        val document = state.documents[noteId] ?: return
        state = state.copy(
            documents = state.documents + (noteId to document.copy(title = title)),
            tabs = state.tabs.mapValues { (_, tab) -> if (tab.noteId == noteId) tab.copy(title = title) else tab },
        )
    }

    fun updateTabAvailability(tabId: TabId, availability: WorkspaceTabAvailability) {
        val tab = state.tabs[tabId] ?: return
        state = state.copy(tabs = state.tabs + (tabId to tab.copy(availability = availability)))
    }

    fun focusPane(paneId: PaneId): Boolean {
        if (paneId !in state.panes || state.focusedPaneId == paneId) return false
        state = state.copy(focusedPaneId = paneId)
        return true
    }

    fun activate(paneId: PaneId, tabId: TabId): Boolean {
        val pane = state.panes[paneId] ?: return false
        if (tabId !in pane.tabIds) return false
        state = state.copy(
            panes = state.panes + (paneId to pane.copy(activeTabId = tabId)),
            focusedPaneId = paneId,
        )
        return true
    }

    fun activate(paneId: PaneId, noteId: Long): Boolean {
        val tabId = tabOfNote(paneId, noteId) ?: return false
        return activate(paneId, tabId)
    }

    fun activateTab(tab: WorkspaceTabRef): Boolean =
        tab.workspaceId == state.workspaceId && activate(tab.paneId, tab.tabId)

    /**
     * Shows a tab in the focused pane. One that another pane shows stays there and gets the focus;
     * so no pane loses the tab it shows, and none becomes empty.
     */
    fun showInFocusedPane(tab: WorkspaceTabRef): Boolean {
        if (tab.workspaceId != state.workspaceId) return false
        val source = state.panes[tab.paneId]?.takeIf { tab.tabId in it.tabIds } ?: return false
        val target = state.panes.getValue(state.focusedPaneId)
        if (source.paneId == target.paneId || source.activeTabId == tab.tabId) return activate(source.paneId, tab.tabId)
        state = state.copy(
            panes = state.panes + (source.paneId to source.copy(tabIds = source.tabIds - tab.tabId)) +
                (target.paneId to target.withTabShown(tab.tabId)),
        )
        return true
    }

    /** Adds a tab taken from another workspace to the focused pane and shows it. */
    fun showExistingTabInFocusedPane(tab: WorkspaceTabState): Boolean {
        if (tab.tabId in state.tabs || state.tabs.size >= MAX_OPEN_TABS) return false
        val target = state.panes.getValue(state.focusedPaneId)
        state = state.copy(
            tabs = state.tabs + (tab.tabId to tab.copy(tabOrderKey = nextTabOrderKey())),
            documents = state.documents + (tab.noteId to WorkspaceDocument(tab.noteId, tab.title)),
            panes = state.panes + (target.paneId to target.withTabShown(tab.tabId)),
        )
        return true
    }

    /** [tabId] next to the tab shown so far. */
    private fun WorkspacePaneState.withTabShown(tabId: TabId): WorkspacePaneState =
        copy(tabIds = tabIds.toMutableList().apply { add(tabIds.indexOf(activeTabId) + 1, tabId) }, activeTabId = tabId)

    /**
     * Moves a tab within its pane without changing the active tab or pane focus.
     *
     * [targetIndex] is interpreted after the source tab has been removed, which keeps drag
     * insertion at either end of the strip unambiguous.
     */
    fun reorderTab(tab: WorkspaceTabRef, targetIndex: Int): Boolean {
        if (tab.workspaceId != state.workspaceId) return false
        val pane = state.panes[tab.paneId] ?: return false
        val sourceIndex = pane.tabIds.indexOf(tab.tabId)
        if (sourceIndex < 0) return false

        val reordered = pane.tabIds.toMutableList().apply { removeAt(sourceIndex) }
        val insertionIndex = targetIndex.coerceIn(0, reordered.size)
        if (insertionIndex == sourceIndex) return false
        reordered.add(insertionIndex, tab.tabId)
        state = state.copy(panes = state.panes + (pane.paneId to pane.copy(tabIds = reordered)))
        return true
    }

    fun updateViewState(tabId: TabId, transform: (PaneDocumentViewState) -> PaneDocumentViewState) {
        val tab = state.tabs[tabId] ?: return
        state = state.copy(tabs = state.tabs + (tabId to tab.copy(persistedViewState = transform(tab.persistedViewState))))
    }

    fun updateViewState(paneId: PaneId, noteId: Long, transform: (PaneDocumentViewState) -> PaneDocumentViewState) {
        val tabId = tabOfNote(paneId, noteId) ?: return
        updateViewState(tabId, transform)
    }

    /** Every tab of [noteId] showing its canvas re-reads its math (embeds follow their sources). */
    fun refreshCanvasMath(noteId: Long): Boolean {
        val stale = state.tabs.filterValues { it.noteId == noteId && it.persistedViewState.destination is PaneDestination.Canvas }
        if (stale.isEmpty()) return false
        state = state.copy(tabs = state.tabs + stale.mapValues { (_, tab) ->
            tab.copy(persistedViewState = tab.persistedViewState.let { it.copy(mathRefreshToken = it.mathRefreshToken + 1) })
        })
        return true
    }

    fun switchPaneBranch(paneId: PaneId, noteId: Long, branchId: String): Boolean =
        updatePaneNoteBranch(paneId, noteId) { it.copy(activeBranchId = branchId, branchInitialized = true) }

    fun initializePaneBranch(paneId: PaneId, noteId: Long, branchId: String): Boolean {
        val tabId = state.panes[paneId]?.activeTabId ?: return false
        val tab = state.tabs[tabId]?.takeIf { it.noteId == noteId } ?: return false
        if (tab.persistedViewState.branchInitialized) return false
        updateViewState(tabId) { it.copy(activeBranchId = branchId, branchInitialized = true) }
        return true
    }

    fun replaceDeletedBranch(noteId: Long, deletedBranchId: String, fallbackBranchId: String) {
        state = state.copy(
            tabs = state.tabs.mapValues { (_, tab) ->
                if (tab.noteId == noteId && tab.persistedViewState.activeBranchId == deletedBranchId) {
                    tab.copy(persistedViewState = tab.persistedViewState.copy(activeBranchId = fallbackBranchId, branchInitialized = true))
                } else tab
            }
        )
    }

    fun splitPaneWithNote(paneId: PaneId, direction: SplitDirection, noteId: Long, title: String? = null): PaneId? {
        if (direction !in state.layout.allowedSplitDirections(paneId) || state.tabs.size >= MAX_OPEN_TABS) return null
        val newPaneId = generatePaneId()
        val updatedLayout = state.layout.replacePaneWithSplit(paneId, direction, newPaneId) ?: return null
        if (!updatedLayout.validateLayoutInvariants()) return null
        val tabId = uniqueTabId()
        val resolvedTitle = title ?: state.documents[noteId]?.title ?: "笔记 $noteId"
        val tab = WorkspaceTabState(tabId, noteId, resolvedTitle, tabOrderKey = nextTabOrderKey())
        val colorSlot = (0 until MAX_VISIBLE_PANES).first { slot -> state.panes.values.none { it.colorSlot == slot } }
        state = state.copy(
            tabs = state.tabs + (tabId to tab),
            documents = state.documents + (noteId to WorkspaceDocument(noteId, resolvedTitle)),
            panes = state.panes + (newPaneId to WorkspacePaneState(newPaneId, listOf(tabId), tabId, colorSlot)),
            layout = updatedLayout,
            focusedPaneId = newPaneId,
        )
        return newPaneId
    }

    fun splitPaneWithExistingTab(
        paneId: PaneId,
        direction: SplitDirection,
        tab: WorkspaceTabState,
    ): PaneId? {
        if (direction !in state.layout.allowedSplitDirections(paneId) || tab.tabId in state.tabs) return null
        val newPaneId = generatePaneId()
        val updatedLayout = state.layout.replacePaneWithSplit(paneId, direction, newPaneId) ?: return null
        if (!updatedLayout.validateLayoutInvariants()) return null
        val colorSlot = (0 until MAX_VISIBLE_PANES).first { slot -> state.panes.values.none { it.colorSlot == slot } }
        state = state.copy(
            tabs = state.tabs + (tab.tabId to tab.copy(tabOrderKey = nextTabOrderKey())),
            documents = state.documents + (tab.noteId to WorkspaceDocument(tab.noteId, tab.title)),
            panes = state.panes + (newPaneId to WorkspacePaneState(newPaneId, listOf(tab.tabId), tab.tabId, colorSlot)),
            layout = updatedLayout,
            focusedPaneId = newPaneId,
        )
        return newPaneId
    }

    fun allowedDropTargets(paneId: PaneId, noteId: Long): Set<SplitDirection> {
        if (state.tabs.size >= MAX_OPEN_TABS) return emptySet()
        return state.layout.allowedSplitDirections(paneId)
    }

    fun updateSplitRatio(path: WorkspaceLayoutPath, ratio: Float) {
        state = state.copy(layout = state.layout.updateSplitRatio(path, ratio))
    }

    fun closeTab(tab: WorkspaceTabRef): Boolean =
        tab.workspaceId == state.workspaceId && closeTab(tab.paneId, tab.tabId)

    fun closeTab(paneId: PaneId, tabId: TabId): Boolean {
        val pane = state.panes[paneId] ?: return false
        val index = pane.tabIds.indexOf(tabId)
        if (index < 0) return false
        val removedNoteId = state.tabs[tabId]?.noteId ?: return false
        val remaining = pane.tabIds.toMutableList().also { it.removeAt(index) }
        val nextActive = remaining.getOrNull(index) ?: remaining.lastOrNull()
        state = state.copy(
            tabs = state.tabs - tabId,
            panes = state.panes + (paneId to pane.copy(tabIds = remaining, activeTabId = nextActive)),
        )
        if (remaining.isEmpty() && state.panes.size > 1) removePane(paneId)
        releaseUnreferencedDocument(removedNoteId)
        return true
    }

    fun closeTab(paneId: PaneId, noteId: Long): Boolean {
        val tabId = tabOfNote(paneId, noteId) ?: return false
        return closeTab(paneId, tabId)
    }

    fun closeFocusedTab(): Boolean {
        val pane = state.panes[state.focusedPaneId] ?: return false
        return pane.activeTabId?.let { closeTab(pane.paneId, it) } ?: false
    }

    fun removePane(paneId: PaneId): Boolean {
        if (state.panes.size <= 1 || paneId !in state.panes) return false
        val removedPane = state.panes.getValue(paneId)
        val removedNoteIds = removedPane.tabIds.mapNotNull { state.tabs[it]?.noteId }
        val layout = state.layout.removePaneAndCollapseParent(paneId) ?: return false
        val panes = state.panes - paneId
        state = state.copy(
            tabs = state.tabs - removedPane.tabIds.toSet(),
            panes = panes,
            layout = layout,
            focusedPaneId = if (state.focusedPaneId == paneId) layout.leafPaneIdsInVisualOrder().first() else state.focusedPaneId,
        )
        removedNoteIds.forEach(::releaseUnreferencedDocument)
        return true
    }

    fun orderedTabsForGlobalBar(): List<WorkspaceTabRef> = state.layout
        .leafPaneIdsInVisualOrder()
        .flatMap { paneId -> state.panes[paneId]?.tabIds.orEmpty().mapNotNull { state.tabs[it]?.let { tab -> tabRef(paneId, tab) } } }

    fun validateStateInvariants(): Boolean {
        val layoutPanes = state.layout.leafPaneIdsInVisualOrder().toSet()
        val paneTabIds = state.panes.values.flatMap { it.tabIds }
        return state.layout.validateLayoutInvariants() &&
            layoutPanes == state.panes.keys &&
            state.focusedPaneId in state.panes &&
            paneTabIds.distinct().size == paneTabIds.size &&
            state.panes.values.all { pane -> pane.activeTabId == null || pane.activeTabId in pane.tabIds } &&
            state.tabs.keys == paneTabIds.toSet() &&
            state.documents.keys == state.tabs.values.map { it.noteId }.toSet()
    }

    /** A pane can hold two tabs of one note: the one it shows is meant, if it is one of them. */
    private fun tabOfNote(paneId: PaneId, noteId: Long): TabId? {
        val pane = state.panes[paneId] ?: return null
        return (listOfNotNull(pane.activeTabId) + pane.tabIds).firstOrNull { state.tabs[it]?.noteId == noteId }
    }

    private fun updatePaneNoteBranch(
        paneId: PaneId,
        noteId: Long,
        transform: (PaneDocumentViewState) -> PaneDocumentViewState,
    ): Boolean {
        val tabId = state.panes[paneId]?.activeTabId ?: return false
        val tab = state.tabs[tabId]?.takeIf { it.noteId == noteId } ?: return false
        updateViewState(tabId, transform)
        return true
    }

    private fun tabRef(paneId: PaneId, tab: WorkspaceTabState) =
        WorkspaceTabRef(state.workspaceId, paneId, tab.tabId, tab.noteId)

    private fun nextTabOrderKey(): Long = (state.tabs.values.maxOfOrNull { it.tabOrderKey } ?: -1L) + 1L

    private fun uniqueTabId(): TabId {
        var candidate = tabIdFactory()
        while (candidate in state.tabs) candidate = tabIdFactory()
        return candidate
    }

    private fun generatePaneId(): PaneId {
        while (PaneId("pane-$nextPaneOrdinal") in state.panes) nextPaneOrdinal += 1
        return PaneId("pane-${nextPaneOrdinal++}")
    }

    private fun releaseUnreferencedDocument(noteId: Long) {
        if (state.tabs.values.any { it.noteId == noteId }) return
        state = state.copy(documents = state.documents - noteId)
    }
}
