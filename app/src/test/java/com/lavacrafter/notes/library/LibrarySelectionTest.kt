// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import com.lavacrafter.notes.data.HomeLanding
import com.lavacrafter.notes.data.FolderEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class LibrarySelectionTest {
    @Test
    fun homeLandingMapsOnlyToSupportedInitialSelections() {
        assertEquals(HOME_FOLDER_ID, HomeLanding.HOME_FOLDER.toLibrarySelectionId())
        assertEquals(null, HomeLanding.ALL_NOTES.toLibrarySelectionId())
        assertEquals(RECENT_FOLDER_ID, HomeLanding.RECENT_NOTES.toLibrarySelectionId())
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
            libraryBackNavigation(3L, folders, HomeLanding.ALL_NOTES, FolderRootScope.ALL_NOTES),
        )
        assertEquals(
            LibraryBackNavigation.Select(1L),
            libraryBackNavigation(2L, folders, HomeLanding.ALL_NOTES, FolderRootScope.ALL_NOTES),
        )
        assertEquals(
            LibraryBackNavigation.Select(null),
            libraryBackNavigation(1L, folders, HomeLanding.ALL_NOTES, FolderRootScope.ALL_NOTES),
        )
        assertEquals(
            LibraryBackNavigation.Exit,
            libraryBackNavigation(null, folders, HomeLanding.ALL_NOTES, FolderRootScope.ALL_NOTES),
        )
    }

    @Test
    fun rootFolderBackReturnsToTheSyntheticRootItWasEnteredFrom() {
        val folders = listOf(folder(id = 1L, name = "Root"))

        assertEquals(
            LibraryBackNavigation.Select(HOME_FOLDER_ID),
            libraryBackNavigation(1L, folders, HomeLanding.RECENT_NOTES, FolderRootScope.HOME_FOLDER),
        )
        assertEquals(
            LibraryBackNavigation.Select(null),
            libraryBackNavigation(1L, folders, HomeLanding.HOME_FOLDER, FolderRootScope.ALL_NOTES),
        )
    }

    @Test
    fun backReturnsEveryOtherSyntheticScopeToConfiguredLanding() {
        val supportedLandings = listOf(
            HomeLanding.HOME_FOLDER to HOME_FOLDER_ID,
            HomeLanding.ALL_NOTES to null,
            HomeLanding.RECENT_NOTES to RECENT_FOLDER_ID,
        )
        val syntheticScopes = listOf<Long?>(HOME_FOLDER_ID, null, RECENT_FOLDER_ID, TRASH_FOLDER_ID)

        supportedLandings.forEach { (landing, landingSelectionId) ->
            syntheticScopes.forEach { selectedFolderId ->
                val expected = if (selectedFolderId == landingSelectionId) {
                    LibraryBackNavigation.Exit
                } else {
                    LibraryBackNavigation.Select(landingSelectionId)
                }
                assertEquals(
                    "landing=$landing selected=$selectedFolderId",
                    expected,
                    libraryBackNavigation(selectedFolderId, emptyList(), landing, FolderRootScope.HOME_FOLDER),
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
            libraryBackNavigation(1L, folders, HomeLanding.HOME_FOLDER, FolderRootScope.HOME_FOLDER),
        )
        assertEquals(
            LibraryBackNavigation.Select(2L),
            libraryBackNavigation(3L, folders, HomeLanding.HOME_FOLDER, FolderRootScope.HOME_FOLDER),
        )
        assertEquals(
            LibraryBackNavigation.Select(HOME_FOLDER_ID),
            libraryBackNavigation(2L, folders, HomeLanding.HOME_FOLDER, FolderRootScope.HOME_FOLDER),
        )
        assertEquals(
            LibraryBackNavigation.Select(HOME_FOLDER_ID),
            libraryBackNavigation(404L, folders, HomeLanding.HOME_FOLDER, FolderRootScope.HOME_FOLDER),
        )
    }

    private fun folder(id: Long, name: String, parentId: Long? = null): FolderEntity {
        return FolderEntity(id = id, name = name, parentId = parentId)
    }
}
