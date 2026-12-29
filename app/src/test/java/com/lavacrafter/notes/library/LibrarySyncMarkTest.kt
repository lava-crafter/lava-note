// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import androidx.room.Room
import androidx.room.RoomDatabase
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.SyncMark
import com.lavacrafter.notes.data.tasks.TaskSchema
import com.lavacrafter.notes.data.tasks.TaskTargetLifecycle
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/** What folder operations do to the sync marks. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibrarySyncMarkTest {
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
        notesRoot = Files.createTempDirectory("library-sync-mark").toFile()
        repository = LibraryRepository(dao, NoteContentFileStore(context, notesRoot), AppPreferences(context), database,
            TaskTargetLifecycle(database))
    }

    @After fun tearDown() {
        database.close()
        notesRoot.deleteRecursively()
    }

    private suspend fun folder(id: Long) = requireNotNull(dao.getFolderById(id))

    @Test fun editingMovingAndTrashingKeepTheMark() = runBlocking {
        val target = dao.insertFolder(FolderEntity(name = "Target", syncMark = SyncMark.SYNC))
        for (mark in SyncMark.entries) {
            val id = dao.insertFolder(FolderEntity(name = "Folder", syncMark = mark, syncMarkChangedAt = 5))
            suspend fun assertMarkKept(step: String) =
                assertEquals("$mark after $step", mark to 5L, folder(id).let { it.syncMark to it.syncMarkChangedAt })
            repository.editFolder(id, "Renamed $mark", "work", "#D32F2F")
            assertMarkKept("an edit")
            repository.moveFolder(id, target)
            assertEquals(target, folder(id).parentId)
            assertMarkKept("a move")
            repository.deleteFolderSubtree(id)
            assertNotNull(folder(id).deletedAt)
            assertMarkKept("a move to Trash")
            repository.restoreFolderSubtree(id)
            assertNull(folder(id).deletedAt)
            assertMarkKept("a restore")
        }
    }

    @Test fun aCopiedTreeKeepsItsMarksAndStartsWithoutAModificationTime() = runBlocking {
        val parent = dao.insertFolder(FolderEntity(name = "Parent", syncMark = SyncMark.SYNC))
        val root = dao.insertFolder(FolderEntity(name = "Root", parentId = parent, syncMark = SyncMark.DO_NOT_SYNC, modifiedAt = 7))
        for (mark in SyncMark.entries) {
            dao.insertFolder(FolderEntity(name = mark.name, parentId = root, syncMark = mark, modifiedAt = 7))
        }
        dao.insertNote(NoteEntity(title = "Note", folderId = root, modifiedAt = 7))

        val copy = folder(requireNotNull(repository.duplicateFolder(root)))
        assertEquals(parent, copy.parentId)
        assertEquals(SyncMark.DO_NOT_SYNC, copy.syncMark)
        assertNull(copy.modifiedAt)
        val children = dao.getAllFoldersSnapshot().filter { it.parentId == copy.id }
        assertEquals(SyncMark.entries.associateBy { it.name }, children.associate { it.name to it.syncMark })
        assertTrue(children.all { it.modifiedAt == null })
        val note = dao.getNotesInFolders(listOf(copy.id)).single()
        assertNull(note.modifiedAt)
        repository.duplicateNote(note.copy(modifiedAt = 7))
        assertTrue(dao.getNotesInFolders(listOf(copy.id)).let { notes -> notes.size == 2 && notes.all { it.modifiedAt == null } })
    }
}
