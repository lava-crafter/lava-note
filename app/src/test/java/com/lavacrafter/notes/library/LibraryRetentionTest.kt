// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import androidx.room.Room
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.data.tasks.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryRetentionTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var db: AppDatabase
    private lateinit var files: NoteContentFileStore
    private lateinit var repository: LibraryRepository
    private var timestamp = 100L
    private val root = Files.createTempDirectory("library-retention").toFile()
    @Before fun before() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).addCallback(object : androidx.room.RoomDatabase.Callback() {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) { TaskSchema.initialize(db) }
        }).allowMainThreadQueries().build()
        files = NoteContentFileStore(context, root)
        repository = LibraryRepository(db.noteDao(), files, AppPreferences(context), db, TaskTargetLifecycle(db), now = { timestamp })
    }
    @After fun after() { db.close(); root.deleteRecursively() }
    private suspend fun folder(name: String, parent: Long? = null) = db.noteDao().insertFolder(FolderEntity(name = name, parentId = parent))
    private suspend fun note(name: String, parent: Long? = null): NoteEntity {
        val id = db.noteDao().insertNote(NoteEntity(title = name, folderId = parent))
        files.ensureNoteDir(id).resolve("data.bin").writeText(name)
        return requireNotNull(db.noteDao().getNoteById(id))
    }
    private suspend fun noteExists(id: Long) = db.noteDao().getNoteById(id) != null
    private suspend fun folderExists(id: Long) = db.noteDao().getFolderById(id) != null

    @Test fun expiredNoteIsRemovedWithItsFilesAndYoungerAndActiveNotesStay() = runBlocking {
        val old = note("Old"); val young = note("Young"); val active = note("Active")
        timestamp = 100; repository.deleteNote(old)
        timestamp = 500; repository.deleteNote(young)
        assertEquals(1, repository.purgeExpiredTrash(cutoff = 300))
        assertFalse(noteExists(old.id))
        assertFalse(files.noteDir(old.id).exists())
        assertTrue(noteExists(young.id)); assertTrue(files.noteDir(young.id).exists())
        assertTrue(noteExists(active.id)); assertTrue(files.noteDir(active.id).exists())
    }

    @Test fun noteDeletedExactlyAtTheCutoffIsExpired() = runBlocking {
        val boundary = note("Boundary")
        timestamp = 300; repository.deleteNote(boundary)
        assertEquals(1, repository.purgeExpiredTrash(cutoff = 300))
        assertFalse(noteExists(boundary.id))
    }

    @Test fun fullyExpiredFolderTreeIsRemovedWithAllNotes() = runBlocking {
        val a = folder("A"); val b = folder("B", a)
        val inA = note("InA", a); val inB = note("InB", b)
        timestamp = 100; repository.deleteFolderSubtree(a)
        assertEquals(4, repository.purgeExpiredTrash(cutoff = 300))
        assertFalse(folderExists(a)); assertFalse(folderExists(b))
        assertFalse(noteExists(inA.id)); assertFalse(noteExists(inB.id))
        assertFalse(files.noteDir(inA.id).exists()); assertFalse(files.noteDir(inB.id).exists())
    }

    @Test fun folderTreeWithAYoungerNoteIsKeptEntirely() = runBlocking {
        val a = folder("A")
        val older = note("Older", a); val younger = note("Younger", a)
        timestamp = 100; repository.deleteNote(older)
        timestamp = 200; repository.deleteNote(younger)
        timestamp = 100; repository.deleteFolderSubtree(a)
        // The folder and the earlier-deleted note are old, but the later-deleted note is younger than the cutoff.
        assertEquals(1, repository.purgeExpiredTrash(cutoff = 150))
        assertTrue(folderExists(a))
        assertFalse(noteExists(older.id))
        assertTrue(noteExists(younger.id)); assertTrue(files.noteDir(younger.id).exists())
        assertEquals(2, repository.purgeExpiredTrash(cutoff = 300)) // the folder and the remaining note
        assertFalse(folderExists(a)); assertFalse(noteExists(younger.id))
    }

    @Test fun nestedTreeWhoseChildHasALowerIdIsRemovedOnceWithAnAccurateCount() = runBlocking {
        val child = folder("Child"); val parent = folder("Parent")
        db.noteDao().updateFolder(requireNotNull(db.noteDao().getFolderById(child)).copy(parentId = parent))
        val inChild = note("InChild", child)
        timestamp = 100; repository.deleteFolderSubtree(parent)
        assertEquals(3, repository.purgeExpiredTrash(cutoff = 300))
        assertFalse(folderExists(parent)); assertFalse(folderExists(child)); assertFalse(noteExists(inChild.id))
        assertEquals(0, repository.purgeExpiredTrash(cutoff = 300))
    }

    @Test fun noteDeletedWithAFolderThatIsKeptStaysWithThatFolder() = runBlocking {
        val a = folder("A"); val inA = note("InA", a)
        timestamp = 100; repository.deleteFolderSubtree(a)
        // A later-trashed member of the same tree keeps the whole tree, including the note that is itself old enough.
        val late = note("Late", a)
        db.noteDao().updateNote(late.copy(deletedAt = 400, deletionBatchId = requireNotNull(db.noteDao().getFolderById(a)).deletionBatchId))
        assertEquals(0, repository.purgeExpiredTrash(cutoff = 300))
        assertTrue(folderExists(a)); assertTrue(noteExists(inA.id)); assertTrue(noteExists(late.id))
    }

    @Test fun folderTrashedTogetherWithAKeptParentIsNotPurgedAlone() = runBlocking {
        val parent = folder("Parent"); val child = folder("Child", parent)
        timestamp = 100; repository.deleteFolderSubtree(parent)
        val late = note("Late", parent)
        db.noteDao().updateNote(late.copy(deletedAt = 400, deletionBatchId = requireNotNull(db.noteDao().getFolderById(parent)).deletionBatchId))
        assertEquals(0, repository.purgeExpiredTrash(cutoff = 300))
        assertTrue(folderExists(parent)); assertTrue(folderExists(child))
    }

    @Test fun activeFoldersAndNotesAreNeverTouched() = runBlocking {
        val a = folder("A"); val n = note("N", a)
        assertEquals(0, repository.purgeExpiredTrash(cutoff = Long.MAX_VALUE))
        assertTrue(folderExists(a)); assertTrue(noteExists(n.id)); assertTrue(files.noteDir(n.id).exists())
    }

    @Test fun sweepRemovesOldNoteDirectoriesWithoutANoteButNotRecentOnesOrOwnedOnes() = runBlocking {
        val owned = note("Owned")
        fun orphan(id: Long, modified: Long) = files.ensureNoteDir(id).also { dir ->
            dir.resolve("data.bin").writeText("x")
            dir.walkTopDown().forEach { assertTrue(it.setLastModified(modified)) }
        }
        orphan(9001, modified = 100); orphan(9002, modified = 1_000)
        files.noteDir(owned.id).walkTopDown().forEach { it.setLastModified(100) }
        assertEquals(0, repository.purgeExpiredTrash(cutoff = 300))
        assertFalse(files.noteDir(9001).exists())
        assertTrue(files.noteDir(9002).exists())
        assertTrue(files.noteDir(owned.id).exists())
    }

    @Test fun failedFileCleanupAfterTheCommitDoesNotStopTheSweepAndIsRetried() = runBlocking {
        val stuck = note("Stuck"); val other = note("Other")
        timestamp = 100; repository.deleteNote(stuck); repository.deleteNote(other)
        var attempts = 0
        val flaky = LibraryRepository(db.noteDao(), files, AppPreferences(context), db, TaskTargetLifecycle(db), now = { timestamp },
            clearPdfOverviewCache = { id -> if (id == stuck.id && attempts++ == 0) throw java.io.IOException("locked") })
        assertEquals(2, flaky.purgeExpiredTrash(cutoff = 300))
        assertFalse(noteExists(stuck.id)); assertFalse(noteExists(other.id))
        assertEquals(2, attempts)
        assertFalse(files.noteDir(stuck.id).exists()); assertFalse(files.noteDir(other.id).exists())
    }

    @Test fun nothingToDoReturnsZero() = runBlocking {
        assertEquals(0, repository.purgeExpiredTrash(cutoff = 1_000))
    }
}
