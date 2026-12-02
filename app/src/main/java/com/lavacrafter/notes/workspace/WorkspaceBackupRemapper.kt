// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace

internal object WorkspaceBackupRemapper {
    fun remap(state: WorkspaceState, noteIdMap: Map<Long, Long>): WorkspaceState? {
        val survivingTabs = state.tabs.values.filter { it.noteId in noteIdMap }
        if (survivingTabs.isEmpty()) return null
        val tabIdMap = survivingTabs.associate { it.tabId to TabId.random() }
        val remappedTabs = survivingTabs.associate { tab ->
            val newTabId = tabIdMap.getValue(tab.tabId)
            newTabId to tab.copy(
                tabId = newTabId,
                noteId = noteIdMap.getValue(tab.noteId),
                availability = WorkspaceTabAvailability.Available,
            )
        }
        val panes = state.panes.values.mapNotNull { pane ->
            val ids = pane.tabIds.mapNotNull(tabIdMap::get)
            if (ids.isEmpty()) null else pane.paneId to pane.copy(
                tabIds = ids,
                activeTabId = pane.activeTabId?.let(tabIdMap::get)?.takeIf(ids::contains) ?: ids.first(),
            )
        }.toMap()
        if (panes.isEmpty()) return null
        var layout = state.layout
        (layout.leafPaneIdsInVisualOrder().toSet() - panes.keys).forEach { paneId ->
            layout = layout.removePaneAndCollapseParent(paneId) ?: layout
        }
        val documents = remappedTabs.values.groupBy { it.noteId }.mapValues { (noteId, tabs) ->
            WorkspaceDocument(noteId, tabs.first().title)
        }
        return state.copy(
            workspaceId = WorkspaceId.random(),
            metadata = state.metadata.foregroundSafeUpdatedAt(),
            tabs = remappedTabs,
            documents = documents,
            panes = panes,
            layout = layout,
            focusedPaneId = state.focusedPaneId.takeIf(panes::containsKey) ?: panes.keys.first(),
            isTabBarCollapsed = false,
        )
    }

    private fun WorkspaceMetadata.foregroundSafeUpdatedAt(): WorkspaceMetadata = copy(
        isPinned = true,
        updatedAtUtcMillis = System.currentTimeMillis(),
        lastActivatedAtUtcMillis = System.currentTimeMillis(),
    )
}
