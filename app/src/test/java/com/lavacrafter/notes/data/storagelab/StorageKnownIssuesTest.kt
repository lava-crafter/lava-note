// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.StorageCorruptionException
import com.lavacrafter.notes.data.PageStoreCommitTooLargeException
import com.lavacrafter.notes.data.CorruptOperationLogException
import com.lavacrafter.notes.data.DocumentPageDemand
import com.lavacrafter.notes.data.DocumentPageState
import com.lavacrafter.notes.data.DocumentViewportMotion
import com.lavacrafter.notes.data.NoteOperation
import com.lavacrafter.notes.data.OpType
import com.lavacrafter.notes.data.OperationLog
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.StorageWriteKind
import com.lavacrafter.notes.data.StorageWritePhase
import com.lavacrafter.notes.data.StrokeBranchStore
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.data.storagelab.KnownStorageIssues.expectInvariant
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * One test per known storage defect that the crash matrix cannot reach on its own, plus the byte-level
 * log truncation sweep. Each states the invariant that should hold; see [KnownStorageIssues].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class StorageKnownIssuesTest {
    private lateinit var lab: StorageLab
    private val noteId get() = lab.noteId
    private val branchId get() = lab.branchId

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        lab.initializeNote()
        lab.activatePageStore()
    }

    @After
    fun tearDown() {
        lab.close()
    }

    private fun pageStore() = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf)

    private fun strokeData(id: Int, page: PageContentData) = StrokeData(
        id = id,
        points = listOf(PointData(id.toFloat(), 1f, 1f, 1L), PointData(id.toFloat() + 2f, 3f, 1f, 2L)),
        color = 0xFF000000.toInt(), width = 4f, toolType = 0,
        pageIndex = page.pageIndex, pageId = page.pageId,
        coordinateSpace = StrokeCoordinateSpace.PageLocal,
    )

    private fun add(id: Int, page: PageContentData) =
        BranchNoteMutation(branchId, OpType.ADD, StorageLab.stroke(id, page.pageId, page.pageIndex))

    /** Offsets at which each record in [file] ends. */
    private fun recordEnds(file: File): List<Long> {
        val ends = mutableListOf<Long>()
        RandomAccessFile(file, "r").use { raf ->
            var offset = 0L
            while (offset + OperationLog.FRAME_HEADER_BYTES <= raf.length()) {
                raf.seek(offset)
                assertEquals(OperationLog.FRAME_MAGIC, raf.readInt())
                offset += OperationLog.FRAME_HEADER_BYTES + raf.readInt()
                ends += offset
            }
        }
        return ends
    }

    private fun truncate(file: File, length: Long) = RandomAccessFile(file, "rw").use { it.setLength(length) }

    // --- A1 ------------------------------------------------------------------------------------

    /** Strokes 1 and 2 are committed, stroke 3's batch died before its commit. */
    @Test
    fun a1_pageLogTornTailDoesNotSwallowLaterRecords() {
        val page = PageContentData(pageId = 101L, pageIndex = 0)
        val store = pageStore()
        store.replaceFromLegacy(noteId, branchId, listOf(page), emptyList(), emptyList(), emptyList(), 0)
        (1..2).forEach { store.appendMutations(noteId, branchId, listOf(add(it, page))) }
        val committed = lab.capture()
        val (_, stats) = lab.recording { pageStore().appendMutations(noteId, branchId, listOf(add(3, page))) }
        val commitEvent = stats.events.indexOfLast {
            it.kind == StorageWriteKind.APPEND && it.phase == StorageWritePhase.BEFORE && it.file.name == "commit.log"
        }
        lab.restore(committed)
        lab.restore(lab.runWithCrash(CrashPlan(commitEvent, CrashKind.PROCESS_DEATH)) {
            pageStore().appendMutations(noteId, branchId, listOf(add(3, page)))
        }.crashImage!!)
        val log = File(lab.pageDir(101L), "strokes.ops")
        val ends = recordEnds(log)
        assertEquals(3, ends.size)
        val pristine = lab.capture()

        val failures = mutableListOf<String>()
        for (cut in ends[1]..ends[2]) {
            lab.restore(pristine)
            truncate(log, cut)
            val read = runCatching { pageStore().readPageStrokeData(noteId, branchId, 101L).map { it.id } }
            if (read.getOrNull() != listOf(1, 2)) failures += "cut=$cut reads $read"
            val afterWrite = runCatching {
                pageStore().appendMutations(noteId, branchId, listOf(add(99, page)))
                pageStore().readPageStrokeData(noteId, branchId, 101L).map { it.id }
            }
            if (afterWrite.getOrNull() != listOf(1, 2, 99)) failures += "cut=$cut -> $afterWrite"
        }
        // Cut or damaged before that, committed strokes are missing: never just read without them.
        fun expectRefused(what: String) {
            val read = runCatching { pageStore().readPageStrokeData(noteId, branchId, 101L) }.exceptionOrNull()
            if (read !is StorageCorruptionException) failures += "$what: read $read"
            val append = runCatching { pageStore().appendMutations(noteId, branchId, listOf(add(99, page))) }.exceptionOrNull()
            if (append !is CorruptOperationLogException) failures += "$what: append $append"
        }
        lab.restore(pristine)
        val bytes = log.readBytes()
        for (at in 1 until ends[1].toInt()) {
            log.writeBytes(bytes.copyOf(at))
            expectRefused("cut=$at")
            log.writeBytes(bytes.copyOf().also { it[at] = (it[at] + 1).toByte() })
            expectRefused("byte=$at")
        }
        pristine.dispose()
        committed.dispose()
        expectInvariant("A1", failures.isEmpty()) { "page log: ${failures.take(3)}" }
    }

    /** Logs left from before a compaction end wherever they ended: their commits say nothing about new logs. */
    @Test
    fun a1_commitsOfAnEmptiedPageLogDoNotApplyToItsNextRun() {
        val page = PageContentData(pageId = 101L, pageIndex = 0)
        val store = pageStore()
        store.replaceFromLegacy(noteId, branchId, listOf(page), emptyList(), emptyList(), emptyList(), 0)
        (1..3).forEach { store.appendMutations(noteId, branchId, listOf(add(it, page))) }
        val commits = lab.fileStore.branchPageCommitLogFile(noteId, branchId)
        val oldCommits = commits.readBytes()
        store.compact(noteId, branchId)
        commits.writeBytes(oldCommits) // a power cut undoes the unsynced reset

        pageStore().appendMutations(noteId, branchId, listOf(add(4, page)))

        assertEquals(listOf(1, 2, 3, 4), pageStore().readPageStrokeData(noteId, branchId, 101L).map { it.id })
    }

    /** The size of a commit is checked before the page logs are written, and then is what gets written. */
    @Test
    fun aCommitExactlyAtTheLimitIsWrittenAndOneByteMoreWritesNothing() {
        val page = PageContentData(pageId = 101L, pageIndex = 0)
        pageStore().replaceFromLegacy(noteId, branchId, listOf(page), emptyList(), emptyList(), emptyList(), 0)
        val start = lab.capture()
        pageStore().appendMutations(noteId, branchId, listOf(add(1, page)))
        val size = (lab.fileStore.branchPageCommitLogFile(noteId, branchId).length() - OperationLog.FRAME_HEADER_BYTES).toInt()

        lab.restore(start)
        BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf, maxCommitBytes = size).appendMutations(noteId, branchId, listOf(add(1, page)))
        assertEquals(listOf(1), pageStore().readPageStrokeData(noteId, branchId, 101L).map { it.id })

        lab.restore(start)
        assertThrows(PageStoreCommitTooLargeException::class.java) {
            BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf, maxCommitBytes = size - 1).appendMutations(noteId, branchId, listOf(add(1, page)))
        }
        assertEquals(0L, File(lab.pageDir(101L), "strokes.ops").length())
        start.dispose()
    }

    @Test
    fun a1_legacyLogTornTailDoesNotSwallowLaterRecords() {
        // The legacy log is still read when a branch without a page store is migrated.
        val legacy = StrokeBranchStore(lab.fileStore, StrokeManager(), ProtoBuf)
        legacy.writeSnapshot(noteId, branchId, emptyList())
        lab.fileStore.branchOperationFile(noteId, branchId).writeBytes(ByteArray(0))
        val page = PageContentData(pageId = 1L, pageIndex = 0)
        fun op(id: Int) = NoteOperation(OpType.ADD, stroke = strokeData(id, page))
        (1..3).forEach { legacy.appendOperations(noteId, branchId, listOf(op(it))) }
        val log = lab.fileStore.branchOperationFile(noteId, branchId)
        val ends = recordEnds(log)
        assertEquals(3, ends.size)
        val pristine = lab.capture()

        val failures = mutableListOf<String>()
        for (cut in 0..ends.last()) {
            lab.restore(pristine)
            truncate(log, cut)
            val survivors = ends.count { it <= cut }
            val result = runCatching {
                legacy.appendOperations(noteId, branchId, listOf(op(99)))
                legacy.readMergedStrokeData(noteId, branchId).keys.toList()
            }
            if (result.getOrNull() != (1..survivors).toList() + 99) failures += "cut=$cut -> ${result.getOrNull() ?: result.exceptionOrNull()}"
        }
        pristine.dispose()
        println("A1 legacy log: ${failures.size} of ${ends.last() + 1} cut points lose or break later writes, e.g. ${failures.take(3)}")
        expectInvariant("A1", failures.isEmpty()) { "legacy log: ${failures.take(3)}" }
    }

    // --- A2 ------------------------------------------------------------------------------------

    @Test
    fun a2_abortedTransactionRecordsAreNotPublishedByALaterCommit() {
        val page = PageContentData(pageId = 101L, pageIndex = 0)
        pageStore().replaceFromLegacy(noteId, branchId, listOf(page), emptyList(), emptyList(), emptyList(), 0)
        val start = lab.capture()
        // Learn where the commit write of the first transaction sits.
        val (_, stats) = lab.recording { pageStore().appendMutations(noteId, branchId, listOf(add(1, page))) }
        val commitEvent = stats.events.withIndex().last { (_, e) ->
            e.kind == StorageWriteKind.APPEND && e.phase == StorageWritePhase.BEFORE && e.file.name == "commit.log"
        }.index
        lab.restore(start)
        // Die after the records were appended but before the transaction was marked committed.
        val injector = lab.runWithCrash(CrashPlan(commitEvent, CrashKind.PROCESS_DEATH)) {
            pageStore().appendMutations(noteId, branchId, listOf(add(1, page)))
        }
        lab.restore(injector.crashImage!!)
        assertTrue("the aborted stroke is not visible yet", pageStore().readPageStrokeData(noteId, branchId, 101L).isEmpty())

        pageStore().appendMutations(noteId, branchId, listOf(add(2, page)))

        val visible = pageStore().readPageStrokeData(noteId, branchId, 101L).map { it.id }
        expectInvariant("A2", visible == listOf(2)) { "visible after a later commit: $visible (stroke 1 was never committed)" }
        start.dispose()
    }

    /**
     * Nothing marks an attempt that died before its commit: its records sit in the page log under
     * the sequence the next batch takes again. That batch's commit must not publish them.
     */
    @Test
    fun a2_aSequenceTakenAgainAfterADeadAttemptDoesNotPublishItsRecords() {
        val page = PageContentData(pageId = 101L, pageIndex = 0)
        pageStore().replaceFromLegacy(noteId, branchId, listOf(page), emptyList(), emptyList(), emptyList(), 0)
        val start = lab.capture()
        val (_, stats) = lab.recording { pageStore().appendMutations(noteId, branchId, listOf(add(1, page))) }
        val commitEvent = stats.events.withIndex().last { (_, e) ->
            e.kind == StorageWriteKind.APPEND && e.phase == StorageWritePhase.BEFORE && e.file.name == "commit.log"
        }.index
        lab.restore(start)
        val injector = lab.runWithCrash(CrashPlan(commitEvent, CrashKind.PROCESS_DEATH)) {
            pageStore().appendMutations(noteId, branchId, listOf(add(1, page)))
        }
        lab.restore(injector.crashImage!!)
        val sequence = pageStore().readManifest(noteId, branchId).nextTransactionSequence
        val log = File(lab.pageDir(101L), "strokes.ops")
        assertTrue("the aborted attempt left its records in the log", log.length() > 0L)

        pageStore().appendMutations(noteId, branchId, listOf(add(2, page)))
        assertEquals("the batch took the dead attempt's sequence", sequence, pageStore().readManifest(noteId, branchId).lastAppliedTransactionSequence)

        val visible = pageStore().readPageStrokeData(noteId, branchId, 101L).map { it.id }
        assertEquals("stroke 1 was never committed", listOf(2), visible)
        start.dispose()
    }

    /**
     * Compaction prunes the transaction directory but does not fsync the log truncation. A power
     * cut that undoes the truncation brings an aborted transaction's records back; a later commit
     * of the same sequence must still not publish them.
     */
    @Test
    fun a2_abortedSequenceStaysRetiredAfterCompactionAndUndoneTruncation() {
        val page = PageContentData(pageId = 101L, pageIndex = 0)
        pageStore().replaceFromLegacy(noteId, branchId, listOf(page), emptyList(), emptyList(), emptyList(), 0)
        val start = lab.capture()
        val (_, stats) = lab.recording { pageStore().appendMutations(noteId, branchId, listOf(add(1, page))) }
        val commitEvent = stats.events.withIndex().last { (_, e) ->
            e.kind == StorageWriteKind.APPEND && e.phase == StorageWritePhase.BEFORE && e.file.name == "commit.log"
        }.index
        lab.restore(start)
        val injector = lab.runWithCrash(CrashPlan(commitEvent, CrashKind.PROCESS_DEATH)) {
            pageStore().appendMutations(noteId, branchId, listOf(add(1, page)))
        }
        lab.restore(injector.crashImage!!)
        val manifest = pageStore().readManifest(noteId, branchId)
        val log = File(File(lab.fileStore.branchPageShardsDir(noteId, branchId), "101"), "g${manifest.storageGeneration}/strokes.ops")
        val abortedRecords = log.readBytes()
        assertTrue("the aborted transaction left records in the log", abortedRecords.isNotEmpty())

        pageStore().compact(noteId, branchId)
        log.writeBytes(abortedRecords) // the unsynced truncation is undone by a power cut
        pageStore().appendMutations(noteId, branchId, listOf(add(2, page)))

        val visible = pageStore().readPageStrokeData(noteId, branchId, 101L).map { it.id }
        assertEquals("stroke 1 was never committed", listOf(2), visible)
        start.dispose()
    }

    // --- A6 ------------------------------------------------------------------------------------

    /**
     * The crash matrix shows what A6 costs (power-loss divergences); this pins the cause, so the
     * fsync fix flips a test even if the matrix scripts stop hitting the window.
     */
    @Test
    fun a6_appendedRecordsAreFsyncedBeforeTheBatchIsAcknowledged() {
        val page = PageContentData(pageId = lab.observe().pages.first(), pageIndex = 0)
        val (_, stats) = lab.recording { runBlocking { lab.newRepository().appendMutations(noteId, listOf(add(1, page))) } }
        val appends = stats.events.filter { it.kind == StorageWriteKind.APPEND && it.phase == StorageWritePhase.AFTER }
        assertTrue("a stroke batch appends to the operation logs: ${stats.events}", appends.isNotEmpty())
        val unsynced = appends.filter { it.fsyncs == 0 }.map { it.file.name }
        expectInvariant("A6", unsynced.isEmpty()) { "log appends without fsync: $unsynced" }
    }

    // --- A3 ------------------------------------------------------------------------------------

    @Test
    fun a3_oneUnreadableShardDoesNotFailTheWholeDocument() = runBlocking {
        val repository = lab.newRepository()
        val second = repository.addStandardPage(lab.noteId, branchId, null).affectedPageId!!
        // A new page has no shard files until written (D3); write it so it has one to damage.
        pageStore().replaceMathPage(noteId, branchId, 1, emptyList())
        val first = lab.observe().pages.first()
        lab.activatePageStore()
        val manifest = pageStore().readManifest(noteId, branchId)
        File(File(lab.fileStore.branchPageShardsDir(noteId, branchId), second.toString()), "g${manifest.storageGeneration}/strokes.snapshot")
            .writeText("not a snapshot")

        val session = lab.newRepository().openDocumentSession(noteId, branchId)
        val outcome = try {
            session.updateDemand(DocumentPageDemand("pane", setOf(first, second), motion = DocumentViewportMotion.PowerSaver))
            session.pageStates()
        } catch (failure: Throwable) {
            failure
        } finally {
            session.close()
        }
        // The damaged shard is rebuilt from the legacy files, so page 2 is usually Ready;
        // when nothing can rebuild it, it is Failed alone (StorageCorruptionIsolationTest).
        val isolated = outcome is Map<*, *> && outcome[first] is DocumentPageState.Ready &&
            (outcome[second] is DocumentPageState.Ready || outcome[second] is DocumentPageState.Failed)
        println("A3 outcome: $outcome")
        expectInvariant("A3", isolated) { "expected page 1 Ready and page 2 Ready or Failed, got $outcome" }
    }
}
