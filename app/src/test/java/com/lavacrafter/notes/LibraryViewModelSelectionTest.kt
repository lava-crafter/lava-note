package com.lavacrafter.notes

import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.library.RECENT_FOLDER_ID
import com.lavacrafter.notes.library.TRASH_FOLDER_ID
import com.lavacrafter.notes.data.HomeLanding
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryViewModelSelectionTest {
    @Test
    fun selectedFolderAfterDeletionClearsDeletedDescendantSelection() {
        assertEquals(
            null,
            selectedFolderAfterDeletion(
                selectedFolderId = 3L,
                deletedFolderIds = setOf(1L, 2L, 3L),
            ),
        )
    }

    @Test
    fun selectedFolderAfterDeletionKeepsUnrelatedSelection() {
        assertEquals(
            9L,
            selectedFolderAfterDeletion(
                selectedFolderId = 9L,
                deletedFolderIds = setOf(1L, 2L, 3L),
            ),
        )
    }

    @Test
    fun selectedFolderAfterDeletionKeepsNullSelection() {
        assertEquals(
            null,
            selectedFolderAfterDeletion(
                selectedFolderId = null,
                deletedFolderIds = setOf(1L, 2L, 3L),
            ),
        )
    }

    @Test
    fun selectedFolderAfterDeletionKeepsSyntheticSelections() {
        setOf(HOME_FOLDER_ID, RECENT_FOLDER_ID, TRASH_FOLDER_ID).forEach { selection ->
            assertEquals(
                selection,
                selectedFolderAfterDeletion(
                    selectedFolderId = selection,
                    deletedFolderIds = setOf(1L, 2L, 3L),
                ),
            )
        }
    }

    @Test
    fun initialLandingSelectsTheConfiguredScopeUntilTheUserSelectsOne() {
        assertEquals(
            HOME_FOLDER_ID,
            selectionAfterInitialLanding(
                currentSelection = HOME_FOLDER_ID,
                hasExplicitSelection = false,
                landing = HomeLanding.HOME_FOLDER,
            ),
        )
        assertEquals(
            null,
            selectionAfterInitialLanding(
                currentSelection = HOME_FOLDER_ID,
                hasExplicitSelection = false,
                landing = HomeLanding.ALL_NOTES,
            ),
        )
        assertEquals(
            RECENT_FOLDER_ID,
            selectionAfterInitialLanding(
                currentSelection = HOME_FOLDER_ID,
                hasExplicitSelection = false,
                landing = HomeLanding.RECENT_NOTES,
            ),
        )
        assertEquals(
            42L,
            selectionAfterInitialLanding(
                currentSelection = 42L,
                hasExplicitSelection = true,
                landing = HomeLanding.RECENT_NOTES,
            ),
        )
    }
}
