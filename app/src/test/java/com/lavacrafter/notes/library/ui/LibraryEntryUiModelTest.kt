package com.lavacrafter.notes.library.ui

import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryEntryUiModelTest {
    @Test
    fun searchFiltersFoldersAndNotesIndependently() {
        val projectResults = entries.filteredAndSorted(query = "project", sort = LibrarySort.NAME)
        val folderOnlyResults = entries.filteredAndSorted(query = "projects", sort = LibrarySort.NAME)
        val noteOnlyResults = entries.filteredAndSorted(query = "ideas", sort = LibrarySort.NAME)
        val noResults = entries.filteredAndSorted(query = "missing", sort = LibrarySort.NAME)

        assertEquals(listOf("folder:1", "note:4"), projectResults.map(LibraryEntryUiModel::id))
        assertEquals(listOf("folder:1"), folderOnlyResults.map(LibraryEntryUiModel::id))
        assertEquals(listOf("note:3"), noteOnlyResults.map(LibraryEntryUiModel::id))
        assertEquals(emptyList<String>(), noResults.map(LibraryEntryUiModel::id))
    }

    @Test
    fun nameSortKeepsEachRenderedPartitionInOrder() {
        val results = entries.filteredAndSorted(query = "", sort = LibrarySort.NAME)

        assertEquals(
            listOf("folder:2", "folder:1", "note:3", "note:4"),
            results.map(LibraryEntryUiModel::id),
        )
    }

    @Test
    fun blankOrWhitespaceQueryReturnsTheCurrentScopeBeforeSorting() {
        assertEquals(
            entries.filteredAndSorted(query = "", sort = LibrarySort.NAME),
            entries.filteredAndSorted(query = "  ", sort = LibrarySort.NAME),
        )
    }

    @Test
    fun createdSortStillAppliesAfterTitleFiltering() {
        val results = entries.filteredAndSorted(query = "project", sort = LibrarySort.CREATED)

        assertEquals(listOf("folder:1", "note:4"), results.map(LibraryEntryUiModel::id))
    }

    @Test
    fun createdSortKeepsFoldersThenOrdersNotesByCreatedTime() {
        val results = entries.filteredAndSorted(query = "", sort = LibrarySort.CREATED)

        assertEquals(
            listOf("folder:1", "folder:2", "note:4", "note:3"),
            results.map(LibraryEntryUiModel::id),
        )
    }

    private companion object {
        val entries = listOf(
            folderEntry(id = 1L, title = "Projects"),
            folderEntry(id = 2L, title = "Archive"),
            noteEntry(id = 3L, title = "Ideas", createdAt = 100L),
            noteEntry(id = 4L, title = "Project plan", createdAt = 200L),
        )

        fun folderEntry(id: Long, title: String) = LibraryEntryUiModel(
            id = "folder:$id",
            kind = LibraryEntryKind.FOLDER,
            title = title,
            createdAt = null,
            secondaryInfo = null,
            folder = FolderEntity(id = id, name = title),
            contextActions = emptyList<LavaContextAction>(),
            onOpen = {},
        )

        fun noteEntry(id: Long, title: String, createdAt: Long) = LibraryEntryUiModel(
            id = "note:$id",
            kind = LibraryEntryKind.NOTE,
            title = title,
            createdAt = createdAt,
            secondaryInfo = null,
            note = NoteEntity(id = id, title = title, createdAt = createdAt, folderId = null),
            contextActions = emptyList<LavaContextAction>(),
            onOpen = {},
        )
    }
}
