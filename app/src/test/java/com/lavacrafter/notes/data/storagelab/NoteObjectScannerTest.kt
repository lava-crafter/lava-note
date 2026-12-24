// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.NoteBranchStore
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.NoteLockHold
import com.lavacrafter.notes.data.NoteLockMode
import com.lavacrafter.notes.data.NoteLockProbe
import com.lavacrafter.notes.data.OpType
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.StorageCorruptionException
import com.lavacrafter.notes.data.StorageWriteKind
import com.lavacrafter.notes.data.StorageWritePhase
import com.lavacrafter.notes.data.sync.NoteObjectScan
import com.lavacrafter.notes.data.sync.NoteObjectScanner
import com.lavacrafter.notes.data.sync.NoteReadLock
import com.lavacrafter.notes.data.sync.PageHashCache
import com.lavacrafter.notes.data.sync.PageHashes
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.DEFAULT_MATH_WORKSPACE_ID
import com.lavacrafter.notes.math.DEFAULT_MATH_WORKSPACE_PAGE_ID
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.sync.engine.SyncIndex
import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.note.NoteObjectCodec
import com.lavacrafter.notes.sync.note.NoteObjectKey
import com.lavacrafter.notes.sync.state.InMemorySyncStateStore
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.zip.GZIPInputStream
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * [NoteObjectScanner] on real page stores: a scan that uses its cache must find what one without a
 * cache finds, after any change and any crash, while reading only the pages that changed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class NoteObjectScannerTest {
    private val uuid = UUID.randomUUID().toString()
    private lateinit var context: Context
    private lateinit var lab: StorageLab
    private lateinit var state: ModelState
    private lateinit var repository: NoteContentRepository
    private lateinit var cacheDirectory: File

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        cacheDirectory = NoteObjectScanner.cacheDirectory(context.noBackupFilesDir)
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        lab.initializeNote()
        lab.activatePageStore()
        repository = lab.newRepository()
        state = ModelState(lab.observe().pages, emptyMap())
    }

    @After
    fun tearDown() {
        lab.close()
        cacheDirectory.deleteRecursively()
    }

    private fun apply(vararg ops: Op) = runBlocking {
        ops.forEach { op -> state = op.expected(state, op.run(repository, lab, state)) }
    }

    /** Page files the last [scan] read, as `<page ID>/<file>`; `global` for the global shard. */
    private val pageFilesRead = mutableListOf<String>()
    private var manifestsRead = 0

    /** A scanner as a new process has it, with a clock an hour ahead so that every file counts as settled. */
    private fun scanner(
        directory: File = cacheDirectory,
        now: () -> Long = { System.currentTimeMillis() + 3_600_000L },
        lock: NoteReadLock = object : NoteReadLock {
            override suspend fun <T> read(noteId: Long, block: suspend () -> T): T = block()
            override fun writeGeneration(noteId: Long): Long = 0L
        },
        batchNanos: Long = 20_000_000L,
        isInLibrary: () -> Boolean = { true },
    ): NoteObjectScanner {
        val store = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf, onFileRead = { file ->
            val shard = file.parentFile!!.parentFile!!
            if (file.name == "manifest.bin") manifestsRead++
            if (file.parentFile!!.name.startsWith("g")) pageFilesRead += "${shard.name}/${file.name}"
        })
        return NoteObjectScanner(lab.fileStore, NoteBranchStore(lab.fileStore, ProtoBuf), PageMetadataStore(lab.fileStore), store, PageHashCache(directory), lock, { _, _ -> isInLibrary() }, now, batchNanos)
    }

    private fun scan(directory: File = cacheDirectory, now: () -> Long = { System.currentTimeMillis() + 3_600_000L }): NoteObjectScan {
        pageFilesRead.clear()
        return runBlocking { scanner(directory, now).scan(lab.noteId, uuid) }
    }

    private fun pagesRead(): Set<String> = pageFilesRead.mapTo(sortedSetOf()) { it.substringBefore('/') }

    /** What a scan finds that has no cache to go wrong. */
    private fun scanWithoutCache(): NoteObjectScan {
        val empty = File(cacheDirectory.parentFile, "no-cache").apply { deleteRecursively() }
        return try { scan(empty) } finally { empty.deleteRecursively() }
    }

    private fun assertSameAsWithoutCache(what: String, scan: NoteObjectScan) {
        val full = scanWithoutCache()
        assertEquals(what, full.objects, scan.objects)
        assertEquals(what, full.problems.map { it.substringBefore(':') }, scan.problems.map { it.substringBefore(':') })
    }

    private fun pageKey(pageId: Long, branchId: String = lab.branchId) = NoteObjectKey.Page(uuid, branchId, pageId).toObjectKey()
    private fun listKey(branchId: String = lab.branchId) = NoteObjectKey.PageList(uuid, branchId).toObjectKey()
    private val metaKey get() = NoteObjectKey.Meta(uuid).toObjectKey()
    private val mathKey get() = NoteObjectKey.Math(uuid).toObjectKey()

    private fun changed(before: NoteObjectScan, after: NoteObjectScan): Set<ObjectKey> =
        (before.objects.keys + after.objects.keys).filterTo(hashSetOf()) { before.objects[it] != after.objects[it] }

    @Test
    fun aNoteIsItsPagesTheirOrderAndItsMetadata() {
        apply(AddPage(null), AddStrokes(0, listOf(1, 2)))
        val scan = scan()
        assertTrue(scan.problems.toString(), scan.complete)
        assertEquals(state.pages.map { pageKey(it) }.toSet() + listKey() + metaKey, scan.objects.keys)
        for ((key, value) in scan.objects) {
            val bytes = runBlocking { repository.readNoteObject(lab.noteId, NoteObjectKey.parse(key)!!) }!!
            assertEquals(value, ContentHash.of(bytes) to bytes.size.toLong())
        }
        val page = NoteObjectCodec.decodePage(runBlocking { repository.readNoteObject(lab.noteId, NoteObjectKey.Page(uuid, lab.branchId, state.pageAt(0))) }!!)
        assertEquals(listOf(1L, 2L), page.strokes.map { it.id })
        runBlocking {
            assertNull(repository.readNoteObject(lab.noteId, NoteObjectKey.Page(uuid, lab.branchId, 999_999)))
            assertNull(repository.readNoteObject(lab.noteId, NoteObjectKey.PageList(uuid, "gone")))
            assertNull(repository.readNoteObject(lab.noteId, NoteObjectKey.Math(uuid)))
        }
        assertFalse(scan.covers(ObjectKey("tasks", uuid)))
        assertFalse(scan.covers(NoteObjectKey.Meta("another-note").toObjectKey()))
    }

    @Test
    fun onlyThePageWrittenToIsReadAgain() {
        apply(AddPage(null), AddPage(null), AddPage(null), AddStrokes(0, listOf(1, 2, 3)), AddStrokes(1, listOf(4)), ImportImage(1), SaveMath(2, listOf("m")))
        var before = scan()
        assertTrue(before.complete)

        val unchanged = scan()
        assertEquals(before.objects, unchanged.objects)
        assertEquals(emptyList<String>(), pageFilesRead)

        fun changesOnlyPage(index: Int, vararg ops: Op) {
            apply(*ops)
            val after = scan()
            val what = ops.map { it.label }.toString()
            assertEquals(what, setOf(pageKey(state.pageAt(index))), changed(before, after))
            assertEquals(what, setOf(state.pageAt(index).toString()), pagesRead())
            assertSameAsWithoutCache(what, after)
            before = after
        }
        changesOnlyPage(0, AddStrokes(0, listOf(10)))
        changesOnlyPage(0, RemoveStrokes(listOf(2)))
        changesOnlyPage(1, ImportImage(1))
        changesOnlyPage(1, SaveImages(1))
        changesOnlyPage(2, SaveMath(2, listOf("m", "n")))

        val pages = runBlocking { repository.loadPageContents(lab.noteId, lab.branchId) }
        runBlocking {
            repository.savePageContents(lab.noteId, lab.branchId, pages.map {
                if (it.pageId == state.pageAt(3)) it.copy(background = it.background.copy(params = mapOf("spacing" to "20"))) else it
            })
        }
        val after = scan()
        assertEquals(setOf(pageKey(state.pageAt(3))), changed(before, after))
        assertTrue(pagesRead().toString(), pagesRead().all { it == state.pageAt(3).toString() })
    }

    @Test
    fun changingTheOrderOfPagesReadsNoExistingPage() {
        apply(AddPage(null), AddPage(null), AddStrokes(0, listOf(1)), AddStrokes(1, listOf(2)), AddStrokes(2, listOf(3)))
        val before = scan()
        apply(MovePage(0, 2), AddPage(1), DeletePage(0))
        val after = scan()
        assertTrue("${pagesRead()}", pagesRead().none { it.toLong() in before.objects.keys.mapNotNull { key -> (NoteObjectKey.parse(key) as? NoteObjectKey.Page)?.pageId } })
        assertSameAsWithoutCache("reordered", after)
        val list = NoteObjectCodec.decodePageList(runBlocking { repository.readNoteObject(lab.noteId, NoteObjectKey.PageList(uuid, lab.branchId)) }!!)
        assertEquals(state.pages, list.pages.map { it.pageId })
    }

    @Test
    fun compactionAndANewGenerationKeepEveryHash() {
        apply(AddPage(null), AddStrokes(0, listOf(1, 2, 3)), RemoveStrokes(listOf(1)), AddStrokes(0, listOf(1)), AddStrokes(1, listOf(4)))
        val before = scan()
        val key = NoteObjectKey.Page(uuid, lab.branchId, state.pageAt(0))
        val strokes = NoteObjectCodec.decodePage(runBlocking { repository.readNoteObject(lab.noteId, key) }!!).strokes.map { it.id }
        assertEquals("an erased and restored stroke is on top", listOf(2L, 3L, 1L), strokes)

        apply(Compact)
        assertEquals(before.objects, scan().objects)
        assertTrue("compacted pages are read again", pageFilesRead.isNotEmpty())

        val store = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf)
        val generation = store.readManifest(lab.noteId, lab.branchId).storageGeneration
        store.repairFromOwnFiles(lab.noteId, lab.branchId)
        assertNotEquals(generation, store.readManifest(lab.noteId, lab.branchId).storageGeneration)
        assertEquals(before.objects, scan().objects)
    }

    @Test
    fun aCopiedBranchHasTheSamePagesAndDeletingItDeletesExactlyItsObjects() {
        apply(AddPage(null), AddStrokes(0, listOf(1, 2)))
        val syncState = InMemorySyncStateStore(1, 2)
        val index = SyncIndex(syncState, "device-a")
        fun record(scan: NoteObjectScan) = index.scan(scan.objects, scan.changedAt, scan::covers)
        fun deleted() = syncState.localRecordsAfter(0).filter { it.deleted }.map { it.key }.toSet()
        val other = ObjectKey("tasks", "library")
        index.recordLocalChange(other, byteArrayOf(1))

        val copy = runBlocking { repository.duplicateNoteBranch(lab.noteId, lab.branchId, "copy") }
        val withCopy = scan()
        for (page in state.pages) assertEquals(withCopy.objects[pageKey(page)], withCopy.objects[pageKey(page, copy.branchId)])
        assertEquals(withCopy.objects[listKey()], withCopy.objects[listKey(copy.branchId)])
        record(withCopy)
        assertEquals(emptySet<ObjectKey>(), deleted())

        val gone = state.pageAt(1)
        apply(DeletePage(1))
        record(scan())
        assertEquals(setOf(pageKey(gone)), deleted())

        runBlocking { repository.deleteNoteBranch(lab.noteId, copy.branchId) }
        record(scan())
        assertEquals(setOf(pageKey(gone), listKey(copy.branchId), pageKey(state.pageAt(0), copy.branchId), pageKey(gone, copy.branchId)), deleted())
    }

    @Test
    fun randomChangesAreFoundAsByAScanWithoutCache() {
        for (seed in 1..(System.getenv("STORAGE_RANDOM_SEEDS")?.toIntOrNull() ?: 8)) {
            lab.noteDir.deleteRecursively()
            cacheDirectory.deleteRecursively()
            lab.initializeNote()
            repository = lab.newRepository()
            state = ModelState(lab.observe().pages, emptyMap())
            for (op in randomScript(Random(seed), length = 15).ops) {
                apply(op)
                val scan = scan()
                // Of pages with a stroke across pages, which have no object.
                assertTrue("seed $seed after ${op.label}: ${scan.problems}", scan.problems.all { "in document coordinates" in it })
                assertSameAsWithoutCache("seed $seed after ${op.label}", scan)
            }
        }
    }

    /** Files that [restore] brings back unchanged also get their old time back, as after a real crash. */
    private inner class FileTimes {
        private val before = lab.noteDir.walkTopDown().filter { it.isFile }.associate { it to (it.readBytes() to it.lastModified()) }
        fun giveBack() = before.forEach { (file, old) ->
            if (file.isFile && file.readBytes().contentEquals(old.first)) file.setLastModified(old.second)
        }
    }

    @Test
    fun aCrashAtAnyWriteIsFoundByTheNextScan() {
        apply(AddPage(null), AddPage(null), AddStrokes(0, listOf(1, 2)), AddStrokes(1, listOf(3), global = true), ImportImage(1), SaveMath(1, listOf("m")))
        var crashes = 0
        for (op in listOf(AddStrokes(0, listOf(10, 11)), ImportImage(0), SaveImages(1), SaveMath(0, listOf("a")), Compact, MovePage(0, 2), DeletePage(1), ClearStrokes)) {
            scan()
            val start = lab.capture()
            val cached = cacheDirectory.copyTo()
            val times = FileTimes()
            val events = lab.recording { runBlocking { op.run(lab.newRepository(), lab, state) } }.second.events
            for (kind in CrashKind.entries) for (at in events.indices) {
                if (!CrashInjector.appliesTo(kind, events[at], unsynced = true)) continue
                lab.restore(start)
                times.giveBack()
                val injector = lab.runWithCrash(CrashPlan(at, kind)) { runBlocking { op.run(lab.newRepository(), lab, state) } }
                val image = injector.crashImage ?: continue
                lab.restore(image)
                image.dispose()
                times.giveBack()
                cacheDirectory.deleteRecursively()
                cached.copyRecursively(cacheDirectory)
                val what = "${op.label} $kind at ${events[at].kind} ${events[at].phase} ${events[at].file.name}"
                assertSameAsWithoutCache(what, scan())
                // Opening the note repairs it.
                lab.activatePageStore()
                assertSameAsWithoutCache("$what, opened", scan())
                crashes++
            }
            lab.restore(start)
            times.giveBack()
            start.dispose()
            cached.deleteRecursively()
        }
        println("SCAN crash points=$crashes")
        assertTrue("$crashes", crashes > 100)
    }

    private fun File.copyTo(): File = File(parentFile, "$name-copy").also { it.deleteRecursively(); copyRecursively(it) }

    @Test
    fun imagesWrittenBeforeACrashKeptTheManifestFromSayingSoAreFound() {
        apply(AddPage(null), ImportImage(0), ImportImage(0))
        val before = scan()
        val start = lab.capture()
        val times = FileTimes()
        val op = SaveImages(0)
        val events = lab.recording { runBlocking { op.run(lab.newRepository(), lab, state) } }.second.events
        val at = events.indexOfFirst { it.kind == StorageWriteKind.SNAPSHOT && it.phase == StorageWritePhase.BEFORE && it.file.name == "manifest.bin" }
        lab.restore(start)
        times.giveBack()
        val image = lab.runWithCrash(CrashPlan(at, CrashKind.PROCESS_DEATH)) { runBlocking { op.run(lab.newRepository(), lab, state) } }.crashImage!!
        lab.restore(image)
        times.giveBack()
        assertEquals(setOf(pageKey(state.pageAt(0))), changed(before, scan()))
    }

    /** Every reader takes the new version and installs it, so the page's hash is already the new one's. */
    @Test
    fun aWriteThatOnlyLacksItsRenameCounts() {
        apply(AddPage(null), ImportImage(0))
        val images = File(lab.pageDir(state.pageAt(0)), "objects.bin")
        val one = images.readBytes()
        val withOne = scan()
        apply(ImportImage(0))
        val withTwo = scan()
        assertEquals(setOf(pageKey(state.pageAt(0))), changed(withOne, withTwo))
        File(images.path + ".new").writeBytes(one)
        assertEquals(withOne.objects, scan().objects)
        assertFalse(File(images.path + ".new").exists())
    }

    @Test
    fun strokesWhoseCommitWasLostAreGoneAlthoughTheirLogIsUnchanged() {
        apply(AddStrokes(0, listOf(1)))
        val before = scan()
        val commits = lab.fileStore.branchPageCommitLogFile(lab.noteId, lab.branchId)
        val old = commits.readBytes()
        val time = commits.lastModified()
        apply(AddStrokes(0, listOf(2)))
        assertEquals(setOf(pageKey(state.pageAt(0))), changed(before, scan()))
        commits.writeBytes(old)
        commits.setLastModified(time)
        assertEquals(before.objects, scan().objects)
    }

    /** The page still counts as unwritten, or the note as without strokes across pages: neither log is read for its content. */
    @Test
    fun strokesOfAPageThatCountsAsEmptyAreNotTakenForDeleted() {
        for (first in listOf(AddStrokes(1, listOf(1)), AddStrokes(0, listOf(1), global = true))) {
            apply(AddPage(null))
            val commits = lab.fileStore.branchPageCommitLogFile(lab.noteId, lab.branchId)
            val old = commits.takeIf(File::isFile)?.readBytes() ?: ByteArray(0)
            apply(first, AddStrokes(0, listOf(2)), AddStrokes(0, listOf(3)))
            val before = scan()
            assertTrue(before.covers(listKey()))
            commits.writeBytes(old)
            val after = scan()
            assertTrue(before.objects.keys.filter { it != metaKey }.none(after::covers))
            tearDown()
            setUp()
        }
    }

    @Test
    fun aDeletedMathWorkspaceIsDeletedAlthoughAnEarlierOneWasSetAside() = runBlocking {
        repository.createMathWorkspace(lab.noteId, "Second")
        val math = lab.fileStore.mathSnapshotFile(lab.noteId)
        math.writeText("damaged")
        repository = lab.newRepository()
        repository.ensureDefaultMathWorkspacePage(lab.noteId)
        val empty = math.readBytes()
        assertFalse(scan().covers(mathKey))

        repository.createMathWorkspace(lab.noteId, "Third")
        assertTrue(scan().objects.containsKey(mathKey))
        math.writeBytes(empty)
        val deleted = scan()
        assertTrue(deleted.covers(mathKey))
        assertFalse(deleted.objects.containsKey(mathKey))
        assertNull(scanner().read(lab.noteId, NoteObjectKey.Math(uuid)))
        assertTrue("still known by the scan after", scan().covers(mathKey))
        assertFalse("only a cache", scanWithoutCache().covers(mathKey))

        // Another one is set aside: again not the user's doing.
        repository.createMathWorkspace(lab.noteId, "Fourth")
        math.writeText("damaged")
        repository = lab.newRepository()
        repository.ensureDefaultMathWorkspacePage(lab.noteId)
        assertFalse(scan().covers(mathKey))
    }

    /** Short enough for a pen save to wait for, and no part twice. */
    @Test
    fun theLogsAreComparedInParts() {
        apply(AddPage(null), AddPage(null), AddStrokes(0, listOf(1)), AddStrokes(1, listOf(2)), AddStrokes(2, listOf(3)))
        val store = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf)
        // Three pages and the shard of strokes across pages, one each time.
        assertEquals(listOf(false, false, false, true, true), List(5) { store.compareLogs(lab.noteId, lab.branchId, store.readManifest(lab.noteId, lab.branchId)) { false } })

        val commits = lab.fileStore.branchPageCommitLogFile(lab.noteId, lab.branchId)
        commits.delete()
        val again = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf)
        assertThrows(StorageCorruptionException::class.java) {
            while (!again.compareLogs(lab.noteId, lab.branchId, again.readManifest(lab.noteId, lab.branchId)) { false }) Unit
        }
    }

    @Test
    fun aChangeIsAsOldAsTheLastWriteToItsBranchOrFiles() {
        apply(AddPage(null), AddStrokes(0, listOf(1)), ImportImage(1))
        runBlocking { repository.createMathWorkspace(lab.noteId, "Second") }
        val monday = 1_700_000_000_123L
        lab.noteDir.walk().filter(File::isFile).forEach { it.setLastModified(monday) }
        val scan = scan()
        assertEquals(scan.objects.keys, scan.changedAt.keys)
        assertEquals(setOf(monday), scan.changedAt.values.toSet())

        // As after a crash before the manifest was written.
        File(lab.pageDir(state.pageAt(1)), "objects.bin").setLastModified(monday + 5_000)
        assertEquals(mapOf(pageKey(state.pageAt(1)) to monday + 5_000), scan().changedAt.filterValues { it != monday })
        lab.fileStore.branchPageManifestFile(lab.noteId, lab.branchId).setLastModified(monday + 9_000)
        val later = scan().changedAt.filterValues { it == monday + 9_000 }.keys
        assertEquals(setOf(listKey(), pageKey(state.pageAt(0)), pageKey(state.pageAt(1))), later)

        lab.noteDir.walk().filter(File::isFile).forEach { it.setLastModified(monday + 86_400_000) }
        assertEquals("a clock that went back", setOf(monday), scan(now = { monday }).changedAt.values.toSet())
    }

    /** Reading it installs the new file, which has not the time the page had before. */
    @Test
    fun whatAnInterruptedWriteLeftIsNotOlderThanItIs() {
        apply(ImportImage(0))
        val monday = 1_700_000_000_123L
        lab.noteDir.walk().filter(File::isFile).forEach { it.setLastModified(monday) }
        val images = File(lab.pageDir(state.pageAt(0)), "objects.bin")
        val pending = File(images.path + ".new")
        images.renameTo(pending)
        pending.setLastModified(monday + 86_400_000)
        val changedAt = scan().changedAt.getValue(pageKey(state.pageAt(0)))
        assertTrue("$changedAt", changedAt >= monday + 86_400_000)
    }

    /** The library deletes without the note's lock and without telling the repository. */
    @Test
    fun aNoteDeletedDuringAScanHasNoDeletedObjects() = runBlocking {
        apply(AddPage(null), AddStrokes(0, listOf(1)))
        repository.createMathWorkspace(lab.noteId, "Second")
        val before = scan()
        var holds = 0
        val lock = object : NoteReadLock {
            override suspend fun <T> read(noteId: Long, block: suspend () -> T): T {
                // Between two of its reads, or before the first of them.
                if (holds++ == 1) lab.fileStore.deleteNoteFiles(noteId)
                return block()
            }
            override fun writeGeneration(noteId: Long): Long = 0L
        }
        val scan = scanner(lock = lock, isInLibrary = { holds <= 1 }).scan(lab.noteId, uuid)
        assertTrue(before.objects.keys.none(scan::covers))
        assertEquals(emptyMap<ObjectKey, Any>(), scan.objects)
    }

    /** Whoever still has the note open writes a missing registry again while its files are being deleted. */
    @Test
    fun aNoteWhoseRegistryCameBackDuringItsDeletionHasNoDeletedObjects() = runBlocking {
        apply(AddPage(null))
        repository.createMathWorkspace(lab.noteId, "Second")
        assertTrue(scan().objects.containsKey(mathKey))
        lab.fileStore.branchesFile(lab.noteId).delete()
        lab.fileStore.mathSnapshotFile(lab.noteId).delete()
        NoteBranchStore(lab.fileStore, ProtoBuf).ensureBranches(lab.noteId)
        assertFalse(scanner(isInLibrary = { false }).scan(lab.noteId, uuid).covers(mathKey))
        assertThrows(java.io.IOException::class.java) {
            runBlocking { scanner(isInLibrary = { false }).read(lab.noteId, NoteObjectKey.Math(uuid)) }
        }
        Unit
    }

    /** The scan of a large note can take long, and another device can change the page meanwhile. */
    @Test
    fun aPageJustSavedIsAsOldAsItsFiles() {
        apply(AddPage(null), AddStrokes(0, listOf(1)))
        val monday = 1_700_000_000_123L
        lab.noteDir.walk().filter(File::isFile).forEach { it.setLastModified(monday) }
        var now = monday + 1_000
        val scan = scan(now = { now.also { now += 1 } })
        assertEquals(monday, scan.changedAt.getValue(pageKey(state.pageAt(0))))
        assertTrue("not cached", pagesRead().isNotEmpty())

        // Whole seconds only: it can be up to a second later, but not later than now.
        val second = monday - monday % 1_000
        lab.noteDir.walk().filter(File::isFile).forEach { it.setLastModified(second) }
        assertEquals(second + 999, scan(now = { second + 5_000 }).changedAt.getValue(pageKey(state.pageAt(0))))
        assertEquals(second + 400, scan(now = { second + 400 }).changedAt.getValue(pageKey(state.pageAt(0))))
    }

    @Test
    fun aQuarantineThatCannotBeListedIsNotEmpty() {
        val directory = lab.fileStore.quarantineDir(lab.noteId)
        directory.deleteRecursively()
        assertTrue(scan().covers(mathKey))
        directory.writeText("not a directory")
        assertFalse(scan().covers(mathKey))
    }

    /** One that takes longer to read than a hold may last must not be read again for every page. */
    @Test
    fun comparingTheLogsReadsTheManifestOnce() {
        apply(*Array(11) { AddPage(null) })
        apply(*Array(12) { AddStrokes(it, listOf(it + 1)) })
        fun manifestReads(batchNanos: Long): Int {
            manifestsRead = 0
            cacheDirectory.deleteRecursively()
            assertTrue(runBlocking { scanner(batchNanos = batchNanos).scan(lab.noteId, uuid) }.complete)
            return manifestsRead
        }
        assertEquals(manifestReads(Long.MAX_VALUE / 4), manifestReads(0))
    }

    @Serializable
    private data class StoredRules(val rules: Int? = null)

    /** Left out as a default, it would read as the version of whichever app reads it. */
    @Test
    fun theCacheSaysWhichRulesMadeIt() {
        scan()
        val bytes = GZIPInputStream(cacheDirectory.listFiles()!!.single().inputStream()).use { it.readBytes() }
        assertEquals(PageHashes.RULES, ProtoBuf.decodeFromByteArray(StoredRules.serializer(), bytes).rules)
    }

    @Test
    fun aRecentlyWrittenPageIsNotCached() {
        apply(AddPage(null), AddStrokes(0, listOf(1)))
        scan(now = System::currentTimeMillis)
        scan(now = System::currentTimeMillis)
        assertTrue("could change again within the resolution of its time", state.pageAt(0).toString() in pagesRead())
        // A clock that went back: files from the future.
        scan(now = { System.currentTimeMillis() - 86_400_000L })
        assertTrue(state.pageAt(0).toString() in pagesRead())
    }

    @Test
    fun theCacheCanBeLostOrDamaged() {
        apply(AddPage(null), AddStrokes(0, listOf(1)))
        val before = scan()
        val file = cacheDirectory.listFiles()!!.single()
        file.writeText("not a cache")
        assertEquals(before.objects, scan().objects)
        scan()
        assertEquals("written again", emptyList<String>(), pageFilesRead)
        cacheDirectory.deleteRecursively()
        assertEquals(before.objects, scan().objects)

        runBlocking {
            repository.retainNoteObjectCaches(setOf(uuid))
            assertEquals(1, cacheDirectory.listFiles()!!.size)
            repository.retainNoteObjectCaches(emptySet())
            assertEquals(0, cacheDirectory.listFiles()!!.size)
        }
    }

    /** The index and the cache are written separately; either can be behind after a crash. */
    @Test
    fun anIndexBehindTheCacheCatchesUp() {
        val syncState = InMemorySyncStateStore(1, 2)
        val index = SyncIndex(syncState, "device-a")
        fun record(scan: NoteObjectScan) = index.scan(scan.objects, scan.changedAt, scan::covers)
        fun hashes() = syncState.localRecordsAfter(0).filter { !it.deleted }.associate { it.key to it.hash }
        apply(AddStrokes(0, listOf(1)))
        record(scan())

        apply(AddStrokes(0, listOf(2)))
        scan() // cached, then the process died
        val again = scan()
        assertEquals(emptyList<String>(), pageFilesRead)
        record(again)
        assertEquals(again.objects.mapValues { it.value.first }, hashes())

        cacheDirectory.deleteRecursively()
        val sequence = syncState.localSequence
        record(scan())
        assertEquals("nothing changed", sequence, syncState.localSequence)
    }

    @Test
    fun whatCannotBeReadIsNotDeleted() {
        apply(AddPage(null), AddPage(null), AddStrokes(0, listOf(1)), ImportImage(0), AddStrokes(1, listOf(2)))
        val before = scan()
        val start = lab.capture()

        fun damaged(what: String, file: File, damage: ByteArray = "damaged".toByteArray(), isCovered: (ObjectKey) -> Boolean) {
            assertTrue(what, file.isFile)
            file.writeBytes(damage)
            val scan = scan()
            assertFalse(what, scan.complete)
            for (key in before.objects.keys) {
                assertEquals("$what $key", isCovered(key), scan.covers(key))
                assertEquals("$what $key", if (isCovered(key)) before.objects[key] else null, scan.objects[key])
            }
            assertEquals("$what: a scan repairs nothing", damage.toList(), file.readBytes().toList())
            lab.restore(start)
        }
        val first = pageKey(state.pageAt(0))
        for (name in listOf("strokes.snapshot", "objects.bin", "math.bin")) damaged(name, File(lab.pageDir(state.pageAt(0)), name)) { it != first }
        damaged("manifest", lab.fileStore.branchPageManifestFile(lab.noteId, lab.branchId)) { it == metaKey }
        // In its first record, with more after it; a damaged end would be a write that was cut short.
        val commits = lab.fileStore.branchPageCommitLogFile(lab.noteId, lab.branchId)
        damaged("commit log", commits, commits.readBytes().also { it[it.size / 4] = (it[it.size / 4] + 1).toByte() }) { it == metaKey }
        damaged("registry", lab.fileStore.branchesFile(lab.noteId)) { false }
        damaged("defaults", lab.fileStore.pageDefaultsFile(lab.noteId)) { it != metaKey }

        runBlocking { repository.createMathWorkspace(lab.noteId, "Second") }
        assertTrue(scan().objects.containsKey(mathKey))
        val math = lab.fileStore.mathSnapshotFile(lab.noteId)
        math.writeText("damaged")
        val scan = scan()
        assertFalse(scan.covers(mathKey))
        assertTrue(scan.covers(first))
        assertEquals("not set aside", "damaged", math.readText())
        // Opening the note does set it aside, and starts a new workspace.
        repository = lab.newRepository()
        runBlocking { repository.ensureDefaultMathWorkspacePage(lab.noteId) }
        assertNotEquals("damaged", math.readText())
        assertFalse("the user did not delete it", scan().covers(mathKey))
        runBlocking { repository.createMathWorkspace(lab.noteId, "Third") }
        assertTrue(scan().objects.containsKey(mathKey))

        // A page beside the damaged one is still found changed.
        lab.restore(start)
        repository = lab.newRepository()
        apply(AddStrokes(1, listOf(5)))
        File(lab.pageDir(state.pageAt(0)), "objects.bin").writeText("damaged")
        assertNotEquals(before.objects[pageKey(state.pageAt(1))], scan().objects[pageKey(state.pageAt(1))])

        lab.noteDir.deleteRecursively()
        val gone = scan()
        assertTrue(before.objects.keys.none(gone::covers))
    }

    @Test
    fun whatIsLocalToTheDeviceChangesNothing() = runBlocking {
        apply(AddStrokes(0, listOf(1)), SaveMath(0, listOf("m")))
        val branch = repository.createNoteBranch(lab.noteId, "Second")
        assertNull("the workspace a note starts with", scan().objects[mathKey])
        repository.ensureDefaultMathWorkspacePage(lab.noteId)
        assertNull("written, but as it starts", scan().objects[mathKey])

        val widget = StorageLab.mathWidget(77, "w", 0, 0).copy(
            storageRole = MathWidgetStorageRole.WORKSPACE, notePageId = null, pageIndex = 0,
            workspaceId = DEFAULT_MATH_WORKSPACE_ID, workspacePageId = DEFAULT_MATH_WORKSPACE_PAGE_ID,
        )
        suspend fun save() = repository.saveMathWorkspaceContent(lab.noteId, DEFAULT_MATH_WORKSPACE_ID, DEFAULT_MATH_WORKSPACE_PAGE_ID, listOf(widget))
        save()
        val before = scan()
        assertTrue(before.objects.containsKey(mathKey))
        save()
        repository.setActiveNoteBranch(lab.noteId, lab.branchId)
        repository.setActiveNoteBranch(lab.noteId, branch.branchId)
        assertEquals(before.objects, scan().objects)

        repository.renameNoteBranch(lab.noteId, branch.branchId, "Renamed")
        assertEquals(setOf(metaKey), changed(before, scan()))
    }

    @Test
    fun aScanHoldsTheLockForReadingAndForFewPagesAtATime() = runBlocking {
        val count = 40
        apply(*Array(count - 1) { AddPage(null) })
        apply(*Array(count) { AddStrokes(it, listOf(it + 1)) })

        var held = false
        var generation = 0L
        val readInHold = mutableListOf<MutableSet<String>>()
        val lock = object : NoteReadLock {
            override suspend fun <T> read(noteId: Long, block: suspend () -> T): T {
                check(!held)
                held = true
                pageFilesRead.clear()
                return try { block() } finally {
                    held = false
                    readInHold += pagesRead().toMutableSet()
                }
            }
            override fun writeGeneration(noteId: Long): Long = generation
        }
        val scanner = scanner(lock = lock)
        val first = scanner.scan(lab.noteId, uuid)
        assertEquals(count, readInHold.sumOf { it.size })
        assertTrue("$readInHold", readInHold.all { it.size <= NoteObjectScanner.BATCH_PAGES })

        // The same process, nothing written: not looked at.
        readInHold.clear()
        assertEquals(first.objects, scanner.scan(lab.noteId, uuid).objects)
        assertEquals(0, readInHold.size)
        apply(AddStrokes(3, listOf(500)))
        generation++
        assertEquals(setOf(pageKey(state.pageAt(3))), changed(first, scanner.scan(lab.noteId, uuid)))

        val holds = Collections.synchronizedList(mutableListOf<NoteLockHold>())
        NoteLockProbe.observer = com.lavacrafter.notes.data.NoteLockObserver { holds += it }
        try {
            repository.scanNoteObjects(lab.noteId, uuid)
        } finally {
            NoteLockProbe.observer = null
        }
        assertTrue(holds.isNotEmpty())
        assertTrue("$holds", holds.all { it.mode == NoteLockMode.READ })
    }

    /** The scan goes on with the pages there are now, and says that it has to be repeated. */
    @Test
    fun aNoteWrittenDuringAScan() = runBlocking {
        apply(*Array(39) { AddPage(null) })
        apply(*Array(40) { AddStrokes(it, listOf(it + 1)) })
        var generation = 0L
        var reads = 0
        val lock = object : NoteReadLock {
            override suspend fun <T> read(noteId: Long, block: suspend () -> T): T {
                // After the head and one batch of pages: one page goes, one comes, one done page changes.
                if (++reads == 3) {
                    val done = state.pageAt(0)
                    apply(DeletePage(20), AddPage(null))
                    repository.appendMutations(lab.noteId, listOf(BranchNoteMutation(lab.branchId, OpType.ADD, StorageLab.stroke(900, done, 0))))
                    generation++
                }
                return block()
            }
            override fun writeGeneration(noteId: Long): Long = generation
        }
        val scanner = scanner(lock = lock)
        val scan = scanner.scan(lab.noteId, uuid)
        assertEquals(setOf(uuid), scan.changedMeanwhile)
        assertEquals(state.pages.map { pageKey(it) }.toSet(), scan.objects.keys.filterTo(hashSetOf()) { it.type == NoteObjectKey.PAGE })
        assertTrue(scan.objects.keys.all(scan::covers))
        assertFalse("may be new", scan.covers(listKey("new-branch")))
        assertFalse(scan.covers(pageKey(999_999)))
        val next = scanner.scan(lab.noteId, uuid)
        assertTrue(next.complete)
        assertTrue(next.covers(pageKey(999_999)))
        assertSameAsWithoutCache("scanned again", next)
    }
}
