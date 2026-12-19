// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import android.util.Log
import androidx.room.Room
import androidx.room.RoomDatabase
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.FrozenNoteFiles
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.NoteFileFreezer
import com.lavacrafter.notes.data.OpType
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.StorageWriteEvent
import com.lavacrafter.notes.data.StorageWriteKind
import com.lavacrafter.notes.data.StorageWriteObserver
import com.lavacrafter.notes.data.StorageWritePhase
import com.lavacrafter.notes.data.StorageWriteProbe
import com.lavacrafter.notes.data.backup.NoteLibraryBackupService
import com.lavacrafter.notes.data.tasks.TaskSchema
import com.lavacrafter.notes.manager.StrokeManager
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * Backups and note copies capture a note while no write of it is half done, and
 * hard links that fall back to copies are logged in every build (D6).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class NoteFileFreezeTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var lab: StorageLab
    private val noteId get() = lab.noteId
    private val branchId get() = lab.branchId
    private val cleanup = mutableListOf<File>()

    @Before
    fun setUp() {
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        lab.initializeNote()
        lab.activatePageStore()
    }

    @After
    fun tearDown() {
        StorageWriteProbe.observer = null
        lab.close()
        cleanup.forEach { it.deleteRecursively() }
    }

    private fun firstPage(): PageContentData =
        BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf).readManifest(noteId, branchId).pages.minBy { it.pageIndex }

    private fun add(id: Int, page: PageContentData) =
        BranchNoteMutation(branchId, OpType.ADD, StorageLab.stroke(id, page.pageId, page.pageIndex))

    /** Every file of a capture by relative path, with its captured bytes. */
    private fun contents(frozen: FrozenNoteFiles): Map<String, List<Byte>> =
        frozen.entries.filterNot { it is FrozenNoteFiles.Entry.EmptyDirectory }
            .associate { entry -> entry.path to frozen.open(entry).use { it.readBytes() }.toList() }

    /** Every file below [root] by relative path, with its bytes. */
    private fun contents(root: File): Map<String, List<Byte>> =
        root.walkTopDown().filter { it.isFile }.associate { it.relativeTo(root).invariantSeparatorsPath to it.readBytes().toList() }

    /** [contents] as a capture or copy takes them: without the page store's kept previous versions and retired legacy files. */
    private fun capturable(root: File): Map<String, List<Byte>> =
        contents(root).filterKeys { !it.endsWith(".prev") && "/legacy_retired/" !in it }

    /**
     * Starts a stroke batch that stops inside the note's lock just before its page-log append: the
     * page store does not have the batch yet.
     */
    private inner class StalledWrite(repository: NoteContentRepository, page: PageContentData) {
        val reached = CountDownLatch(1)
        private val release = CountDownLatch(1)
        private val failure = AtomicReference<Throwable?>()
        private val writer: Thread

        init {
            StorageWriteProbe.observer = object : StorageWriteObserver {
                override fun onEvent(event: StorageWriteEvent) {
                    if (event.kind == StorageWriteKind.APPEND && event.phase == StorageWritePhase.BEFORE &&
                        event.file.name == "strokes.ops" && reached.count > 0
                    ) {
                        reached.countDown()
                        release.await(10, TimeUnit.SECONDS)
                    }
                }
            }
            writer = thread(name = "stalled-write") {
                try {
                    runBlocking { repository.appendMutations(noteId, listOf(add(1, page))) }
                } catch (error: Throwable) {
                    failure.set(error)
                }
            }
            assertTrue("the write never reached the page log", reached.await(10, TimeUnit.SECONDS))
        }

        fun finish() {
            release.countDown()
            writer.join(10_000)
            StorageWriteProbe.observer = null
            failure.get()?.let { throw it }
        }
    }

    /** Runs [block] on another thread; returns once it is known to be waiting, or has finished. */
    private fun <T> startBlocked(block: suspend () -> T): Pair<Thread, AtomicReference<Result<T>?>> {
        val result = AtomicReference<Result<T>?>()
        val worker = thread(name = "capture") { result.set(runCatching { runBlocking { block() } }) }
        worker.join(300)
        return worker to result
    }

    @Test
    fun a7_backupWaitsForAWriteHoldingTheNoteLockAndPacksItWhole() {
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) { TaskSchema.initialize(db) }
            })
            .build()
        try {
            runBlocking {
                database.noteDao().insertNote(
                    NoteEntity(id = noteId, title = "A7", folderId = null, createdAt = 1L, deletedAt = null),
                )
            }
            val repository = lab.newRepository()
            val service = NoteLibraryBackupService(
                context = context,
                database = database,
                fileStore = lab.fileStore,
                noteFiles = repository,
            )
            val write = StalledWrite(repository, firstPage())
            val (exporter, exported) = startBlocked {
                ByteArrayOutputStream().also { service.exportTo(it) }.toByteArray()
            }
            assertNull("the export packed the note while a write held its lock", exported.get())

            write.finish()
            exporter.join(10_000)
            val zip = exported.get()!!.getOrThrow()

            val entries = mutableMapOf<String, ByteArray>()
            ZipInputStream(ByteArrayInputStream(zip)).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    if (!entry.isDirectory) entries[entry.name] = input.readBytes()
                }
            }
            val prefix = "notes/$noteId/"
            assertFalse(
                "the backup holds a pending-sync marker: ${entries.keys}",
                entries.keys.any { it.endsWith("page_legacy_sync.pending") },
            )
            assertFalse("the backup holds retired legacy files: ${entries.keys}", entries.keys.any { "/legacy_retired/" in it })
            // Restoring the packed files gives a note with the whole batch.
            lab.noteDir.deleteRecursively()
            entries.filterKeys { it.startsWith(prefix) }.forEach { (name, bytes) ->
                File(lab.noteDir, name.removePrefix(prefix)).apply { parentFile?.mkdirs() }.writeBytes(bytes)
            }
            val restored = lab.observe()
            assertNull(restored.openError)
            assertEquals(setOf(1), restored.strokes.keys)
        } finally {
            database.close()
        }
    }

    @Test
    fun a7_noteCopyWaitsForAWriteHoldingTheSourceLock() {
        val repository = lab.newRepository()
        val targetNoteId = noteId xor 1L
        cleanup += lab.fileStore.noteDir(targetNoteId)
        val write = StalledWrite(repository, firstPage())
        val (copier, copied) = startBlocked { repository.copyNoteFilesTo(noteId, lab.fileStore.noteDir(targetNoteId)) }
        assertNull("the copy ran while a write held the source's lock", copied.get())

        write.finish()
        copier.join(10_000)
        copied.get()!!.getOrThrow()
        assertFalse(lab.fileStore.branchPageLegacySyncFile(targetNoteId, branchId).exists())
        // A copy leaves out the page store's kept previous versions and the retired legacy files.
        assertEquals(capturable(lab.noteDir), contents(lab.fileStore.noteDir(targetNoteId)))
    }

    @Test
    fun a7_aCaptureDoesNotChangeWhenTheNoteIsWrittenAfterTheLockIsReleased() = runBlocking {
        val repository = lab.newRepository()
        val page = firstPage()
        repository.appendMutations(noteId, listOf(add(1, page)))
        val asset = File(lab.fileStore.ensurePdfAssetsDir(noteId), "doc.pdf").apply { writeText("pdf") }

        repository.readFrozenNoteFiles(noteId) { frozen ->
            val captured = contents(frozen)
            assertEquals(capturable(lab.noteDir), captured)
            // Garbage collection unlinks an asset; the held descriptor keeps its bytes.
            assertTrue(asset.delete())
            // Appends grow the logs in place; page-store compaction installs a new snapshot and
            // truncates the page log in place.
            repository.appendMutations(noteId, listOf(add(2, page)))
            BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf).compact(noteId, branchId)
            repository.appendMutations(noteId, listOf(add(3, page)))
            assertNotEquals(captured, contents(lab.noteDir))
            assertEquals(captured, contents(frozen))
        }
        Unit
    }

    private val classifiedFiles = listOf(
        "branches.bin", "page_id_allocator.bin", "page_defaults.bin", "preview.png", "preview.stale",
        "math/math_snapshot.bin",
        "branches/main/snapshot.bin", "branches/main/snapshot.bin.new", "branches/main/operation.bin",
        "branches/main/page_content.bin", "branches/main/page_content.bin.bak", "branches/main/image_objects.bin",
        "branches/main/note_math_embeds.bin", "branches/main/manifest.bin", "branches/main/page_legacy_sync.pending",
        "branches/main/legacy_compaction.pending",
        "branches/main/pages/5/g2/strokes.snapshot", "branches/main/pages/5/g2/strokes.ops",
        "branches/main/pages/5/g2/objects.bin", "branches/main/pages/5/g2/math.bin",
        "branches/main/global/g2/strokes.snapshot", "branches/main/global/g2/strokes.ops",
        "branches/main/page_transactions/12.bin", "branches/main/page_transactions/12.bin.new",
        // Appended to, so copied under the lock like the other logs.
        "branches/main/commit.log",
        "pdf/doc.pdf", "pdf/doc.pdf.tmp", "images/a.webp",
        "quarantine/1-orphans/math.bin", "quarantine/1-orphans/reason.txt",
        "unknown.dat",
    )
    private val heldFiles = setOf(
        "branches.bin", "page_id_allocator.bin", "page_defaults.bin", "preview.png", "math/math_snapshot.bin",
        "branches/main/snapshot.bin", "branches/main/page_content.bin", "branches/main/image_objects.bin",
        "branches/main/note_math_embeds.bin", "branches/main/manifest.bin",
        "branches/main/pages/5/g2/strokes.snapshot", "branches/main/pages/5/g2/objects.bin",
        "branches/main/pages/5/g2/math.bin", "branches/main/global/g2/strokes.snapshot",
        "branches/main/page_transactions/12.bin", "pdf/doc.pdf", "images/a.webp",
    )

    private fun classifiedNote(): NoteContentFileStore {
        val root = Files.createTempDirectory("freeze-classes").toFile().also { cleanup += it }
        val fileStore = NoteContentFileStore(context, File(root, "notes"))
        val note = fileStore.ensureNoteDir(7L)
        classifiedFiles.forEach { path -> File(note, path).apply { parentFile?.mkdirs() }.writeText(path) }
        File(note, "images/empty").mkdirs()
        return fileStore
    }

    @Test
    fun snapshotsAndAssetsAreHeldEverythingElseIsCopied() {
        val fileStore = classifiedNote()
        val freezer = NoteFileFreezer(fileStore)

        freezer.freeze(7L, NoteFileFreezer.Scope.BACKUP)!!.use { backup ->
            assertEquals(heldFiles, backup.entries.filterIsInstance<FrozenNoteFiles.Entry.Held>().map { it.path }.toSet())
            assertEquals(
                classifiedFiles.toSet() - heldFiles,
                backup.entries.filterIsInstance<FrozenNoteFiles.Entry.Copied>().map { it.path }.toSet(),
            )
            assertEquals(listOf("images/empty"), backup.entries.filterIsInstance<FrozenNoteFiles.Entry.EmptyDirectory>().map { it.path })
            contents(backup).forEach { (path, bytes) -> assertEquals(path, String(bytes.toByteArray())) }
            // Held files can be read again, as the backup and a copy each may.
            val held = backup.entries.first { it is FrozenNoteFiles.Entry.Held }
            assertEquals(held.path, backup.open(held).use { String(it.readBytes()) })
        }
        assertEquals(emptyList<File>(), fileStore.frozenNotesRoot().listFiles().orEmpty().toList())

        freezer.freeze(7L, NoteFileFreezer.Scope.COPY)!!.use { copy ->
            assertEquals(classifiedFiles.filterNot { it.startsWith("quarantine/") }.toSet(), contents(copy).keys)
        }
        assertNull(freezer.freeze(8L, NoteFileFreezer.Scope.BACKUP))
    }

    @Test
    fun beyondTheHeldFileLimitTheRestIsCopied() {
        val fileStore = classifiedNote()
        NoteFileFreezer(fileStore, maxHeldFiles = 3).freeze(7L, NoteFileFreezer.Scope.BACKUP)!!.use { frozen ->
            assertEquals(3, frozen.entries.count { it is FrozenNoteFiles.Entry.Held })
            assertEquals(classifiedFiles.toSet(), contents(frozen).keys)
            contents(frozen).forEach { (path, bytes) -> assertEquals(path, String(bytes.toByteArray())) }
        }
    }

    @Test
    fun d6_aNoteCopyCopiesItsAssetsWithoutAWarning() {
        ShadowLog.clear()
        val root = Files.createTempDirectory("freeze-d6").toFile().also { cleanup += it }
        val fileStore = NoteContentFileStore(context, File(root, "notes"))
        File(fileStore.ensurePdfAssetsDir(1L), "doc.pdf").writeText("pdf")
        File(fileStore.ensureImageAssetsDir(1L), "a.webp").writeText("image")
        fileStore.copyNoteFilesTo(1L, fileStore.noteDir(2L))

        assertEquals("pdf", File(fileStore.pdfAssetsDir(2L), "doc.pdf").readText())
        assertEquals("image", File(fileStore.imageAssetsDir(2L), "a.webp").readText())
        // No hard link is tried, so nothing falls back.
        assertTrue(ShadowLog.getLogsForTag("NoteAssets").none { it.type == Log.WARN })
    }

    @Test
    fun aNoteDeletedWhileItIsCapturedIsAbsentButAnUnreadableDirectoryFails() {
        // Permanent deletion does not take the note's lock: the backup skips the note, as it would
        // one deleted just before.
        val deleting = NoteFileFreezer(lab.fileStore, beforeCapture = { lab.noteDir.deleteRecursively() })
        assertNull(deleting.freeze(noteId, NoteFileFreezer.Scope.BACKUP))

        lab.initializeNote()
        val unreadable = lab.fileStore.branchDir(noteId, branchId)
        assertTrue(unreadable.setReadable(false))
        try {
            val failure = runCatching { NoteFileFreezer(lab.fileStore).freeze(noteId, NoteFileFreezer.Scope.BACKUP) }.exceptionOrNull()
            assertTrue("an unlistable directory was captured as empty: $failure", failure is java.io.IOException)
        } finally {
            unreadable.setReadable(true)
        }
        assertEquals(emptyList<File>(), lab.fileStore.frozenNotesRoot().listFiles().orEmpty().toList())
    }

    @Test
    fun staleScratchDirectoriesAreRemovedButRecentOnesAreLeftAlone() {
        val root = lab.fileStore.frozenNotesRoot()
        val stale = File(root, "stale-${UUID.randomUUID()}").apply { mkdirs(); File(this, "x").writeText("x") }
        stale.setLastModified(System.currentTimeMillis() - 2L * 24 * 60 * 60 * 1000)
        val recent = File(root, "recent-${UUID.randomUUID()}").apply { mkdirs() }
        cleanup += recent
        val freezer = NoteFileFreezer(lab.fileStore)
        freezer.freeze(noteId, NoteFileFreezer.Scope.BACKUP)!!.use { first ->
            assertFalse(stale.exists())
            assertTrue(recent.exists())
            // A capture this process is using is never removed, however old.
            first.scratch.setLastModified(0L)
            freezer.freeze(noteId, NoteFileFreezer.Scope.BACKUP)!!.close()
            assertTrue(first.scratch.exists())
        }
    }

    @Test
    fun aCopyOwnsItsSnapshotsAndLogs() = runBlocking {
        val repository = lab.newRepository()
        repository.appendMutations(noteId, listOf(add(1, firstPage())))
        val targetNoteId = noteId xor 1L
        cleanup += lab.fileStore.noteDir(targetNoteId)
        repository.copyNoteFilesTo(noteId, lab.fileStore.noteDir(targetNoteId))

        // Without the kept previous versions, see [isRedundantPreviousFile], and the retired legacy files.
        val sourceFiles = lab.noteDir.walkTopDown()
            .filter { it.isFile && !it.name.endsWith(".prev") && "legacy_retired" !in it.invariantSeparatorsPath }.toList()
        assertTrue(sourceFiles.isNotEmpty())
        sourceFiles.forEach { source ->
            val target = File(lab.fileStore.noteDir(targetNoteId), source.relativeTo(lab.noteDir).path)
            assertArrayEquals(source.readBytes(), target.readBytes())
            assertFalse(source.path, Files.isSameFile(source.toPath(), target.toPath()))
        }
    }
}
