package com.lavacrafter.notes.data.storagelab

import android.content.Context
import android.util.Log
import androidx.room.Room
import androidx.room.RoomDatabase
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.AssetCopyMode
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.BranchPageStore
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
 * #141 PR4: backups and note copies capture a note while no write of it is half done (A7), and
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

    /** Every file below [root] by relative path, with its bytes. */
    private fun contents(root: File): Map<String, List<Byte>> =
        root.walkTopDown().filter { it.isFile }.associate { it.relativeTo(root).invariantSeparatorsPath to it.readBytes().toList() }

    /**
     * Starts a stroke batch that stops inside the note's lock just before its page-log append: the
     * pending-sync marker and the legacy log already have the batch, the page store does not.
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
            assertTrue(
                "the stalled write should be half done on disk",
                lab.fileStore.branchPageLegacySyncFile(noteId, branchId).exists(),
            )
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
            // Restoring the packed files gives a note whose two copies agree on the whole batch.
            lab.noteDir.deleteRecursively()
            entries.filterKeys { it.startsWith(prefix) }.forEach { (name, bytes) ->
                File(lab.noteDir, name.removePrefix(prefix)).apply { parentFile?.mkdirs() }.writeBytes(bytes)
            }
            val restored = lab.observe()
            assertNull(restored.openError)
            assertEquals(setOf(1), restored.strokes.keys)
            assertEquals(restored.strokes, restored.legacyStrokes)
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
        val (copier, copied) = startBlocked { repository.copyNoteFiles(noteId, targetNoteId) }
        assertNull("the copy ran while a write held the source's lock", copied.get())

        write.finish()
        copier.join(10_000)
        copied.get()!!.getOrThrow()
        assertFalse(lab.fileStore.branchPageLegacySyncFile(targetNoteId, branchId).exists())
        assertEquals(contents(lab.noteDir), contents(lab.fileStore.noteDir(targetNoteId)))
    }

    @Test
    fun a7_aCaptureDoesNotChangeWhenTheNoteIsWrittenAfterTheLockIsReleased() = runBlocking {
        val repository = lab.newRepository()
        val page = firstPage()
        repository.appendMutations(noteId, listOf(add(1, page)))

        repository.readFrozenNoteFiles(noteId) { frozen ->
            val captured = contents(frozen)
            assertEquals(contents(lab.noteDir), captured)
            // Appends grow both logs in place; page-store compaction installs a new snapshot and
            // truncates the page log in place.
            repository.appendMutations(noteId, listOf(add(2, page)))
            BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf).compact(noteId, branchId)
            repository.appendMutations(noteId, listOf(add(3, page)))
            assertNotEquals(captured, contents(lab.noteDir))
            assertEquals(captured, contents(frozen))
        }
        Unit
    }

    @Test
    fun snapshotsAndAssetsAreLinkedEverythingElseIsCopied() {
        val root = Files.createTempDirectory("freeze-classes").toFile().also { cleanup += it }
        val fileStore = NoteContentFileStore(context, File(root, "notes"))
        val note = fileStore.ensureNoteDir(7L)
        val files = listOf(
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
            "pdf/doc.pdf", "pdf/doc.pdf.tmp", "images/a.webp",
            "quarantine/1-orphans/math.bin", "quarantine/1-orphans/reason.txt",
            "unknown.dat",
        )
        files.forEach { path -> File(note, path).apply { parentFile?.mkdirs() }.writeText(path) }
        val linked = mutableListOf<String>()
        val freezer = NoteFileFreezer(fileStore) { source, target ->
            linked += source.relativeTo(note).invariantSeparatorsPath
            source.copyTo(target)
            AssetCopyMode.HARD_LINK
        }

        val backup = freezer.newFrozenDir()
        val stats = freezer.freeze(7L, backup, NoteFileFreezer.Scope.BACKUP)!!
        assertEquals(
            setOf(
                "branches.bin", "page_id_allocator.bin", "page_defaults.bin", "preview.png", "math/math_snapshot.bin",
                "branches/main/snapshot.bin", "branches/main/page_content.bin", "branches/main/image_objects.bin",
                "branches/main/note_math_embeds.bin", "branches/main/manifest.bin",
                "branches/main/pages/5/g2/strokes.snapshot", "branches/main/pages/5/g2/objects.bin",
                "branches/main/pages/5/g2/math.bin", "branches/main/global/g2/strokes.snapshot",
                "branches/main/page_transactions/12.bin", "pdf/doc.pdf", "images/a.webp",
            ),
            linked.toSet(),
        )
        assertEquals(linked.size, stats.linked)
        assertEquals(files.size - linked.size, stats.copied)
        assertEquals(files.toSet(), contents(backup).keys)
        contents(backup).forEach { (path, bytes) -> assertEquals(path, String(bytes.toByteArray())) }
        freezer.discard(backup)
        assertFalse(backup.exists())

        val copy = freezer.newFrozenDir()
        freezer.freeze(7L, copy, NoteFileFreezer.Scope.COPY)
        assertEquals(files.filterNot { it.startsWith("quarantine/") }.toSet(), contents(copy).keys)
        freezer.discard(copy)

        assertNull(freezer.freeze(8L, freezer.newFrozenDir(), NoteFileFreezer.Scope.BACKUP))
    }

    @Test
    fun aRealHardLinkSharesTheSourceFileAndALoggedFallbackDoesNot() {
        ShadowLog.clear()
        val note = lab.noteDir
        val freezer = NoteFileFreezer(lab.fileStore) { source, target ->
            Files.createLink(target.toPath(), source.toPath())
            AssetCopyMode.HARD_LINK
        }
        val frozen = freezer.newFrozenDir()
        freezer.freeze(noteId, frozen, NoteFileFreezer.Scope.BACKUP)
        val snapshot = File(lab.fileStore.branchDir(noteId, branchId), "snapshot.bin")
        assertTrue(Files.isSameFile(snapshot.toPath(), File(frozen, snapshot.relativeTo(note).path).toPath()))
        val log = File(lab.fileStore.branchDir(noteId, branchId), "operation.bin")
        assertFalse(Files.isSameFile(log.toPath(), File(frozen, log.relativeTo(note).path).toPath()))
        freezer.discard(frozen)

        // D6: falling back to copies is a warning, so release builds keep it.
        val fallingBack = NoteFileFreezer(lab.fileStore) { source, target ->
            source.copyTo(target)
            AssetCopyMode.COPY
        }
        val copied = fallingBack.newFrozenDir()
        val stats = fallingBack.freeze(noteId, copied, NoteFileFreezer.Scope.BACKUP)!!
        fallingBack.discard(copied)
        assertEquals(0, stats.linked)
        assertTrue(stats.linkFallbacks > 0)
        val warning = ShadowLog.getLogsForTag("NoteAssets").single { it.type == Log.WARN }
        assertTrue(warning.msg, warning.msg.contains("noteFreeze noteId=$noteId") && warning.msg.contains("linkFallbacks=${stats.linkFallbacks}"))
    }

    @Test
    fun aNoteDeletedWhileItIsCapturedIsAbsentButAnUnreadableDirectoryFails() {
        // Permanent deletion does not take the note's lock: the backup skips the note, as it would
        // one deleted just before.
        val deleting = NoteFileFreezer(lab.fileStore) { _, _ ->
            lab.noteDir.deleteRecursively()
            throw java.io.IOException("source gone")
        }
        val gone = deleting.newFrozenDir()
        assertNull(deleting.freeze(noteId, gone, NoteFileFreezer.Scope.BACKUP))
        deleting.discard(gone)

        lab.initializeNote()
        val unreadable = lab.fileStore.branchDir(noteId, branchId)
        assertTrue(unreadable.setReadable(false))
        try {
            val freezer = NoteFileFreezer(lab.fileStore)
            val frozen = freezer.newFrozenDir()
            try {
                val failure = runCatching { freezer.freeze(noteId, frozen, NoteFileFreezer.Scope.BACKUP) }.exceptionOrNull()
                assertTrue("an unlistable directory was captured as empty: $failure", failure is java.io.IOException)
            } finally {
                freezer.discard(frozen)
            }
        } finally {
            unreadable.setReadable(true)
        }
    }

    @Test
    fun staleCapturesAreRemovedButRecentOnesAreLeftAlone() {
        val root = lab.fileStore.frozenNotesRoot()
        val stale = File(root, "stale-${UUID.randomUUID()}").apply { mkdirs(); File(this, "x").writeText("x") }
        stale.setLastModified(System.currentTimeMillis() - 2L * 24 * 60 * 60 * 1000)
        val recent = File(root, "recent-${UUID.randomUUID()}").apply { mkdirs() }
        cleanup += recent
        val freezer = NoteFileFreezer(lab.fileStore)
        val frozen = freezer.newFrozenDir()
        try {
            assertFalse(stale.exists())
            assertTrue(recent.exists())
            // A capture this process is using is never removed, however old.
            frozen.setLastModified(0L)
            freezer.newFrozenDir().also(freezer::discard)
            assertTrue(frozen.exists())
        } finally {
            freezer.discard(frozen)
        }
    }

    @Test
    fun aCopyOwnsItsSnapshotsAndLogs() = runBlocking {
        val repository = lab.newRepository()
        repository.appendMutations(noteId, listOf(add(1, firstPage())))
        val targetNoteId = noteId xor 1L
        cleanup += lab.fileStore.noteDir(targetNoteId)
        repository.copyNoteFiles(noteId, targetNoteId)

        val sourceFiles = lab.noteDir.walkTopDown().filter { it.isFile }.toList()
        assertTrue(sourceFiles.isNotEmpty())
        sourceFiles.forEach { source ->
            val target = File(lab.fileStore.noteDir(targetNoteId), source.relativeTo(lab.noteDir).path)
            assertArrayEquals(source.readBytes(), target.readBytes())
            assertFalse(source.path, Files.isSameFile(source.toPath(), target.toPath()))
        }
    }
}
