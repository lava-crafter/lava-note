package com.lavacrafter.notes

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
}
