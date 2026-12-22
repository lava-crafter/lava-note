// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import com.lavacrafter.notes.data.HomeLanding
import com.lavacrafter.notes.data.FolderEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class LibrarySelectionTest {
    @Test
    fun homeStartsAtHomeFolderOrAllNotesNeverAtRecent() {
        assertEquals(HOME_FOLDER_ID, HomeLanding.HOME_FOLDER.toHomeRootSelectionId())
        assertEquals(null, HomeLanding.ALL_NOTES.toHomeRootSelectionId())
        // Recent is its own destination now; home starts at Home Folder then.
        assertEquals(HOME_FOLDER_ID, HomeLanding.RECENT_NOTES.toHomeRootSelectionId())
        assertEquals(FolderRootScope.HOME_FOLDER, HomeLanding.RECENT_NOTES.toFolderRootScope())
        assertEquals(FolderRootScope.ALL_NOTES, HomeLanding.ALL_NOTES.toFolderRootScope())
    }

    @Test
    fun onlySelectNavigationHandlesBackInsideTheLibrary() {
        assertEquals(true, LibraryBackNavigation.Select(HOME_FOLDER_ID).handlesBackInLibrary())
        assertEquals(false, LibraryBackNavigation.Exit.handlesBackInLibrary())
        assertEquals(false, LibraryBackNavigation.Pending.handlesBackInLibrary())
    }

    @Test
    fun backNavigatesUpFolderHierarchyBeforeReturningToFolderRootScope() {
        val folders = listOf(
            folder(id = 1L, name = "Root"),
            folder(id = 2L, name = "Child", parentId = 1L),
            folder(id = 3L, name = "Grandchild", parentId = 2L),
        )

        assertEquals(
            LibraryBackNavigation.Select(2L),
            libraryBackNavigation(3L, folders, null, FolderRootScope.ALL_NOTES),
        )
        assertEquals(
            LibraryBackNavigation.Select(1L),
            libraryBackNavigation(2L, folders, null, FolderRootScope.ALL_NOTES),
        )
        assertEquals(
            LibraryBackNavigation.Select(null),
            libraryBackNavigation(1L, folders, null, FolderRootScope.ALL_NOTES),
        )
        assertEquals(
            LibraryBackNavigation.Exit,
            libraryBackNavigation(null, folders, null, FolderRootScope.ALL_NOTES),
        )
    }

    @Test
    fun rootFolderBackReturnsToTheSyntheticRootItWasEnteredFrom() {
        val folders = listOf(folder(id = 1L, name = "Root"))

        assertEquals(
            LibraryBackNavigation.Select(HOME_FOLDER_ID),
            libraryBackNavigation(1L, folders, HOME_FOLDER_ID, FolderRootScope.HOME_FOLDER),
        )
        assertEquals(
            LibraryBackNavigation.Select(null),
            libraryBackNavigation(1L, folders, HOME_FOLDER_ID, FolderRootScope.ALL_NOTES),
        )
    }

    @Test
    fun backReturnsEveryOtherSyntheticScopeToTheRoot() {
        val roots = listOf<Long?>(HOME_FOLDER_ID, null)
        val syntheticScopes = listOf<Long?>(HOME_FOLDER_ID, null, TRASH_FOLDER_ID)

        roots.forEach { root ->
            syntheticScopes.forEach { selectedFolderId ->
                val expected = if (selectedFolderId == root) {
                    LibraryBackNavigation.Exit
                } else {
                    LibraryBackNavigation.Select(root)
                }
                assertEquals(
                    "root=$root selected=$selectedFolderId",
                    expected,
                    libraryBackNavigation(selectedFolderId, emptyList(), root, FolderRootScope.HOME_FOLDER),
                )
            }
        }
    }

    @Test
    fun malformedFolderHierarchyStillConvergesToLanding() {
        val folders = listOf(
            folder(id = 1L, name = "Orphan", parentId = 999L),
            folder(id = 2L, name = "Cycle A", parentId = 3L),
            folder(id = 3L, name = "Cycle B", parentId = 2L),
        )

        assertEquals(
            LibraryBackNavigation.Select(HOME_FOLDER_ID),
            libraryBackNavigation(1L, folders, HOME_FOLDER_ID, FolderRootScope.HOME_FOLDER),
        )
        assertEquals(
            LibraryBackNavigation.Select(2L),
            libraryBackNavigation(3L, folders, HOME_FOLDER_ID, FolderRootScope.HOME_FOLDER),
        )
        assertEquals(
            LibraryBackNavigation.Select(HOME_FOLDER_ID),
            libraryBackNavigation(2L, folders, HOME_FOLDER_ID, FolderRootScope.HOME_FOLDER),
        )
        assertEquals(
            LibraryBackNavigation.Select(HOME_FOLDER_ID),
            libraryBackNavigation(404L, folders, HOME_FOLDER_ID, FolderRootScope.HOME_FOLDER),
        )
    }

    private fun folder(id: Long, name: String, parentId: Long? = null): FolderEntity {
        return FolderEntity(id = id, name = name, parentId = parentId)
    }
}
