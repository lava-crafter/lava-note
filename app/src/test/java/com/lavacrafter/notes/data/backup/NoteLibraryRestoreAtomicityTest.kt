// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.backup

import androidx.room.Room
import androidx.room.RoomDatabase
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteDirStaging
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.StorageWriteEvent
import com.lavacrafter.notes.data.StorageWriteKind
import com.lavacrafter.notes.data.StorageWriteObserver
import com.lavacrafter.notes.data.StorageWritePhase
import com.lavacrafter.notes.data.StorageWriteProbe
import com.lavacrafter.notes.data.tasks.TaskSchema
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipException

/** A restore leaves either all of the archive or nothing, whatever stops it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteLibraryRestoreAtomicityTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var sourceDatabase: AppDatabase
    private lateinit var targetDatabase: AppDatabase
    private lateinit var root: File
    private lateinit var sourceFiles: NoteContentFileStore
    private lateinit var targetFiles: NoteContentFileStore

    private val taskBootstrap = object : RoomDatabase.Callback() {
        override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) { TaskSchema.initialize(db) }
    }

    @Before
    fun setUp() {
        sourceDatabase = database()
        targetDatabase = database()
        root = Files.createTempDirectory("restore-atomicity").toFile()
        sourceFiles = NoteContentFileStore(context, File(root, "source"))
        targetFiles = NoteContentFileStore(context, File(root, "target"))
    }

    @After
    fun tearDown() {
        StorageWriteProbe.observer = null
        sourceDatabase.close()
        targetDatabase.close()
        root.deleteRecursively()
    }

    private fun database(): AppDatabase = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
        .allowMainThreadQueries()
        .addCallback(taskBootstrap)
        .build()

    /** Two notes with files, one without a directory. */
    private fun exportLibrary(): ByteArray = runBlocking {
        listOf("First", "Second").forEach { title ->
            val id = sourceDatabase.noteDao().insertNote(NoteEntity(title = title, folderId = null))
            File(sourceFiles.ensureNoteDir(id), "branches.bin").writeText("branches of $title")
            File(sourceFiles.ensurePdfAssetsDir(id), "doc.pdf").writeText("pdf of $title")
            sourceFiles.previewFile(id).writeText("preview of $title")
        }
        sourceDatabase.noteDao().insertNote(NoteEntity(title = "Empty", folderId = null))
        ByteArrayOutputStream().also { NoteLibraryBackupService(context, sourceDatabase, sourceFiles).exportTo(it) }.toByteArray()
    }

    private fun import(archive: ByteArray): NoteLibraryBackupImportResult = runBlocking {
        NoteLibraryBackupService(context, targetDatabase, targetFiles).importFrom(ByteArrayInputStream(archive))
    }

    private fun assertNothingRestored() = runBlocking {
        assertTrue(targetDatabase.noteDao().getAllNotesSnapshot().isEmpty())
        assertTrue(targetDatabase.noteDao().getAllFoldersSnapshot().isEmpty())
        assertEquals(emptyList<Long>(), targetFiles.noteDirectoryIds())
        assertTrue(targetFiles.noteStagingRoot().listFiles().orEmpty().isEmpty())
    }

    @Test
    fun aRestoreKeepsTheFilesAndReportsANoteWithoutAny() = runBlocking {
        val result = import(exportLibrary())
        assertEquals(3, result.noteCount)
        assertEquals(1, result.notesWithoutFiles)
        val notes = targetDatabase.noteDao().getAllNotesSnapshot().associateBy { it.title }
        val first = notes.getValue("First")
        assertEquals("branches of First", targetFiles.branchesFile(first.id).readText())
        assertEquals("pdf of First", File(targetFiles.pdfAssetsDir(first.id), "doc.pdf").readText())
        assertEquals(targetFiles.previewFile(first.id).absolutePath, first.previewPath)
        assertFalse(File(targetFiles.noteDir(first.id), NoteDirStaging.MARKER_NAME).exists())
        assertFalse(targetFiles.noteDir(notes.getValue("Empty").id).exists())
        assertTrue(targetFiles.noteStagingRoot().listFiles().orEmpty().isEmpty())
    }

    /** ZipInputStream alone reports a normal end there; the old import made the later notes empty. */
    @Test
    fun anArchiveCutBetweenTwoEntriesRestoresNothing() {
        val archive = exportLibrary()
        val cut = lastLocalHeaderOffset(archive)
        try {
            import(archive.copyOf(cut))
            fail("a cut archive was restored")
        } catch (expected: ZipException) {
        }
        assertNothingRestored()
    }

    @Test
    fun aFailureAfterANoteIsInPlaceRemovesItWithTheRows() {
        val archive = exportLibrary()
        var adopted = 0
        val notesRoot = targetFiles.notesRootDir().absoluteFile
        val deletions = mutableListOf<Boolean>()
        StorageWriteProbe.observer = StorageWriteObserver { event ->
            if (event.kind == StorageWriteKind.NOTE_DIR_ADOPT && event.phase == StorageWritePhase.AFTER && ++adopted == 2) {
                throw IOException("injected")
            }
            if (event.kind == StorageWriteKind.DELETE_TREE && event.phase == StorageWritePhase.AFTER &&
                event.file.absoluteFile.parentFile == notesRoot
            ) synchronized(deletions) { deletions += targetDatabase.inTransaction() }
        }
        try {
            import(archive)
            fail("the injected failure was swallowed")
        } catch (expected: IOException) {
            assertEquals("injected", expected.message)
        }
        StorageWriteProbe.observer = null
        assertEquals(2, adopted)
        // Both directories that moved into place, deleted before the transaction let go of the write
        // lock: after it, another note could already have been given one of their IDs.
        assertEquals(listOf(true, true), deletions)
        assertNothingRestored()
    }

    /** Files and the marker are durable before the transaction; the renames and the notes root fsync happen in it. */
    @Test
    fun everyFileIsDurableBeforeTheTransactionAndThePlacementInsideIt() {
        val archive = exportLibrary()
        val events = mutableListOf<Pair<StorageWriteEvent, Boolean>>()
        StorageWriteProbe.observer = StorageWriteObserver { event ->
            if (event.phase == StorageWritePhase.AFTER) synchronized(events) { events += event to targetDatabase.inTransaction() }
        }
        import(archive)
        StorageWriteProbe.observer = null

        val copies = events.filter { it.first.kind == StorageWriteKind.COPY }
        assertEquals(6, copies.size)
        assertTrue(copies.all { !it.second && it.first.fsyncs == 1 })
        val markers = events.filter { it.first.kind == StorageWriteKind.MARKER_WRITE }
        assertEquals(2, markers.size)
        assertTrue(markers.none { it.second })
        val adoptions = events.filter { it.first.kind == StorageWriteKind.NOTE_DIR_ADOPT }
        assertEquals(2, adoptions.size)
        assertTrue(adoptions.all { it.second })
        val notesRoot = targetFiles.notesRootDir().absoluteFile
        val rootSync = events.indexOfLast { it.first.kind == StorageWriteKind.DIRECTORY_SYNC && it.first.file.absoluteFile == notesRoot }
        assertTrue("the notes root was not fsynced", rootSync >= 0)
        assertTrue(events[rootSync].second)
        assertTrue(rootSync > events.indexOfLast { it.first.kind == StorageWriteKind.NOTE_DIR_ADOPT })
        val clears = events.filter { it.first.kind == StorageWriteKind.MARKER_CLEAR }
        assertEquals(2, clears.size)
        assertTrue(clears.none { it.second })
    }

    /**
     * A rolled-back insert hands its row ID out again. Files left at that ID by a crash must not
     * become part of the note restored under it; the old import merged the archive into them.
     */
    @Test
    fun filesLeftAtTheNextNoteIdAreMovedAside() = runBlocking {
        val archive = exportLibrary()
        File(targetFiles.ensureNoteDir(1L), "left-over.bin").writeText("crash leftover")
        import(archive)
        val first = targetDatabase.noteDao().getAllNotesSnapshot().single { it.title == "First" }
        assertEquals(1L, first.id)
        assertFalse(File(targetFiles.noteDir(1L), "left-over.bin").exists())
        assertEquals("branches of First", targetFiles.branchesFile(1L).readText())
        val movedAside = targetFiles.noteOrphansRoot().listFiles().orEmpty().single()
        assertTrue(movedAside.name.startsWith("1-"))
        assertEquals("crash leftover", File(movedAside, "left-over.bin").readText())
    }

    /** What a process killed before the commit or right after it leaves is sorted out by the next import. */
    @Test
    fun leftoversOfAKilledRestoreAreRemovedFirst() = runBlocking {
        val deadStaging = File(targetFiles.noteStagingRoot(), "dead").apply { mkdirs() }
        File(deadStaging, "branches.bin").writeText("half")
        val uncommitted = targetFiles.ensureNoteDir(77L)
        File(uncommitted, NoteDirStaging.MARKER_NAME).createNewFile()
        File(uncommitted, "branches.bin").writeText("uncommitted")
        val committedId = targetDatabase.noteDao().insertNote(NoteEntity(title = "Committed", folderId = null))
        val committed = targetFiles.ensureNoteDir(committedId)
        File(committed, NoteDirStaging.MARKER_NAME).createNewFile()
        File(committed, "branches.bin").writeText("committed")

        import(exportLibrary())

        assertFalse(deadStaging.exists())
        assertFalse(uncommitted.exists())
        assertFalse(File(committed, NoteDirStaging.MARKER_NAME).exists())
        assertEquals("committed", File(committed, "branches.bin").readText())
    }

    private fun lastLocalHeaderOffset(bytes: ByteArray): Int {
        fun u16(at: Int) = (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)
        fun u32(at: Int) = u16(at).toLong() or (u16(at + 2).toLong() shl 16)
        val end = (bytes.size - 22 downTo 0).first { u32(it) == 0x06054b50L }
        var at = u32(end + 16).toInt()
        var last = 0
        while (u32(at) == 0x02014b50L) {
            last = maxOf(last, u32(at + 42).toInt())
            at += 46 + u16(at + 28) + u16(at + 30) + u16(at + 32)
        }
        return last
    }
}
