// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.library.ui.pathText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySearchTest {
    private val folders = listOf(
        FolderEntity(id = 1, name = "Physics"), FolderEntity(id = 2, name = "Waves", parentId = 1),
        FolderEntity(id = 3, name = "Wave plates", parentId = 2), FolderEntity(id = 4, name = "Cooking"),
    )
    private val library = LibraryContents(
        folders,
        listOf(note(10, "Wave equation", 3), note(11, "waves at home", null), note(12, "Soup", 4), note(13, "Wave in physics", 1)),
    )

    private fun note(id: Long, title: String, folderId: Long?) = NoteEntity(id = id, title = title, folderId = folderId)

    private fun LibraryContents.ids() = folders.map { it.id } to notes.map { it.id }

    @Test
    fun namesMatchInAnyCaseAndWithoutTheSpacesAround() {
        assertEquals(listOf(2L, 3L) to listOf(10L, 11L, 13L), library.matching(" WAVE ").ids())
        assertEquals(emptyList<Long>() to emptyList<Long>(), library.matching("nothing").ids())
    }

    @Test
    fun aFolderIsSearchedWithEverythingBelowButWithoutItself() {
        assertEquals(listOf(2L, 3L) to listOf(10L, 13L), library.below(1).ids())
        assertEquals(listOf(3L) to listOf(10L), library.below(2).matching("wave").ids())
        assertEquals(emptyList<Long>() to emptyList<Long>(), library.below(99).ids())
    }

    @Test
    fun aPathGoesFromTheTopLevelToTheFolder() {
        val hierarchy = FolderHierarchy(folders)
        assertEquals("Home", hierarchy.pathText("Home", null))
        assertEquals("Home / Physics / Waves / Wave plates", hierarchy.pathText("Home", 3))
        assertEquals("a folder that is gone", "Home", hierarchy.pathText("Home", 99))
    }

    /** The search runs again with every letter. */
    @Test
    fun aLargeLibraryIsSearchedQuickly() {
        val many = LibraryContents(folders, (1L..5_000L).map { note(it, "Lecture $it on something with a long name", it % 5) })
        many.below(1).matching("4999")
        val started = System.nanoTime()
        repeat(10) { assertEquals(1, many.matching("Lecture 4999").notes.size) }
        val millis = (System.nanoTime() - started) / 10_000_000
        assertTrue("$millis ms for one search", millis < 100)
    }
}
