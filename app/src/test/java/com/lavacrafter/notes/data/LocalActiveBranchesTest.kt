// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import androidx.room.Room
import com.lavacrafter.notes.data.tasks.TaskSchema
import com.lavacrafter.notes.data.tasks.TaskTargetLifecycle
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.references.ObjectIdentity
import com.lavacrafter.notes.references.ObjectKinds
import com.lavacrafter.notes.references.TargetLifecycles
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The active branch is kept on the device, by note UUID; `branches.bin` only supplies the default. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class LocalActiveBranchesTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val main = DEFAULT_NOTE_BRANCH_ID
    private val noteId = 701L
    private val uuids = mutableMapOf(noteId to "uuid-a")
    private lateinit var root: File
    private lateinit var fileStore: NoteContentFileStore
    private lateinit var file: File
    private lateinit var local: LocalActiveBranches
    private lateinit var store: NoteBranchStore

    /** What another device, or an older version, would see: the registry alone. */
    private val registry get() = NoteBranchStore(fileStore, ProtoBuf)

    @Before
    fun setUp() {
        root = Files.createTempDirectory("local-active-branches").toFile()
        fileStore = NoteContentFileStore(context, File(root, "notes"))
        file = File(root, LocalActiveBranches.FILE_NAME)
        PageMetadataStore(fileStore, ProtoBuf).initializeNote(noteId, NotePageDefaults())
        restart()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun restart() {
        local = LocalActiveBranches(file) { uuids[it] }
        store = NoteBranchStore(fileStore, ProtoBuf, local)
    }

    private suspend fun create(name: String): String = store.commitCreatedBranch(noteId, store.createBranchDraft(noteId, name)).branchId

    private fun List<NoteBranchMeta>.active() = single { it.isActive }.branchId

    private suspend fun assertActive(expected: String) {
        assertEquals(expected, store.activeBranchId(noteId))
        assertEquals(expected, store.ensureBranches(noteId).active())
        assertEquals(expected, requireNotNull(store.readBranchesWithoutWrite(noteId)).active())
    }

    @Test
    fun theLocalRecordWinsAndReadingItNeverWritesTheRegistry() = runBlocking {
        val other = create("Other")
        registry.setActiveBranch(noteId, main)
        val before = fileStore.branchesFile(noteId).readBytes()
        assertActive(other)
        restart()
        assertActive(other)
        assertArrayEquals(before, fileStore.branchesFile(noteId).readBytes())
    }

    @Test
    fun switchingWritesBothAndReselectingWritesNeither() = runBlocking {
        val other = create("Other")
        assertEquals(main, store.setActiveBranch(noteId, main).active())
        assertEquals(main, registry.activeBranchId(noteId))
        assertEquals(main, local.get(noteId))
        val writes = mutableListOf<String>()
        StorageWriteProbe.observer = StorageWriteObserver { writes += it.file.name }
        try {
            store.setActiveBranch(noteId, main)
        } finally {
            StorageWriteProbe.observer = null
        }
        assertEquals(emptyList<String>(), writes)
        assertEquals(other, store.setActiveBranch(noteId, other).active())
    }

    @Test
    fun selectingTheRegistrysBranchStillUpdatesTheRecord() = runBlocking {
        val other = create("Other")
        registry.setActiveBranch(noteId, main)
        assertEquals(main, store.setActiveBranch(noteId, main).active())
        assertEquals(main, local.get(noteId))
        restart()
        assertActive(main)
        assertEquals(2, store.ensureBranches(noteId).map { it.branchId }.filter { it == main || it == other }.size)
    }

    @Test
    fun aRecordOfADeletedBranchFallsBackToTheRegistry() = runBlocking {
        val other = create("Other")
        registry.deleteBranch(noteId, other)
        assertEquals(other, local.get(noteId))
        assertActive(main)
    }

    @Test
    fun creatingAndDeletingBranchesMovesTheRecord() = runBlocking {
        val other = create("Other")
        assertEquals(other, local.get(noteId))
        // The registry names main, but here the deleted branch is the active one.
        registry.setActiveBranch(noteId, main)
        val third = create("Third")
        assertEquals(third, local.get(noteId))
        val result = store.deleteBranch(noteId, third)
        assertEquals(result.activeBranchId, local.get(noteId))
        assertActive(result.activeBranchId)
    }

    @Test
    fun deletingAnInactiveBranchOrRenamingKeepsTheLocalBranch() = runBlocking {
        val other = create("Other")
        val third = create("Third")
        store.setActiveBranch(noteId, other)
        registry.setActiveBranch(noteId, third)
        assertEquals(other, store.renameBranch(noteId, other, "Renamed").active())
        assertEquals(other, store.deleteBranch(noteId, third).activeBranchId)
        assertActive(other)
    }

    /** A copied note has another UUID, a restored backup is on a device without a record. */
    @Test
    fun aCopyOrARestoreUsesTheRegistry() = runBlocking {
        val other = create("Other")
        registry.setActiveBranch(noteId, main)
        fileStore.copyNoteFilesTo(noteId, fileStore.noteDir(702L))
        uuids[702L] = "uuid-b"
        assertEquals(main, store.activeBranchId(702L))
        assertActive(other)
        file.delete()
        restart()
        assertActive(main)
    }

    @Test
    fun aNoteWithoutAUuidUsesTheRegistry() = runBlocking {
        uuids.clear()
        restart()
        val other = create("Other")
        assertActive(other)
        registry.setActiveBranch(noteId, main)
        assertActive(main)
        assertEquals(false, file.exists())
    }

    @Test
    fun anUnreadableFileCountsAsEmpty() = runBlocking {
        val other = create("Other")
        file.writeText("corrupt")
        registry.setActiveBranch(noteId, main)
        restart()
        assertActive(main)
        store.setActiveBranch(noteId, other)
        restart()
        assertActive(other)
    }

    /** A record that could not be updated must not override the registry, which was, after a restart. */
    @Test
    fun aFailedWriteLeavesNoStaleRecord() = runBlocking {
        val other = create("Other")
        StorageWriteProbe.observer = StorageWriteObserver { if (it.file == file) throw IOException("injected") }
        try {
            store.setActiveBranch(noteId, main)
        } finally {
            StorageWriteProbe.observer = null
        }
        assertActive(main)
        restart()
        assertActive(main)
        store.setActiveBranch(noteId, other)
        restart()
        assertEquals(other, local.get(noteId))
    }

    @Test
    fun permanentlyDeletingAFolderWritesTheFileOnce() = runBlocking {
        val db = database()
        try {
            val dao = db.noteDao()
            val records = LocalActiveBranches(file, dao::getNoteUuid)
            val library = LibraryRepository(
                dao, fileStore, AppPreferences(context), db, TargetLifecycles(listOf(TaskTargetLifecycle(db), records)),
            )
            val folderId = dao.insertFolder(FolderEntity(name = "Gone", deletedAt = 1L))
            val ids = List(3) { dao.insertNote(NoteEntity(title = "Note $it", folderId = folderId, deletedAt = 1L)) }
            val keptId = dao.insertNote(NoteEntity(title = "Kept", folderId = null))
            (ids + keptId).forEach { records.set(it, "b") }
            var writes = 0
            StorageWriteProbe.observer = StorageWriteObserver {
                if (it.file == file && it.phase == StorageWritePhase.AFTER) writes++
            }
            try {
                library.permanentlyDeleteFolderSubtree(folderId)
            } finally {
                StorageWriteProbe.observer = null
            }
            assertEquals(1, writes)
            assertEquals(listOf(null, null, null, "b"), (ids + keptId).map { records.get(it) })
        } finally {
            db.close()
        }
    }

    private fun database(): AppDatabase =
        Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).addCallback(object : androidx.room.RoomDatabase.Callback() {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) { TaskSchema.initialize(db) }
        }).allowMainThreadQueries().build()

    @Test
    fun permanentlyDeletingANoteClearsItsRecord() = runBlocking {
        val db = database()
        try {
            val dao = db.noteDao()
            val records = LocalActiveBranches(file, dao::getNoteUuid)
            val library = LibraryRepository(
                dao, fileStore, AppPreferences(context), db, TargetLifecycles(listOf(TaskTargetLifecycle(db), records)),
            )
            val uuid = newLibraryUuid()
            val id = dao.insertNote(NoteEntity(title = "Gone", folderId = null, uuid = uuid))
            val keptId = dao.insertNote(NoteEntity(title = "Kept", folderId = null))
            records.set(id, "b1")
            records.set(keptId, "b2")
            library.deleteNote(requireNotNull(dao.getNoteById(id)))
            assertEquals("the Trash keeps it", "b1", records.get(id))
            library.permanentlyDeleteNote(id)
            assertNull(records.get(id))

            // A restored backup brings the UUID back under a new local ID.
            val restoredId = dao.insertNote(NoteEntity(title = "Back", folderId = null, uuid = uuid))
            val reopened = LocalActiveBranches(file, dao::getNoteUuid)
            assertNull(reopened.get(restoredId))
            assertEquals("b2", reopened.get(keptId))

            // Only notes: a folder's UUID is another namespace.
            reopened.invalidate(ObjectIdentity(ObjectKinds.FOLDER, requireNotNull(dao.getNoteUuid(keptId))))
            assertEquals("b2", reopened.get(keptId))
        } finally {
            db.close()
        }
    }
}
