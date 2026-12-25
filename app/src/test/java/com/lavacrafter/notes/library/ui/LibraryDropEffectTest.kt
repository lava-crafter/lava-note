// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.library.FolderHierarchy
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryDropEffectTest {
    /** Folders 1 to 10, each in the one before; 20 is apart and holds 21. */
    private val folders = (1L..10L).map { FolderEntity(id = it, name = "$it", parentId = if (it == 1L) null else it - 1) } +
        FolderEntity(id = 20, name = "20") + FolderEntity(id = 21, name = "21", parentId = 20)
    private val hierarchy = FolderHierarchy(folders)

    private fun folderOnto(id: Long, target: Long?) =
        libraryDropEffect(LibraryDragItem.Folder(folders.single { it.id == id }), LibraryDropTarget.Folder(target), hierarchy)

    private fun notesOnto(from: Set<Long?>, target: Long?) =
        libraryDropEffect(LibraryDragItem.Notes(setOf(1), from, "Note"), LibraryDropTarget.Folder(target), hierarchy)

    @Test
    fun aFolderNeitherGoesIntoItselfNorTooDeep() {
        assertEquals(LibraryDropEffect.REFUSED, folderOnto(1, 1))
        assertEquals(LibraryDropEffect.REFUSED, folderOnto(1, 5))
        assertEquals("ten levels already", LibraryDropEffect.REFUSED, folderOnto(21, 10))
        assertEquals("with what it holds", LibraryDropEffect.REFUSED, folderOnto(20, 9))
        assertEquals(LibraryDropEffect.MOVES, folderOnto(20, 8))
        assertEquals(LibraryDropEffect.MOVES, folderOnto(21, 9))
    }

    @Test
    fun whatIsThereAlreadyStays() {
        assertEquals(LibraryDropEffect.STAYS, folderOnto(21, 20))
        assertEquals(LibraryDropEffect.STAYS, folderOnto(20, null))
        assertEquals(LibraryDropEffect.MOVES, folderOnto(21, null))
        assertEquals(LibraryDropEffect.STAYS, notesOnto(setOf(20), 20))
        assertEquals("some of them move", LibraryDropEffect.MOVES, notesOnto(setOf(20, 21), 20))
        assertEquals(LibraryDropEffect.MOVES, notesOnto(setOf(null), 10))
    }

    @Test
    fun trashTakesEverything() {
        val folder = LibraryDragItem.Folder(folders.first())
        assertEquals(LibraryDropEffect.MOVES, libraryDropEffect(folder, LibraryDropTarget.Trash, hierarchy))
    }
}
