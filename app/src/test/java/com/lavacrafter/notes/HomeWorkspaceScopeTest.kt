// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.library.RECENT_FOLDER_ID
import com.lavacrafter.notes.library.TRASH_FOLDER_ID
import com.lavacrafter.notes.workspace.TabId
import com.lavacrafter.notes.workspace.WorkspaceId
import com.lavacrafter.notes.workspace.WorkspaceMetadata
import com.lavacrafter.notes.workspace.WorkspaceState
import com.lavacrafter.notes.workspace.WorkspaceTabState
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeWorkspaceScopeTest {
    private val pinned = workspace("pinned", pinned = true)
    private val recent = workspace("recent")
    private val catalog = listOf(pinned, recent)

    @Test
    fun allNotesContainsOnlyPinnedWorkspaces() {
        assertEquals(listOf(pinned), homeWorkspaceScope(null, catalog))
    }

    @Test
    fun homeFolderContainsOnlyPinnedWorkspaces() {
        assertEquals(listOf(pinned), homeWorkspaceScope(HOME_FOLDER_ID, catalog))
    }

    @Test
    fun recentContainsOnlyUnpinnedWorkspaces() {
        assertEquals(listOf(recent), homeWorkspaceScope(RECENT_FOLDER_ID, catalog))
    }

    @Test
    fun foldersAndTrashContainNoWorkspaces() {
        assertEquals(emptyList<WorkspaceState>(), homeWorkspaceScope(42L, catalog))
        assertEquals(emptyList<WorkspaceState>(), homeWorkspaceScope(TRASH_FOLDER_ID, catalog))
    }

    private fun workspace(id: String, pinned: Boolean = false): WorkspaceState {
        val tabId = TabId("tab-$id")
        return WorkspaceState(
            workspaceId = WorkspaceId(id),
            metadata = WorkspaceMetadata(name = id, isPinned = pinned),
            tabs = mapOf(tabId to WorkspaceTabState(tabId = tabId, noteId = 1L, title = id)),
        )
    }
}
