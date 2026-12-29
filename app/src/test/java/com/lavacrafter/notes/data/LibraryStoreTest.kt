// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import androidx.room.Room
import androidx.room.RoomDatabase
import com.lavacrafter.notes.data.backup.NoteLibraryBackupService
import com.lavacrafter.notes.data.tasks.TaskSchema
import com.lavacrafter.notes.data.tasks.TaskTargetLifecycle
import com.lavacrafter.notes.library.LibraryRepository
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

/** Library writes go through [LibraryStore.transaction], which reports each transaction's net row changes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryStoreTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var database: AppDatabase
    private lateinit var notesRoot: File
    private val dao get() = database.noteDao()
    private val store get() = database.libraryStore
    private val heard = mutableListOf<LibraryChanges>()

    private fun newDatabase() = build(Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java))

    private fun build(builder: RoomDatabase.Builder<AppDatabase>) = builder
        .addCallback(object : RoomDatabase.Callback() {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) { TaskSchema.initialize(db) }
        }).allowMainThreadQueries().build()

    @Before fun setUp() {
        database = newDatabase()
        notesRoot = Files.createTempDirectory("library-store").toFile()
        store.addChangeListener { heard += it }
    }

    @After fun tearDown() {
        database.close()
        notesRoot.deleteRecursively()
    }

    private fun repository() = LibraryRepository(dao, NoteContentFileStore(context, notesRoot), AppPreferences(context), database,
        TaskTargetLifecycle(database))

    /** The one set of changes heard since the last call. */
    private fun single(): LibraryChanges = heard.single().also { heard.clear() }

    @Test fun insertUpdateAndDeleteAreReportedWithTheirBeforeAndAfterRows() = runBlocking {
        val (folderId, noteId) = store.transaction { tx ->
            val folderId = tx.insertFolder(FolderEntity(name = "Folder"))
            folderId to tx.insertNote(NoteEntity(title = "Note", folderId = folderId))
        }
        val inserted = single()
        val folder = requireNotNull(dao.getFolderById(folderId))
        val note = requireNotNull(dao.getNoteById(noteId))
        assertEquals(mapOf(folderId to RowChange(null, folder)), inserted.folders)
        assertEquals(mapOf(noteId to RowChange(null, note)), inserted.notes)

        store.transaction { tx -> tx.updateNote(note.copy(title = "Renamed")) }
        val renamed = requireNotNull(dao.getNoteById(noteId))
        assertEquals(note.copy(title = "Renamed", modifiedAt = requireNotNull(renamed.modifiedAt)), renamed)
        assertEquals(mapOf(noteId to RowChange(note, renamed)), single().notes)

        store.transaction { tx -> tx.deleteNotes(listOf(noteId)) }
        assertEquals(mapOf(noteId to RowChange(renamed, null)), single().notes)
        assertNull(dao.getNoteById(noteId))
    }

    @Test fun eachRowKeepsItsFirstBeforeAndLastAfter() = runBlocking {
        val noteId = dao.insertNote(NoteEntity(title = "A", folderId = null))
        val original = requireNotNull(dao.getNoteById(noteId))
        store.transaction { tx ->
            tx.updateNote(original.copy(title = "B"))
            tx.updateNote(original.copy(title = "C"))
        }
        val last = requireNotNull(dao.getNoteById(noteId))
        assertEquals("C", last.title)
        assertEquals(mapOf(noteId to RowChange(original, last)), single().notes)
    }

    @Test fun rowsThatEndAsTheyStartedAreNotReported() = runBlocking {
        val noteId = dao.insertNote(NoteEntity(title = "A", folderId = null))
        val original = requireNotNull(dao.getNoteById(noteId))
        store.transaction { tx ->
            tx.updateNote(original.copy(title = "B"))
            tx.updateNote(original)
            val temporary = tx.insertFolder(FolderEntity(name = "Temporary"))
            tx.deleteFolders(listOf(temporary))
        }
        assertTrue(heard.isEmpty())
    }

    @Test fun anUnchangedOrMissingRowIsNotWritten() = runBlocking {
        val noteId = dao.insertNote(NoteEntity(title = "A", folderId = null))
        val note = requireNotNull(dao.getNoteById(noteId))
        val folderId = dao.insertFolder(FolderEntity(name = "Folder"))
        val folder = requireNotNull(dao.getFolderById(folderId))
        store.transaction { tx ->
            tx.updateNote(note)
            tx.updateFolder(folder)
            tx.updateNote(note.copy(id = 999, title = "Missing"))
            tx.updateFolder(folder.copy(id = 999, name = "Missing"))
            tx.deleteNotes(listOf(999))
            tx.deleteFolders(listOf(999))
        }
        assertTrue(heard.isEmpty())
        assertNull(dao.getNoteById(999))
        assertNull(dao.getFolderById(999))
    }

    @Test fun deletingAFolderReportsTheNotesItLeavesWithoutAFolder() = runBlocking {
        val folderId = dao.insertFolder(FolderEntity(name = "Folder"))
        val noteId = dao.insertNote(NoteEntity(title = "Inside", folderId = folderId))
        val folder = requireNotNull(dao.getFolderById(folderId))
        val note = requireNotNull(dao.getNoteById(noteId))
        store.transaction { tx -> tx.deleteFolders(listOf(folderId)) }
        val changes = single()
        assertEquals(mapOf(folderId to RowChange(folder, null)), changes.folders)
        assertEquals(mapOf(noteId to RowChange(note, note.copy(folderId = null))), changes.notes)
        assertNull(requireNotNull(dao.getNoteById(noteId)).folderId)
    }

    @Test fun nestedTransactionsAreReportedOnceByTheOutermost() = runBlocking {
        store.transaction { outer ->
            outer.insertFolder(FolderEntity(name = "Outer"))
            store.transaction { inner -> inner.insertFolder(FolderEntity(name = "Inner")) }
            assertTrue("Nothing is reported before the outermost transaction ends", heard.isEmpty())
        }
        assertEquals(setOf("Outer", "Inner"), single().folders.values.mapNotNull { it.after?.name }.toSet())
    }

    @Test fun aFailingListenerRollsTheWriteBack() = runBlocking {
        store.addChangeListener { error("listener failed") }.use {
            try {
                store.transaction { tx -> tx.insertFolder(FolderEntity(name = "Rolled back")) }
                fail("The listener's failure must reach the caller")
            } catch (expected: IllegalStateException) {
                assertEquals("listener failed", expected.message)
            }
        }
        assertTrue(dao.getAllFoldersSnapshot().isEmpty())
        store.transaction { tx -> tx.insertFolder(FolderEntity(name = "Kept")) }
        assertEquals(listOf("Kept"), dao.getAllFoldersSnapshot().map { it.name })
    }

    @Test fun failureActionsRunBeforeTheRollbackAndOnlyOnFailure() = runBlocking {
        var seenInside: String? = null
        var ran = 0
        store.addChangeListener { error("listener failed") }.use {
            try {
                store.transaction { tx ->
                    val id = tx.insertFolder(FolderEntity(name = "Rolled back"))
                    tx.onFailureBeforeCommit { failure ->
                        ran++
                        assertEquals("listener failed", failure.message)
                        seenInside = database.openHelper.writableDatabase
                            .query("SELECT name FROM folders WHERE id = ?", arrayOf<Any>(id))
                            .use { if (it.moveToFirst()) it.getString(0) else null }
                        error("action failed")
                    }
                }
                fail("The listener's failure must reach the caller")
            } catch (expected: IllegalStateException) {
                assertEquals("listener failed", expected.message)
                // Coroutine stack trace recovery may rethrow a copy whose cause is the original.
                val suppressed = generateSequence<Throwable>(expected) { it.cause }.flatMap { it.suppressed.asSequence() }
                assertEquals(listOf("action failed"), suppressed.map { it.message }.toList())
            }
        }
        assertEquals(1, ran)
        assertEquals("The action runs while the row is still there", "Rolled back", seenInside)
        assertTrue(dao.getAllFoldersSnapshot().isEmpty())

        store.transaction { tx ->
            tx.insertFolder(FolderEntity(name = "Kept"))
            tx.onFailureBeforeCommit { ran++ }
        }
        assertEquals("Not run when the transaction commits", 1, ran)
    }

    /** A listener runs after the block; its failure must still remove the adopted directories inside the transaction. */
    @Test fun aFailingListenerRemovesTheAdoptedNoteDirectory() = runBlocking {
        val fileStore = NoteContentFileStore(context, notesRoot)
        val staged = NoteDirStaging.newDir(fileStore).apply {
            writeFile("branches.bin", ByteArrayInputStream(byteArrayOf(1)))
            seal()
        }
        var noteId = 0L
        store.addChangeListener { error("listener failed") }.use {
            try {
                database.withNoteDirAdoption(fileStore) { tx, adoption ->
                    noteId = tx.insertNote(NoteEntity(title = "Copy", folderId = null))
                    adoption.adopt(staged, noteId)
                }
                fail("The listener's failure must reach the caller")
            } catch (expected: IllegalStateException) {
                assertEquals("listener failed", expected.message)
            }
        }
        staged.close()
        assertNull(dao.getNoteById(noteId))
        assertTrue("the adopted directory was left behind", !fileStore.noteDir(noteId).exists())
        assertTrue(!NoteDirStaging.isLive(fileStore.noteDir(noteId).absoluteFile))
    }

    /** The block returns normally, but its caller is gone: nothing commits, so the directory must go too. */
    @Test fun aCancellationAtTheEndOfTheBlockRemovesTheAdoptedNoteDirectory() = runBlocking {
        // As in the app: others can read while the transaction is open.
        database.close()
        context.deleteDatabase("library-store-test")
        database = build(Room.databaseBuilder(context, AppDatabase::class.java, "library-store-test")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING))
        val fileStore = NoteContentFileStore(context, notesRoot)
        val staged = NoteDirStaging.newDir(fileStore).apply {
            writeFile("branches.bin", ByteArrayInputStream(byteArrayOf(1)))
            seal()
        }
        var noteId = 0L
        var seenInside: Boolean? = null
        lateinit var job: Job
        job = launch(Dispatchers.IO, CoroutineStart.LAZY) {
            database.withNoteDirAdoption(fileStore) { tx, adoption ->
                noteId = tx.insertNote(NoteEntity(title = "Copy", folderId = null))
                adoption.adopt(staged, noteId)
                // Runs after the action that removes the directory, while the transaction is still open.
                tx.onFailureBeforeCommit { seenInside = fileStore.noteDir(noteId).exists() }
                job.cancel()
                // The caller must not go on, and give the directory up, before this has ended.
                Thread.sleep(200)
            }
        }
        job.start()
        job.join()
        staged.close()
        assertTrue(job.isCancelled)
        assertNull(dao.getNoteById(noteId))
        assertEquals("the directory must go before the rollback", false, seenInside)
        assertTrue(!fileStore.noteDir(noteId).exists())
    }

    @Test fun aFailingBlockWritesAndReportsNothing() = runBlocking {
        try {
            store.transaction { tx ->
                tx.insertFolder(FolderEntity(name = "Rolled back"))
                error("block failed")
            }
            fail("The block's failure must reach the caller")
        } catch (expected: IllegalStateException) {
            assertEquals("block failed", expected.message)
        }
        assertTrue(heard.isEmpty())
        assertTrue(dao.getAllFoldersSnapshot().isEmpty())
    }

    @Test fun aClosedListenerHearsNothingMore() = runBlocking {
        val late = mutableListOf<LibraryChanges>()
        store.addChangeListener { late += it }.close()
        store.transaction { tx -> tx.insertFolder(FolderEntity(name = "Folder")) }
        assertTrue(late.isEmpty())
        assertEquals(1, heard.size)
    }

    @Test fun publishingAPreviewReportsTheNewRevision() = runBlocking {
        val noteId = dao.insertNote(NoteEntity(title = "Note", folderId = null))
        val before = requireNotNull(dao.getNoteById(noteId))
        store.transaction { tx -> tx.publishPreview(noteId, NotePreviewGenerationResult.Generated("/preview.png")) }
        val after = requireNotNull(single().notes[noteId]?.after)
        assertEquals("/preview.png", after.previewPath)
        assertEquals(before.previewRevision + 1, after.previewRevision)

        // A failed render publishes nothing.
        store.transaction { tx -> tx.publishPreview(noteId, NotePreviewGenerationResult.Failed(RuntimeException())) }
        assertTrue(heard.isEmpty())
    }

    @Test fun ensureRootFolderInsertsOnlyWhenMissing() = runBlocking {
        val first = store.transaction { tx -> tx.ensureRootFolder("Lost and found") }
        assertEquals(setOf(first), single().folders.keys)
        assertEquals(first, store.transaction { tx -> tx.ensureRootFolder("Lost and found") })
        assertTrue(heard.isEmpty())
    }

    @Test fun libraryOperationsWriteThroughTheStore() = runBlocking {
        val repository = repository()
        val noteId = repository.createNote("Note", null)
        assertEquals(RowChange(null, dao.getNoteById(noteId)), single().notes[noteId])

        repository.addFolder("Folder")
        val folderId = single().folders.keys.single()
        repository.editFolder(folderId, "Renamed", "work", "#D32F2F")
        assertEquals("Renamed", single().folders.getValue(folderId).after?.name)
        repository.renameNote(requireNotNull(dao.getNoteById(noteId)), "Renamed note")
        assertEquals("Renamed note", single().notes.getValue(noteId).after?.title)
        repository.moveNotes(setOf(noteId), folderId)
        assertEquals(folderId, single().notes.getValue(noteId).after?.folderId)

        repository.copyNoteToFolder(requireNotNull(dao.getNoteById(noteId)), null)
        val copy = single().notes.values.single()
        assertNull(copy.before)
        assertEquals("Renamed note", copy.after?.title)

        val duplicated = requireNotNull(repository.duplicateFolder(folderId))
        val duplicate = single()
        assertNull(duplicate.folders.getValue(duplicated).before)
        assertEquals(listOf(duplicated), duplicate.notes.values.map { requireNotNull(it.after).folderId })

        repository.deleteFolderSubtree(folderId)
        val trashed = single()
        assertNotNull(trashed.folders.getValue(folderId).after?.deletedAt)
        assertNotNull(trashed.notes.getValue(noteId).after?.deletedAt)
        repository.permanentlyDeleteFolderSubtree(folderId)
        val purged = single()
        assertNull(purged.folders.getValue(folderId).after)
        assertNull(purged.notes.getValue(noteId).after)

        repository.publishPreview(999, NotePreviewGenerationResult.Empty)
        assertTrue("No note has that ID, so nothing changes", heard.isEmpty())
    }

    @Test fun restoringABackupWritesThroughTheStore() = runBlocking {
        val folderId = dao.insertFolder(FolderEntity(name = "Folder"))
        dao.insertNote(NoteEntity(title = "Note", folderId = folderId))
        val archive = ByteArrayOutputStream().also {
            NoteLibraryBackupService(context, database, NoteContentFileStore(context, notesRoot)).exportTo(it)
        }.toByteArray()

        val target = newDatabase()
        val targetRoot = Files.createTempDirectory("library-store-target").toFile()
        try {
            val restored = mutableListOf<LibraryChanges>()
            target.libraryStore.addChangeListener { restored += it }
            NoteLibraryBackupService(context, target, NoteContentFileStore(context, targetRoot))
                .importFrom(ByteArrayInputStream(archive))
            val changes = restored.single()
            assertEquals(listOf("Folder"), changes.folders.values.map { requireNotNull(it.after).name })
            assertEquals(listOf("Note"), changes.notes.values.map { requireNotNull(it.after).title })
            assertTrue(changes.folders.values.all { it.before == null } && changes.notes.values.all { it.before == null })
            assertEquals(target.noteDao().getAllNotesSnapshot(), changes.notes.values.map { it.after })
        } finally {
            target.close()
            targetRoot.deleteRecursively()
        }
    }
}
