// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import androidx.room.Room
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.data.tasks.*
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import kotlinx.coroutines.flow.first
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
class FolderTrashTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var db: AppDatabase
    private lateinit var files: NoteContentFileStore
    private lateinit var repository: LibraryRepository
    private var timestamp = 100L
    private var batch = 0
    private val root = Files.createTempDirectory("folder-trash").toFile()
    @Before fun before() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).addCallback(object : androidx.room.RoomDatabase.Callback() {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) { TaskSchema.initialize(db) }
        }).allowMainThreadQueries().build()
        files = NoteContentFileStore(context, root)
        repository = library()
    }
    @After fun after() { db.close(); root.deleteRecursively() }
    private fun library(lifecycle: TargetLifecycle = TaskTargetLifecycle(db), clear: (Long) -> Unit = {}) = LibraryRepository(
        db.noteDao(), files, AppPreferences(context), db, lifecycle, clearPdfOverviewCache = clear,
        now = { timestamp }, newBatchId = { "batch-${batch++}" },
    )
    private suspend fun folder(name: String, parent: Long? = null) = db.noteDao().insertFolder(FolderEntity(name = name, parentId = parent))
    private suspend fun note(name: String, parent: Long? = null): NoteEntity {
        val id = db.noteDao().insertNote(NoteEntity(title = name, folderId = parent))
        files.ensureNoteDir(id).resolve("data.bin").writeText(name)
        return requireNotNull(db.noteDao().getNoteById(id))
    }
    private suspend fun current(id: Long) = requireNotNull(db.noteDao().getNoteById(id))
    private suspend fun currentFolder(id: Long) = requireNotNull(db.noteDao().getFolderById(id))
    private suspend fun fails(block: suspend () -> Unit) { assertTrue(runCatching { block() }.isFailure) }
    private fun tasks() = TaskRepository(RoomTaskStore(db), targets = libraryTargetResolvers(db.noteDao()))

    @Test fun softDeletePreservesTreeFilesAndPriorNoteDeletionHistory() = runBlocking {
        val a = folder("A"); val b = folder("B", a)
        val active = note("Active", b); val prior = note("Prior", b)
        repository.deleteNote(prior)
        val originalPrior = current(prior.id)
        timestamp = 200
        assertEquals(setOf(a, b), repository.deleteFolderSubtree(a))
        assertEquals(originalPrior, current(prior.id))
        assertEquals(b, current(active.id).folderId)
        assertEquals(200L, current(active.id).deletedAt)
        assertEquals(currentFolder(a).deletionBatchId, current(active.id).deletionBatchId)
        assertEquals(a, currentFolder(b).parentId)
        assertTrue(files.noteDir(active.id).exists())
        assertTrue(files.noteDir(prior.id).exists())
        assertTrue(repository.folders.first().isEmpty())
        assertTrue(repository.allNotes.first().isEmpty())
        assertEquals(setOf(a, b), repository.trashFolders.first().map { it.id }.toSet())
        assertTrue(repository.notesForTrashFolder(null).first().isEmpty())
        assertEquals(setOf(active.id, prior.id), repository.notesForTrashFolder(b).first().map { it.id }.toSet())
        assertEquals(2, db.noteDao().getAllFoldersSnapshot().size)
    }

    @Test fun wholeTreeRestoreRestoresOnlyOwnBatchAndLeavesIndependentTrashUntouched() = runBlocking {
        val a = folder("A"); val b = folder("B", a)
        val own = note("Own", a); val previous = note("Previous", b)
        repository.deleteFolderSubtree(b)
        val oldB = currentFolder(b); val oldPrevious = current(previous.id)
        timestamp = 200
        repository.deleteFolderSubtree(a)
        repository.restoreFolderSubtree(a)
        assertNull(currentFolder(a).deletedAt)
        assertNull(current(own.id).deletedAt)
        assertEquals(oldB, currentFolder(b))
        assertEquals(oldPrevious, current(previous.id))
        assertEquals(listOf(b), repository.trashFolders.first().map { it.id })
    }

    @Test fun restoringTellsWhereThingsWent() = runBlocking {
        val a = folder("A"); val b = folder("B", a)
        val inB = note("In B", b)
        repository.deleteNote(inB)
        assertEquals("where it was", b, repository.restoreNote(current(inB.id)))
        repository.deleteNote(current(inB.id))
        repository.deleteFolderSubtree(b)
        assertEquals("where it was", a, repository.restoreFolderSubtree(b))
        repository.deleteFolderSubtree(b)
        repository.deleteFolderSubtree(a)
        assertEquals("its folder is in Trash", null, repository.restoreNote(current(inB.id)))
        assertEquals("its parent is in Trash", null, repository.restoreFolderSubtree(b))
    }

    @Test fun restoreOwnNotesButNotPreviouslyIndependentlyTrashedNotes() = runBlocking {
        val a = folder("A"); val b = folder("B", a)
        val own = note("Own", b); val old = note("Old", b)
        repository.deleteNote(old)
        val oldState = current(old.id)
        repository.deleteFolderSubtree(a)
        repository.restoreFolderSubtree(a)
        assertNull(currentFolder(b).deletedAt)
        assertNull(current(own.id).deletedAt)
        assertEquals(oldState, current(old.id))
        assertEquals(listOf(old.id), repository.notesForTrashFolder(null).first().map { it.id })
    }

    @Test fun extractedChildAndNoteEscapeSubsequentOriginalTreeRestoreAndPermanentDelete() = runBlocking {
        val a = folder("A"); val b = folder("B", a); val c = folder("C", a); val destination = folder("Destination")
        val olderChild = folder("Previously deleted child", b)
        val olderNote = note("Older", olderChild)
        repository.deleteFolderSubtree(olderChild)
        val olderFolderState = currentFolder(olderChild)
        val olderNoteState = current(olderNote.id)
        timestamp = 200
        val extractedChildNote = note("Child", b); val extractedNote = note("Extract", c); val retained = note("Retained", c)
        repository.deleteFolderSubtree(a)
        repository.restoreFolderSubtree(b, destination)
        repository.restoreNote(current(extractedNote.id), null)
        assertEquals(destination, currentFolder(b).parentId)
        assertNull(currentFolder(b).deletedAt)
        assertNull(current(extractedChildNote.id).deletedAt)
        assertNull(current(extractedNote.id).folderId)
        assertNull(current(extractedNote.id).deletionBatchId)
        repository.restoreFolderSubtree(a)
        assertEquals(destination, currentFolder(b).parentId)
        assertNull(current(extractedNote.id).folderId)
        repository.deleteFolderSubtree(a)
        repository.permanentlyDeleteFolderSubtree(a)
        assertNotNull(db.noteDao().getFolderById(b))
        assertNotNull(db.noteDao().getNoteById(extractedChildNote.id))
        assertNotNull(db.noteDao().getNoteById(extractedNote.id))
        assertNull(db.noteDao().getNoteById(retained.id))
        assertTrue(files.noteDir(extractedChildNote.id).exists())
        assertTrue(files.noteDir(extractedNote.id).exists())
        assertFalse(files.noteDir(retained.id).exists())
        assertEquals(olderFolderState, currentFolder(olderChild))
        assertEquals(olderNoteState, current(olderNote.id))
        assertTrue(files.noteDir(olderNote.id).exists())
    }

    @Test fun priorIndependentContentsStillBelongingToTreeArePermanentlyDeletedToo() = runBlocking {
        val a = folder("A"); val b = folder("B", a)
        val old = note("Old", b); val normal = note("Normal", a); val outside = note("Outside")
        repository.deleteFolderSubtree(b)
        repository.deleteFolderSubtree(a)
        repository.permanentlyDeleteFolderSubtree(a)
        assertTrue(db.noteDao().getAllFoldersSnapshot().isEmpty())
        assertEquals(listOf(outside.id), db.noteDao().getAllNotesSnapshot().map { it.id })
        assertFalse(files.noteDir(old.id).exists())
        assertFalse(files.noteDir(normal.id).exists())
        assertTrue(files.noteDir(outside.id).exists())
    }

    @Test fun individualTrashNoteExtractionDoesNotRestoreItsFolderAndPermanentDeleteDoesNotDeleteOtherNotes() = runBlocking {
        val a = folder("A"); val first = note("First", a); val second = note("Second", a)
        repository.deleteFolderSubtree(a)
        repository.restoreNote(current(first.id))
        assertNull(current(first.id).folderId)
        assertNotNull(currentFolder(a).deletedAt)
        repository.permanentlyDeleteNote(second.id)
        assertNull(db.noteDao().getNoteById(second.id))
        assertNotNull(db.noteDao().getNoteById(first.id))
        assertTrue(files.noteDir(first.id).exists())
    }

    @Test fun invalidOrDeepOriginalLocationFallsBackToRootWhileExplicitInvalidDestinationRollsBack() = runBlocking {
        val parent = folder("Parent"); val a = folder("A", parent); val b = folder("B", a); val n = note("N", b)
        repository.deleteFolderSubtree(a)
        var deep: Long? = null
        repeat(9) { deep = folder("Depth-$it", deep) }
        repository.moveFolder(parent, deep)
        // Parent is now at level 10; restoring the two-level child tree underneath would exceed 10.
        val before = db.noteDao().getAllFoldersSnapshot()
        fails { repository.restoreFolderSubtree(a, parent) }
        assertEquals(before, db.noteDao().getAllFoldersSnapshot())
        fails { repository.restoreFolderSubtree(a, 9999) }
        fails { repository.restoreFolderSubtree(a, b) }
        repository.restoreFolderSubtree(a)
        assertNull(currentFolder(a).parentId)
        assertNull(currentFolder(b).deletedAt)
        assertNull(current(n.id).deletedAt)
    }

    @Test fun unavailableDestinationsCannotReceiveNewMovedOrCopiedActiveObjects() = runBlocking {
        val a = folder("A"); val liveFolder = folder("Live"); val n = note("N")
        repository.deleteFolderSubtree(a)
        fails { repository.createNote("Bad", a) }
        fails { repository.addFolder("Bad", a) }
        fails { repository.moveFolder(liveFolder, a) }
        fails { repository.moveNote(n, a) }
        fails { repository.copyNoteToFolder(n, a) }
        assertNull(current(n.id).folderId)
        assertEquals(1, db.noteDao().getAllNotesSnapshot().size)
    }

    @Test fun staleDeleteRestoreAndRenameActionsCannotDeleteAnActiveNoteOrResurrectTrash() = runBlocking {
        val n = note("N")
        repository.deleteNote(n)
        val trash = current(n.id)
        repository.deleteNote(n)
        repository.renameNote(n, "Stale")
        assertEquals(trash, current(n.id))
        repository.restoreNote(trash)
        fails { repository.deleteNote(trash) }
        assertNull(current(n.id).deletedAt)
        assertTrue(files.noteDir(n.id).exists())
    }

    @Test fun referenceInvalidationAndMetadataDeletionCommitTogetherWithoutDeletingTasks() = runBlocking {
        val a = folder("A"); val n = note("N", a)
        val noteTarget = ObjectIdentity(ObjectKinds.NOTE, n.uuid); val folderTarget = ObjectIdentity(ObjectKinds.FOLDER, db.noteDao().getFolderById(a)!!.uuid)
        val task = tasks().create(NewTask("Linked", links = listOf(TaskLinkInput(noteTarget, TaskLinkRoles.DESCRIPTION), TaskLinkInput(folderTarget, TaskLinkRoles.MATERIAL))))
        com.lavacrafter.notes.workspace.WorkspaceRepository(db.workspaceDao()).saveNoteLastSession(n.id, com.lavacrafter.notes.workspace.PaneDocumentViewState())
        assertNotNull(db.workspaceDao().getNoteLastSession(n.id))
        repository.deleteFolderSubtree(a)
        assertFalse(tasks().referencesTo(noteTarget).single().invalidated)
        assertEquals(TargetAvailability.IN_TRASH, libraryTargetResolvers(db.noteDao()).resolve(noteTarget).availability)
        repository.permanentlyDeleteFolderSubtree(a)
        val snapshot = tasks().snapshot()
        assertTrue(task in snapshot.tasks)
        assertTrue(snapshot.references.all { it.invalidated })
        assertNull(db.workspaceDao().getNoteLastSession(n.id))
        assertEquals(TargetAvailability.MISSING, libraryTargetResolvers(db.noteDao()).resolve(snapshot.references.first()).availability)
    }

    @Test fun invalidationFailureRollsBackMetadataReferencesAndNeverCleansFiles() = runBlocking {
        val a = folder("A"); val n = note("N", a)
        val target = ObjectIdentity(ObjectKinds.NOTE, n.uuid)
        tasks().create(NewTask("Linked", links = listOf(TaskLinkInput(target, TaskLinkRoles.MATERIAL))))
        repository.deleteFolderSubtree(a)
        val before = tasks().snapshot()
        val failing = library(object : TargetLifecycle {
            override suspend fun invalidate(target: ObjectIdentity) {
                TaskTargetLifecycle(db).invalidate(target)
                error("Injected relation-store failure")
            }
        })
        fails { failing.permanentlyDeleteFolderSubtree(a) }
        assertEquals(before, tasks().snapshot())
        assertNotNull(db.noteDao().getFolderById(a))
        assertNotNull(db.noteDao().getNoteById(n.id))
        assertTrue(files.noteDir(n.id).exists())
    }

    @Test fun cleanupFailureIsReportedAfterCommitAndOtherNotesAreStillCleaned() = runBlocking {
        val a = folder("A"); val first = note("First", a); val second = note("Second", a)
        val cleared = mutableListOf<Long>()
        val failing = library(clear = { id -> cleared += id; if (id == first.id) error("Cache failure") })
        failing.deleteFolderSubtree(a)
        val failure = runCatching { failing.permanentlyDeleteFolderSubtree(a) }.exceptionOrNull()
        assertTrue(failure is LibraryCleanupFailure)
        assertEquals(setOf(first.id), (failure as LibraryCleanupFailure).failuresByNoteId.keys)
        assertEquals(listOf(first.id, second.id), cleared)
        assertTrue(db.noteDao().getAllNotesSnapshot().isEmpty())
        assertFalse(files.noteDir(first.id).exists())
        assertFalse(files.noteDir(second.id).exists())
        repository.cleanupCommittedNotes(failure.failuresByNoteId.keys.toList())
    }

    @Test fun restoringNoteAfterOriginalFolderPermanentDeletionUsesRootAndNeverRevivesDeletedFolder() = runBlocking {
        val a = folder("A"); val n = note("N", a)
        repository.deleteNote(n)
        // Emulate an older-version folder removal, preserving a standalone note tombstone.
        db.noteDao().deleteFoldersByIds(listOf(a))
        repository.restoreNote(current(n.id))
        assertNull(current(n.id).folderId)
        assertNull(current(n.id).deletedAt)
        assertNull(db.noteDao().getFolderById(a))
    }
}
