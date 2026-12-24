// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.tasks.TaskTargetLifecycle
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Undo puts back what is still where the action left it, and nothing else. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryUndoTest {
    private lateinit var database: AppDatabase
    private lateinit var repository: LibraryRepository
    private lateinit var notesRoot: File
    private var time = 1_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        notesRoot = File(context.cacheDir, "undo-${System.nanoTime()}")
        repository = LibraryRepository(
            noteDao = database.noteDao(), contentFileStore = NoteContentFileStore(context, notesRoot),
            appPreferences = AppPreferences(context), database = database, targetLifecycle = TaskTargetLifecycle(database),
            now = { time++ },
        )
    }

    @After
    fun tearDown() {
        database.close()
        notesRoot.deleteRecursively()
    }

    @Test
    fun movedNotesGoBackToTheirOwnFolders() = runBlocking {
        val a = folder("A"); val b = folder("B"); val target = folder("Target")
        val inA = note(a); val inB = note(b); val atRoot = note(null); val there = note(target)
        val undo = repository.moveNotes(setOf(inA, inB, atRoot, there), target)
        assertEquals("the note that was there did not move", setOf(inA, inB, atRoot), undo.from.keys)
        assertEquals(3, repository.undo(undo))
        assertEquals(listOf(a, b, null, target), listOf(inA, inB, atRoot, there).map { get(it).folderId })
        assertEquals("only once", 0, repository.undo(undo))
    }

    @Test
    fun notesChangedSinceStayWhereTheyAre() = runBlocking {
        val a = folder("A"); val target = folder("Target"); val later = folder("Later")
        val moved = note(a); val trashed = note(a); val deleted = note(a); val untouched = note(a)
        val undo = repository.moveNotes(setOf(moved, trashed, deleted, untouched), target)
        repository.moveNote(get(moved), later)
        repository.deleteNote(get(trashed))
        repository.deleteNote(get(deleted)); repository.permanentlyDeleteNote(deleted)
        repository.renameNote(untouched, "Renamed")
        assertEquals(1, repository.undo(undo))
        assertEquals(later, get(moved).folderId)
        assertEquals(target, get(trashed).folderId)
        assertNotNull(get(trashed).deletedAt)
        assertEquals("Renamed" to a, get(untouched).let { it.title to it.folderId })
    }

    @Test
    fun aNoteWhoseFolderIsGoneGoesToTheTopLevel() = runBlocking {
        val a = folder("A"); val target = folder("Target")
        val moved = note(a); val trashed = note(a)
        val move = repository.moveNotes(setOf(moved), target)
        val trash = repository.trashNotes(setOf(trashed))
        repository.trashFolder(a)
        assertEquals(1, repository.undo(move))
        assertEquals(1, repository.undo(trash))
        assertNull(get(moved).folderId)
        assertNull(get(trashed).folderId)
        assertNull(get(trashed).deletedAt)
    }

    @Test
    fun onlyNotesFromTheSameDeletionComeBack() = runBlocking {
        val first = note(null); val second = note(null)
        val undo = requireNotNull(repository.deleteNote(get(first)))
        repository.trashNotes(setOf(second))
        repository.restoreNote(get(first))
        repository.trashNotes(setOf(first))
        assertEquals("it was restored and deleted again", 0, repository.undo(undo))
        assertNotNull(get(first).deletedAt)
        assertNotNull(get(second).deletedAt)
    }

    @Test
    fun aMovedFolderGoesBackUnlessItsOldPlaceIsNowInsideIt() = runBlocking {
        val a = folder("A"); val b = folder("B"); val moved = folder("Moved", a)
        val undo = (repository.moveFolder(moved, b) as FolderMoveResult.Moved).undo
        assertEquals(1, repository.undo(undo))
        assertEquals(a, database.noteDao().getFolderById(moved)?.parentId)

        val again = (repository.moveFolder(moved, null) as FolderMoveResult.Moved).undo
        repository.moveFolder(a, moved)
        assertEquals(0, repository.undo(again))
        assertNull(database.noteDao().getFolderById(moved)?.parentId)
        assertEquals(FolderMoveResult.NotAllowed, repository.moveFolder(moved, a))
        assertEquals(FolderMoveResult.Unchanged, repository.moveFolder(moved, null))
    }

    @Test
    fun aDeletedFolderComesBackWithWhatWentWithIt() = runBlocking {
        val a = folder("A"); val child = folder("Child", a)
        val inside = note(child); val before = note(child)
        repository.deleteNote(get(before))
        val undo = requireNotNull(repository.trashFolder(a)).undo
        assertNull("already deleted", repository.trashFolder(a))
        assertEquals(1, repository.undo(undo))
        assertNull(database.noteDao().getFolderById(child)?.deletedAt)
        assertNull(get(inside).deletedAt)
        assertNotNull("deleted before the folder", get(before).deletedAt)
    }

    /** Eight folders inside each other, and a folder with a chain of five in it that is in Trash. */
    private suspend fun deepPlaceAndFolderWithTrash(): Pair<Long, Long> {
        var deepest = folder("Level 1")
        repeat(7) { deepest = folder("Level ${it + 2}", deepest) }
        val moved = folder("Moved")
        val trashed = folder("Trashed", moved)
        var inside = trashed
        repeat(4) { inside = folder("Trashed ${it + 2}", inside) }
        requireNotNull(repository.trashFolder(trashed))
        return deepest to moved
    }

    @Test
    fun foldersInTrashDoNotKeepAMovedFolderFromGoingBack() = runBlocking {
        val (deepest, moved) = deepPlaceAndFolderWithTrash()
        repository.moveFolder(moved, deepest) as FolderMoveResult.Moved
        val undo = (repository.moveFolder(moved, null) as FolderMoveResult.Moved).undo
        assertEquals(1, repository.undo(undo))
        assertEquals(deepest, database.noteDao().getFolderById(moved)?.parentId)
    }

    @Test
    fun foldersThatStayInTrashDoNotKeepADeletedFolderFromItsOldPlace() = runBlocking {
        val (deepest, moved) = deepPlaceAndFolderWithTrash()
        repository.moveFolder(moved, deepest) as FolderMoveResult.Moved
        val undo = requireNotNull(repository.trashFolder(moved)).undo
        assertEquals(1, repository.undo(undo))
        val restored = requireNotNull(database.noteDao().getFolderById(moved))
        assertNull(restored.deletedAt)
        assertEquals(deepest, restored.parentId)
    }

    private suspend fun folder(name: String, parent: Long? = null) = database.noteDao().insertFolder(FolderEntity(name = name, parentId = parent))
    private suspend fun note(folder: Long?) = repository.createNote("Note", folder)
    private suspend fun get(id: Long): NoteEntity = requireNotNull(database.noteDao().getNoteById(id))
}
