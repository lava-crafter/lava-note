// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.LibrarySort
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
    fun nameSortOrdersNumbersByValueAndKeepsFoldersFirst() {
        val numbered = listOf(
            noteEntry(id = 10L, title = "10", createdAt = 1L),
            folderEntry(id = 11L, title = "第10章"),
            noteEntry(id = 12L, title = "2", createdAt = 2L),
            folderEntry(id = 13L, title = "第2章"),
            noteEntry(id = 14L, title = "1", createdAt = 3L),
            noteEntry(id = 15L, title = "11", createdAt = 4L),
        )

        assertEquals(
            listOf("第2章", "第10章", "1", "2", "10", "11"),
            numbered.filteredAndSorted(query = "", sort = LibrarySort.NAME).map(LibraryEntryUiModel::title),
        )
    }

    @Test
    fun nameSortKeepsTheRepositoryOrderForIdenticalTitles() {
        val untitled = listOf(12L, 10L, 9L, 2L).map { noteEntry(id = it, title = "Untitled", createdAt = it) }

        assertEquals(
            listOf("note:12", "note:10", "note:9", "note:2"),
            untitled.filteredAndSorted(query = "", sort = LibrarySort.NAME).map(LibraryEntryUiModel::id),
        )
    }

    @Test
    fun recentlyOpenedSortKeepsTheDeliveredOrderAfterFiltering() {
        val recent = listOf(
            noteEntry(id = 7L, title = "Plan B", createdAt = 1L),
            noteEntry(id = 5L, title = "Diary", createdAt = 3L),
            noteEntry(id = 6L, title = "Plan A", createdAt = 2L),
        )

        assertEquals(
            listOf("note:7", "note:5", "note:6"),
            recent.filteredAndSorted(query = "", sort = LibrarySort.RECENTLY_OPENED).map(LibraryEntryUiModel::id),
        )
        assertEquals(
            listOf("note:7", "note:6"),
            recent.filteredAndSorted(query = "plan", sort = LibrarySort.RECENTLY_OPENED).map(LibraryEntryUiModel::id),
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


    @Test
    fun gridCellLayoutUsesTheAdaptiveGridColumnWidths() {
        assertEquals(LibraryGridCellLayout(columns = 1, cellWidth = 328.dp), resolveLibraryGridCellLayout(360.dp, 160.dp))
        assertEquals(
            LibraryGridCellLayout(columns = 3, cellWidth = 181.33333.dp),
            resolveLibraryGridCellLayout(600.dp, 180.dp),
        )
        assertEquals(
            LibraryGridCellLayout(columns = 3, cellWidth = 261.33333.dp),
            resolveLibraryGridCellLayout(840.dp, 220.dp),
        )
        assertEquals(LibraryGridCellLayout(columns = 5, cellWidth = 224.dp), resolveLibraryGridCellLayout(1200.dp, 220.dp))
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

    @Test
    fun recentlyOpenedPutsNeverOpenedNotesLastNewestFirst() {
        fun note(id: Long, createdAt: Long) = LibraryEntryUiModel(
            id = "note:$id", kind = LibraryEntryKind.NOTE, title = "Note $id", createdAt = createdAt, secondaryInfo = null,
            note = com.lavacrafter.notes.data.NoteEntity(id = id, title = "Note $id", folderId = null, createdAt = createdAt),
            contextActions = emptyList(), onOpen = {},
        )
        val notes = listOf(note(1, 10), note(2, 20), note(3, 30), note(4, 40))
        assertEquals(
            listOf("note:1", "note:3", "note:4", "note:2"),
            notes.filteredAndSorted("", LibrarySort.RECENTLY_OPENED, mapOf(1L to 0, 3L to 1)).map { it.id },
        )
        assertEquals("a list in open order stays as it is", notes, notes.filteredAndSorted("", LibrarySort.RECENTLY_OPENED))
    }

    @Test
    fun foldersTakeTwoRowsUntilAllAreAskedFor() {
        assertEquals(8, shownFolderCount(8, columns = 4, showAll = false))
        assertEquals("the eighth place says how many more", 7, shownFolderCount(9, columns = 4, showAll = false))
        assertEquals(9, shownFolderCount(9, columns = 4, showAll = true))
    }

    @Test
    fun aSheetHasThePagesProportions() {
        assertEquals(210f / 297f, libraryPageRatio(null, null), 0.001f)
        assertEquals(210f / 297f, libraryPageRatio(0f, 100f), 0.001f)
        assertEquals(1.5f, libraryPageRatio(300f, 200f), 0.001f)
        assertEquals(0.3f, libraryPageRatio(10f, 1000f), 0.001f)
    }
}
