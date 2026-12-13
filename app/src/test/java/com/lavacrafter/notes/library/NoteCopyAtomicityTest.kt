// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import androidx.room.Room
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteDirStaging
import com.lavacrafter.notes.data.StorageWriteEvent
import com.lavacrafter.notes.data.StorageWriteKind
import com.lavacrafter.notes.data.StorageWriteObserver
import com.lavacrafter.notes.data.StorageWritePhase
import com.lavacrafter.notes.data.StorageWriteProbe
import com.lavacrafter.notes.data.tasks.TaskTargetLifecycle
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** Copying a note or a folder leaves the whole copy or nothing; a new note never takes over files left at its ID. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteCopyAtomicityTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var database: AppDatabase
    private lateinit var root: File
    private lateinit var fileStore: NoteContentFileStore
    private lateinit var repository: LibraryRepository

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        root = Files.createTempDirectory("note-copy-atomicity").toFile()
        fileStore = NoteContentFileStore(context, File(root, "notes"))
        repository = LibraryRepository(
            noteDao = database.noteDao(),
            contentFileStore = fileStore,
            appPreferences = AppPreferences(context),
            database = database,
            targetLifecycle = TaskTargetLifecycle(database),
        )
    }

    @After
    fun tearDown() {
        StorageWriteProbe.observer = null
        database.close()
        root.deleteRecursively()
    }

    private fun failOnAdoption(number: Int): () -> Int {
        var adopted = 0
        StorageWriteProbe.observer = StorageWriteObserver { event ->
            if (event.kind == StorageWriteKind.NOTE_DIR_ADOPT && event.phase == StorageWritePhase.AFTER && ++adopted == number) {
                throw IOException("injected")
            }
        }
        return { adopted }
    }

    private fun assertFails(block: suspend () -> Unit) = runBlocking {
        try {
            block()
            fail("the injected failure was swallowed")
        } catch (expected: IOException) {
            assertEquals("injected", expected.message)
        } finally {
            StorageWriteProbe.observer = null
        }
    }

    @Test
    fun aCopyThatFailsAfterItsFilesAreInPlaceLeavesNothing() = runBlocking {
        val source = repository.createNote("Source", null)
        fileStore.previewFile(source).writeText("preview")
        val note = requireNotNull(database.noteDao().getNoteById(source))
        val adopted = failOnAdoption(1)
        assertFails { repository.duplicateNote(note) }
        assertEquals(1, adopted())
        assertEquals(listOf(source), database.noteDao().getAllNotesSnapshot().map { it.id })
        assertEquals(listOf(source), fileStore.noteDirectoryIds())
        assertTrue(fileStore.noteStagingRoot().listFiles().orEmpty().isEmpty())
    }

    /** The files are durable before the transaction, which only renames them into place and fsyncs the notes root. */
    @Test
    fun aCopyIsDurableBeforeItsRowIsCommitted() = runBlocking {
        val source = repository.createNote("Source", null)
        fileStore.previewFile(source).writeText("preview")
        val note = requireNotNull(database.noteDao().getNoteById(source))
        val events = mutableListOf<Pair<StorageWriteEvent, Boolean>>()
        StorageWriteProbe.observer = StorageWriteObserver { event ->
            if (event.phase == StorageWritePhase.AFTER) synchronized(events) { events += event to database.inTransaction() }
        }
        repository.duplicateNote(note)
        StorageWriteProbe.observer = null

        val copy = database.noteDao().getAllNotesSnapshot().single { it.id != source }
        assertEquals(fileStore.previewFile(copy.id).absolutePath, copy.previewPath)
        assertEquals("preview", fileStore.previewFile(copy.id).readText())
        assertFalse(File(fileStore.noteDir(copy.id), NoteDirStaging.MARKER_NAME).exists())
        val copies = events.filter { it.first.kind == StorageWriteKind.COPY }
        assertTrue(copies.isNotEmpty())
        assertTrue(copies.none { it.second })
        assertTrue(events.single { it.first.kind == StorageWriteKind.NOTE_DIR_ADOPT }.second)
        val notesRoot = fileStore.notesRootDir().absoluteFile
        assertTrue(events.any { it.first.kind == StorageWriteKind.DIRECTORY_SYNC && it.first.file.absoluteFile == notesRoot && it.second })
    }

    @Test
    fun aFolderCopyThatFailsPartwayLeavesNoFolderAndNoNote() = runBlocking {
        val folder = database.noteDao().insertFolder(FolderEntity(name = "Source"))
        val child = database.noteDao().insertFolder(FolderEntity(name = "Child", parentId = folder))
        val first = repository.createNote("First", folder)
        val second = repository.createNote("Second", child)
        val adopted = failOnAdoption(2)
        assertFails { repository.duplicateFolder(folder) }
        assertEquals(2, adopted())
        assertEquals(setOf(folder, child), database.noteDao().getAllFoldersSnapshot().map { it.id }.toSet())
        assertEquals(setOf(first, second), database.noteDao().getAllNotesSnapshot().map { it.id }.toSet())
        assertEquals(setOf(first, second), fileStore.noteDirectoryIds().toSet())
        assertTrue(fileStore.noteStagingRoot().listFiles().orEmpty().isEmpty())
    }

    @Test
    fun aFolderCopyPutsEveryNoteInPlace() = runBlocking {
        val folder = database.noteDao().insertFolder(FolderEntity(name = "Source"))
        val first = repository.createNote("First", folder)
        fileStore.previewFile(first).writeText("first preview")
        val copyRoot = requireNotNull(repository.duplicateFolder(folder))
        val copied = database.noteDao().getAllNotesSnapshot().single { it.folderId == copyRoot }
        assertEquals("first preview", fileStore.previewFile(copied.id).readText())
        assertEquals(fileStore.previewFile(copied.id).absolutePath, copied.previewPath)
        assertFalse(File(fileStore.noteDir(copied.id), NoteDirStaging.MARKER_NAME).exists())
    }

    /** Row IDs of a rolled-back insert are handed out again; the old createNote kept the files found there. */
    @Test
    fun aNewNoteDoesNotTakeOverFilesLeftAtItsId() = runBlocking {
        // A file createNote never writes, so only a takeover can put it in the new note.
        File(fileStore.ensureNoteDir(1L), "pdf/left.pdf").apply { parentFile!!.mkdirs(); writeText("crash leftover") }
        val noteId = repository.createNote("New", null)
        assertEquals(1L, noteId)
        assertFalse("the new note took over the leftover", File(fileStore.noteDir(1L), "pdf/left.pdf").exists())
        val moved = fileStore.noteOrphansRoot().listFiles().orEmpty().single()
        assertEquals("crash leftover", File(moved, "pdf/left.pdf").readText())
    }

    @Test
    fun retentionRemovesMovedAsideDirectoriesOnceExpired() = runBlocking {
        val orphans = fileStore.noteOrphansRoot()
        val old = File(orphans, "3-1000").apply { mkdirs() }
        val recent = File(orphans, "4-${System.currentTimeMillis()}").apply { mkdirs() }
        repository.purgeExpiredTrash(cutoff = 2000)
        assertFalse(old.exists())
        assertTrue(recent.exists())
    }
}
