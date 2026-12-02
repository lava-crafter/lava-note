// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import com.lavacrafter.notes.data.FolderEntity
import org.junit.Assert.*
import org.junit.Test

class NoteBrowserModelTest {
    private val folders = listOf(FolderEntity(1, "Root"), FolderEntity(2, "Nested", 1), FolderEntity(3, "Deep", 2),
        FolderEntity(4, "Trash", deletedAt = 1), FolderEntity(5, "Hidden child", 4))
    private val notes = listOf(BrowserNote("1", "Same", 3), BrowserNote("2", "Same", null),
        BrowserNote("3", "Other", 2), BrowserNote("4", "Trashed folder note", 5), BrowserNote("5", "Orphan", 999))
    private val model = NoteBrowserModel(folders, notes)

    @Test fun searchDisambiguatesSameTitlesWithCompletePaths() {
        val matches = model.search("  saME ")
        assertEquals(listOf("1", "2"), matches.map { it.id })
        assertEquals("Root / Nested / Deep", model.path(matches[0]))
        assertEquals("", model.path(matches[1]))
    }
    @Test fun notesUseNaturalTitleOrder() {
        val numbered = NoteBrowserModel(emptyList(), listOf("10", "2", "1", "第10章", "第2章").mapIndexed { index, title ->
            BrowserNote("${index + 1}", title, null)
        })
        assertEquals(listOf("1", "2", "10", "第2章", "第10章"), numbered.notes.map { it.title })
    }
    @Test fun identicalTitlesFallBackToNumericIdOrder() {
        val same = NoteBrowserModel(emptyList(), listOf("10", "9", "2").map { BrowserNote(it, "Untitled", null) })
        assertEquals(listOf("2", "9", "10"), same.notes.map { it.id })
    }
    @Test fun unavailableLocationsAreExcludedIncludingDeletedAncestors() {
        assertEquals(setOf("1", "2", "3"), model.notes.map { it.id }.toSet())
        assertEquals(listOf(1L, 2L, 3L), model.tree.map { it.folder.id })
    }
    @Test fun currentNoteExpandsItsEntireAncestorChain() {
        assertEquals(setOf(1L, 2L, 3L), model.ancestors("1"))
        assertTrue(model.ancestors("missing").isEmpty())
    }
    @Test fun recentUsesOpenOrderAndFiltersMissingObjects() {
        assertEquals(listOf("3", "1", "2"), model.recent(listOf(999, 3, 1, 3, 4, 2)).map { it.id })
    }
    @Test fun recentShowsEightValidObjectsAfterFiltering() {
        val many = NoteBrowserModel(emptyList(), (1..30).map { BrowserNote("$it", "$it", null) })
        assertEquals((20L downTo 13L).map { it.toString() }, many.recent(listOf(999L) + (20L downTo 1L)).map { it.id })
    }
    @Test fun activationPromotesExistingNoteAndBoundsStoredHistory() {
        assertEquals(listOf(2L, 3L, 1L), updatedRecentNoteIds(listOf(3, 2, 1, 2), 2))
        val ids = updatedRecentNoteIds((130L downTo 1L).toList(), 131)
        assertEquals(RECENT_OPENED_HISTORY_LIMIT, ids.size)
        assertEquals((131L downTo 32L).toList(), ids)
    }
}
