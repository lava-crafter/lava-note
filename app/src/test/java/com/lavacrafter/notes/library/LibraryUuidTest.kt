// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import androidx.room.Room
import androidx.room.RoomDatabase
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.tasks.RoomTaskStore
import com.lavacrafter.notes.data.tasks.TaskSchema
import com.lavacrafter.notes.data.tasks.TaskTargetLifecycle
import com.lavacrafter.notes.data.tasks.libraryTargetResolvers
import com.lavacrafter.notes.references.ObjectIdentity
import com.lavacrafter.notes.references.ObjectKinds
import com.lavacrafter.notes.references.TargetAvailability
import com.lavacrafter.notes.tasks.domain.NewTask
import com.lavacrafter.notes.tasks.domain.TaskLinkInput
import com.lavacrafter.notes.tasks.domain.TaskLinkRoles
import com.lavacrafter.notes.tasks.domain.TaskRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/** A note or folder keeps its UUID for its whole life; a copy is a new object with a new one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryUuidTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var database: AppDatabase
    private lateinit var notesRoot: File
    private lateinit var repository: LibraryRepository
    private val dao get() = database.noteDao()

    @Before fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) { TaskSchema.initialize(db) }
            }).allowMainThreadQueries().build()
        notesRoot = Files.createTempDirectory("library-uuid").toFile()
        repository = LibraryRepository(dao, NoteContentFileStore(context, notesRoot), AppPreferences(context), database,
            TaskTargetLifecycle(database))
    }

    @After fun tearDown() {
        database.close()
        notesRoot.deleteRecursively()
    }

    private suspend fun uuidOf(noteId: Long) = dao.getNoteById(noteId)!!.uuid
    private fun tasks() = TaskRepository(RoomTaskStore(database), targets = libraryTargetResolvers(dao))

    @Test fun renameMoveTrashAndRestoreKeepTheUuid() = runBlocking {
        val folder = dao.insertFolder(FolderEntity(name = "Folder"))
        val noteId = repository.createNote("Note", null)
        val uuid = uuidOf(noteId)
        val folderUuid = dao.getFolderById(folder)!!.uuid
        repository.renameNote(dao.getNoteById(noteId)!!, "Renamed")
        repository.moveNote(noteId, folder)
        repository.deleteFolderSubtree(folder)
        repository.restoreFolderSubtree(folder)
        repository.deleteNote(dao.getNoteById(noteId)!!)
        repository.restoreNote(dao.getNoteById(noteId)!!)
        repository.editFolder(folder, "Renamed folder", "work", "#D32F2F")
        assertEquals(uuid, uuidOf(noteId))
        assertEquals(folderUuid, dao.getFolderById(folder)!!.uuid)
        assertEquals(ObjectIdentity(ObjectKinds.NOTE, uuid), repository.noteIdentity(noteId))
    }

    @Test fun copiesGetNewUuidsAndLeaveTheOriginalsInPlace() = runBlocking {
        val parent = dao.insertFolder(FolderEntity(name = "Parent"))
        val child = dao.insertFolder(FolderEntity(name = "Child", parentId = parent))
        val noteId = repository.createNote("Note", child)
        val original = dao.getNoteById(noteId)!!

        repository.duplicateNote(original)
        repository.copyNoteToFolder(original, null)
        val folderCopy = repository.duplicateFolder(parent)!!

        val notes = dao.getAllNotesSnapshot()
        val folders = dao.getAllFoldersSnapshot()
        // The original, its duplicate (also in Child), the copy at the root, and the two notes of the Child copy.
        assertEquals(5, notes.size)
        assertEquals(4, folders.size)
        assertEquals(notes.size, notes.map { it.uuid }.toSet().size)
        assertEquals(folders.size, folders.map { it.uuid }.toSet().size)
        // The original rows are untouched (a shared UUID would have replaced or refused them).
        assertEquals(original, dao.getNoteById(noteId))
        assertEquals("Child", dao.getFolderById(child)!!.name)
        assertNotEquals(dao.getFolderById(parent)!!.uuid, dao.getFolderById(folderCopy)!!.uuid)
    }

    @Test fun permanentDeletionInvalidatesReferencesByUuid() = runBlocking {
        val folder = dao.insertFolder(FolderEntity(name = "Folder"))
        val noteId = repository.createNote("Note", folder)
        val other = repository.createNote("Other", null)
        val noteTarget = ObjectIdentity(ObjectKinds.NOTE, uuidOf(noteId))
        val folderTarget = ObjectIdentity(ObjectKinds.FOLDER, dao.getFolderById(folder)!!.uuid)
        val otherTarget = ObjectIdentity(ObjectKinds.NOTE, uuidOf(other))
        tasks().create(NewTask("Linked", links = listOf(
            TaskLinkInput(noteTarget, TaskLinkRoles.DESCRIPTION),
            TaskLinkInput(folderTarget, TaskLinkRoles.MATERIAL),
            TaskLinkInput(otherTarget, TaskLinkRoles.MATERIAL),
        )))
        repository.deleteFolderSubtree(folder)
        repository.permanentlyDeleteFolderSubtree(folder)
        repository.deleteNote(dao.getNoteById(other)!!)
        repository.permanentlyDeleteNote(other)
        val references = tasks().snapshot().references
        assertEquals(3, references.size)
        assertTrue(references.all { it.invalidated })
        assertEquals(setOf(noteTarget, folderTarget, otherTarget), references.map { it.target }.toSet())
    }

    @Test fun discardingACreatedNoteInvalidatesAReferenceMadeMeanwhile() = runBlocking {
        val noteId = repository.createNote("Created", null)
        val target = repository.noteIdentity(noteId)!!
        tasks().create(NewTask("Linked", links = listOf(TaskLinkInput(target, TaskLinkRoles.MATERIAL))))
        repository.discardCreatedNote(noteId)
        assertTrue(tasks().snapshot().references.single().invalidated)
        assertEquals(null, repository.noteIdentity(noteId))
    }

    @Test fun onlyUuidsResolve() = runBlocking {
        val noteId = repository.createNote("Note", null)
        val resolvers = libraryTargetResolvers(dao)
        assertEquals(TargetAvailability.ACTIVE, resolvers.resolve(repository.noteIdentity(noteId)!!).availability)
        assertEquals("Note", resolvers.resolve(repository.noteIdentity(noteId)!!).title)
        // Neither the local ID under the new kind nor under the legacy kind names the note.
        assertEquals(TargetAvailability.MISSING, resolvers.resolve(ObjectIdentity(ObjectKinds.NOTE, noteId.toString())).availability)
        assertEquals(TargetAvailability.MISSING, resolvers.resolve(ObjectIdentity(ObjectKinds.LEGACY_NOTE, noteId.toString())).availability)
        assertFalse(tasks().linkPolicy.supports(TaskLinkRoles.DESCRIPTION, ObjectKinds.FOLDER))
    }
}
