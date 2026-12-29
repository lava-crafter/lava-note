// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import androidx.room.Room
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** [LibraryStore] keeps the times rows and sync marks were last changed, and the mark of the library root. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryModificationTimeTest {
    private lateinit var database: AppDatabase
    private lateinit var store: LibraryStore
    private val dao get() = database.noteDao()
    private val heard = mutableListOf<LibraryChanges>()
    private var now = 1_000L

    @Before fun setUp() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        store = LibraryStore(database) { now }
        store.addChangeListener { heard += it }
    }

    @After fun tearDown() = database.close()

    private suspend fun folder(id: Long) = requireNotNull(dao.getFolderById(id))
    private suspend fun note(id: Long) = requireNotNull(dao.getNoteById(id))
    private suspend fun update(folder: FolderEntity) = store.transaction { it.updateFolder(folder) }
    private suspend fun update(note: NoteEntity) = store.transaction { it.updateNote(note) }

    @Test fun everySyncedFolderColumnMovesItsOwnTime() = runBlocking {
        val parent = dao.insertFolder(FolderEntity(name = "Parent"))
        val changes = listOf<(FolderEntity) -> FolderEntity>(
            { it.copy(name = "Renamed") },
            { it.copy(parentId = parent) },
            { it.copy(iconName = "work") },
            { it.copy(iconColor = "#D32F2F") },
            { it.copy(deletedAt = 5) },
            { it.copy(deletionBatchId = "batch") },
        )
        for (change in changes) {
            val original = folder(dao.insertFolder(FolderEntity(name = "Folder", syncMark = SyncMark.SYNC, syncMarkChangedAt = 7)))
            update(change(original))
            assertEquals(change(original).copy(modifiedAt = now), folder(original.id))
        }
        val original = folder(dao.insertFolder(FolderEntity(name = "Folder", modifiedAt = 7)))
        update(original.copy(syncMark = SyncMark.DO_NOT_SYNC))
        assertEquals(original.copy(syncMark = SyncMark.DO_NOT_SYNC, syncMarkChangedAt = now), folder(original.id))
    }

    @Test fun noteChangesMoveTheTimeAndDerivedColumnsDoNot() = runBlocking {
        val folderId = dao.insertFolder(FolderEntity(name = "Folder"))
        for (change in listOf<(NoteEntity) -> NoteEntity>(
            { it.copy(title = "Renamed") },
            { it.copy(folderId = folderId) },
            { it.copy(deletedAt = 5) },
            { it.copy(deletionBatchId = "batch") },
        )) {
            val original = note(dao.insertNote(NoteEntity(title = "Note", folderId = null, createdAt = 1)))
            update(change(original))
            assertEquals(change(original).copy(modifiedAt = now), note(original.id))
        }
        val original = note(dao.insertNote(NoteEntity(title = "Note", folderId = folderId, createdAt = 1, modifiedAt = 7)))
        update(original.copy(previewPath = "/preview.png", previewRevision = 3, canvasWidth = 1f, canvasHeight = 2f, canvasPageHeight = 3f))
        store.transaction { it.publishPreview(original.id, NotePreviewGenerationResult.Generated("/new.png")) }
        assertEquals("/new.png", note(original.id).previewPath)
        // The folder is gone; nobody moved the note.
        store.transaction { it.deleteFolders(listOf(folderId)) }
        assertNull(note(original.id).folderId)
        assertEquals(7L, note(original.id).modifiedAt)
    }

    @Test fun timesOfTheCallerAreIgnoredByUpdatesAndKeptByInserts() = runBlocking {
        val (folderId, noteId) = store.transaction { tx ->
            val folderId = tx.insertFolder(FolderEntity(name = "Folder", syncMark = SyncMark.SYNC, syncMarkChangedAt = 5, modifiedAt = 6))
            val noteId = tx.insertNote(NoteEntity(title = "Note", folderId = folderId, modifiedAt = 7))
            // As a restore does once the note's files are in place.
            tx.updateNote(note(noteId).copy(title = "Inserted", previewPath = "/preview.png"))
            folderId to noteId
        }
        assertEquals(listOf(5L, 6L), folder(folderId).let { listOf(it.syncMarkChangedAt, it.modifiedAt) })
        assertEquals(7L, note(noteId).modifiedAt)
        heard.clear()
        update(folder(folderId).copy(syncMarkChangedAt = 99, modifiedAt = 99))
        update(note(noteId).copy(modifiedAt = null))
        assertTrue(heard.isEmpty())
        update(note(noteId).copy(title = "Renamed", modifiedAt = 99))
        assertEquals(now, note(noteId).modifiedAt)
    }

    @Test fun aRowPutBackInTheSameTransactionKeepsItsTimesAndIsNotReported() = runBlocking {
        val folder = folder(dao.insertFolder(FolderEntity(name = "Folder", syncMarkChangedAt = 5, modifiedAt = 6)))
        val note = note(dao.insertNote(NoteEntity(title = "Note", folderId = null, modifiedAt = 7)))
        store.transaction { tx ->
            tx.updateFolder(folder.copy(name = "Other", syncMark = SyncMark.SYNC))
            tx.updateNote(note.copy(title = "Other"))
            now += 10
            tx.updateFolder(folder(folder.id).copy(name = folder.name, syncMark = folder.syncMark))
            tx.updateNote(note(note.id).copy(title = note.title))
        }
        assertEquals(folder, folder(folder.id))
        assertEquals(note, note(note.id))
        assertTrue(heard.isEmpty())

        // Only the name is put back: the mark's change stays, with its time.
        store.transaction { tx ->
            tx.updateFolder(folder.copy(name = "Other", syncMark = SyncMark.SYNC))
            tx.updateFolder(folder(folder.id).copy(name = folder.name))
        }
        val after = folder.copy(syncMark = SyncMark.SYNC, syncMarkChangedAt = now)
        assertEquals(mapOf(folder.id to RowChange(folder, after)), heard.single().folders)
    }

    @Test fun aLaterChangeHasALaterTimeWhenTheClockWasSetBack() = runBlocking {
        val folderId = dao.insertFolder(FolderEntity(name = "Folder"))
        val noteId = dao.insertNote(NoteEntity(title = "Note", folderId = null, createdAt = 2_000))
        // Also later than the note's creation, which stands for its time until it is changed.
        update(note(noteId).copy(title = "First"))
        assertEquals(2_001L, note(noteId).modifiedAt)
        update(folder(folderId).copy(name = "First", syncMark = SyncMark.SYNC))
        store.transaction { it.setRootSyncMark(SyncMark.SYNC) }
        now = 10
        update(folder(folderId).copy(name = "Second", syncMark = SyncMark.FOLLOW))
        update(note(noteId).copy(title = "Second"))
        store.transaction { it.setRootSyncMark(SyncMark.DO_NOT_SYNC) }
        assertEquals(listOf(1_001L, 1_001L), folder(folderId).let { listOf(it.syncMarkChangedAt, it.modifiedAt) })
        assertEquals(2_002L, note(noteId).modifiedAt)
        assertEquals(1_001L, dao.getLibrarySettings()?.rootSyncMarkChangedAt)
    }

    @Test fun theRootMarkIsReportedAndRolledBackLikeARow() = runBlocking {
        assertEquals(SyncMark.DO_NOT_SYNC, dao.getLibrarySettings().rootMark)
        store.addChangeListener { error("listener failed") }.use {
            assertTrue(runCatching { store.transaction { it.setRootSyncMark(SyncMark.SYNC) } }.isFailure)
        }
        assertNull(dao.getLibrarySettings())
        heard.clear()

        store.transaction { it.setRootSyncMark(SyncMark.SYNC) }
        val sync = LibrarySettingsEntity(rootSyncMark = SyncMark.SYNC, rootSyncMarkChangedAt = 1_000)
        assertEquals(sync, dao.getLibrarySettings())
        assertEquals(LibraryChanges(emptyMap(), emptyMap(), RowChange(null, sync)), heard.single())
        heard.clear()

        now = 2_000
        store.transaction { it.setRootSyncMark(SyncMark.SYNC) }
        store.transaction { tx ->
            tx.setRootSyncMark(SyncMark.DO_NOT_SYNC)
            tx.setRootSyncMark(SyncMark.SYNC)
        }
        assertTrue(heard.isEmpty())
        assertEquals(sync, dao.getLibrarySettings())
        assertEquals(SyncMark.SYNC, dao.getLibrarySettings().rootMark)

        assertTrue(runCatching { store.transaction { it.setRootSyncMark(SyncMark.FOLLOW) } }.exceptionOrNull() is IllegalArgumentException)
        assertTrue("A library that has settings keeps them",
            runCatching { store.transaction { it.insertLibrarySettings(sync) } }.isFailure)
        assertEquals(sync, dao.getLibrarySettings())
    }

    @Test fun marksThisVersionDoesNotKnowDoNotSync() = runBlocking {
        val id = dao.insertFolder(FolderEntity(name = "Folder"))
        database.openHelper.writableDatabase.run {
            execSQL("UPDATE folders SET syncMark = 9")
            execSQL("INSERT INTO library_settings VALUES (0, 0, NULL)")
        }
        assertEquals(SyncMark.DO_NOT_SYNC, folder(id).syncMark)
        assertEquals("The root has nothing to follow", SyncMark.DO_NOT_SYNC, dao.getLibrarySettings().rootMark)
        assertEquals(listOf(0, 1, 2), SyncMark.entries.map { it.stored })
    }
}
