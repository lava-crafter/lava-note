// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import java.io.File
import java.util.Collections
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoIntegerType
import kotlinx.serialization.protobuf.ProtoType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The page store's `commit.log` on a real device: the real filesystem (f2fs or ext4 under
 * file-based encryption) for the first-append directory fsync, and real Ink building the pages a
 * converted or recovered branch opens with. Host tests cover the same rules at the data level.
 * Pass/fail checks; the filesystem type and fsync counts are also logged under tag
 * PAGE_COMMIT_LOG.
 */
@LargeTest
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalSerializationApi::class)
class PageStoreCommitLogDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val fileStore = NoteContentFileStore(context)
    private val branch = DEFAULT_NOTE_BRANCH_ID
    private val noteIds = mutableListOf<Long>()
    private val snapshots = RecoverableCompressedSnapshotStore(ProtoBuf)
    private lateinit var strokeManager: StrokeManager

    private val commitReader = OperationLog(
        name = "device test commit",
        encode = { commit: TestCommit -> ProtoBuf.encodeToByteArray(TestCommit.serializer(), commit) },
        decode = { bytes -> ProtoBuf.decodeFromByteArray(TestCommit.serializer(), bytes) },
    )
    private val recordLog = OperationLog(
        name = "device test page op",
        encode = { record: OldRecord -> ProtoBuf.encodeToByteArray(OldRecord.serializer(), record) },
        decode = { bytes -> ProtoBuf.decodeFromByteArray(OldRecord.serializer(), bytes) },
    )

    @Before
    fun setUp() {
        strokeManager = StrokeManager()
    }

    @After
    fun tearDown() {
        StorageWriteProbe.observer = null
        noteIds.forEach(fileStore::deleteNoteFiles)
    }

    /** A new repository, so nothing is cached: what a new process would read. */
    private fun repository() = NoteContentRepository(context, strokeManager)

    private fun commitLog(noteId: Long) = fileStore.branchPageCommitLogFile(noteId, branch)

    private fun transactionsDir(noteId: Long) = fileStore.branchPageTransactionsDir(noteId, branch)

    /** The manifest with every commit applied; [storedManifest] lacks those of later stroke batches. */
    private fun manifest(noteId: Long) = BranchPageStore(fileStore, strokeManager, ProtoBuf).readManifest(noteId, branch)

    private fun storedManifest(noteId: Long): PageStoreManifestSnapshot {
        val result = snapshots.read(fileStore.branchPageManifestFile(noteId, branch), PageStoreManifestSnapshot.serializer())
        return (result as SnapshotReadResult.Present).value
    }

    private fun writeManifest(noteId: Long, manifest: PageStoreManifestSnapshot) =
        snapshots.write(fileStore.branchPageManifestFile(noteId, branch), PageStoreManifestSnapshot.serializer(), manifest)

    private fun commits(noteId: Long): List<TestCommit> = commitReader.read(commitLog(noteId)).records

    /** Two pages with the page store active and no ink yet. */
    private suspend fun emptyNote(): Triple<Long, PageContentData, PageContentData> {
        val id = System.nanoTime() and Long.MAX_VALUE
        noteIds += id
        val repo = repository()
        repo.loadPageContents(id)
        repo.loadNote(id, branch)
        repo.addStandardPage(id, branch, null)
        val pages = repo.loadPageContents(id, branch).sortedBy { it.pageIndex }
        return Triple(id, pages[0], pages[1])
    }

    /** Two pages; [perPage] strokes on each, ids 1.. on the first and 101.. on the second, in one batch. */
    private suspend fun noteWithInk(perPage: Int = 8): Triple<Long, PageContentData, PageContentData> {
        val (id, first, second) = emptyNote()
        repository().appendMutations(id, (1..perPage).map { add(it, first) } + (101 until 101 + perPage).map { add(it, second) })
        return Triple(id, first, second)
    }

    private fun add(id: Int, page: PageContentData) = BranchNoteMutation(branch, OpType.ADD, stroke(id, page))

    private fun remove(vararg ids: Int) = BranchNoteMutation(branch, OpType.REMOVE_MANY, targetIds = ids.toList())

    private fun stroke(id: Int, page: PageContentData): Stroke = requireNotNull(strokeManager.buildStrokeFromData(strokeData(id, page)))

    private fun strokeData(id: Int, page: PageContentData) = StrokeData(
        id = id,
        points = (0..12).map { PointData(100f + it * 30f, 50f + (id % 100) * 20f + (it % 3), 1f, 1L + it) },
        color = 0xFF000000.toInt(), width = 4f, toolType = 0,
        pageIndex = page.pageIndex, pageId = page.pageId,
        coordinateSpace = StrokeCoordinateSpace.PageLocal,
    )

    /** `strokes.ops` of [pageId] (zero: the document-global shard) in the manifest's generation. */
    private fun pageLog(noteId: Long, pageId: Long, generation: Long): File {
        val shard = if (pageId == 0L) {
            fileStore.branchGlobalShardDir(noteId, branch)
        } else {
            File(fileStore.branchPageShardsDir(noteId, branch), pageId.toString())
        }
        return File(File(shard, "g$generation"), "strokes.ops")
    }

    /** A whole record, checksum included, that does not decode: corruption, not a torn tail. */
    private fun appendUndecodableRecord(file: File) {
        OperationLog("garbage", encode = { bytes: ByteArray -> bytes }, decode = { it }).append(file, listOf(ByteArray(5) { 0x7f }))
    }

    /** Page states and the stroke ids of each ready page, read by a fresh repository (a new process). */
    private suspend fun open(noteId: Long, vararg pageIds: Long): Map<Long, Any> {
        val session = repository().openDocumentSession(noteId, branch)
        try {
            val result = session.updateDemand(
                DocumentPageDemand("device", pageIds.toSet(), motion = DocumentViewportMotion.PowerSaver, adjacentPageCount = 0),
            )
            return result.states.filterKeys { it in pageIds }.mapValues { (_, state) ->
                when (state) {
                    is DocumentPageState.Ready -> state.snapshot.strokes.map(Stroke::id).sorted()
                    is DocumentPageState.Failed -> "Failed: ${state.cause}"
                    else -> state::class.simpleName.orEmpty()
                }
            }
        } finally {
            session.close()
        }
    }

    private fun quarantineReasons(noteId: Long): List<String> =
        fileStore.quarantineDir(noteId).list().orEmpty().map { it.substringAfter('-').substringBefore('-') }.sorted()

    /** Type of the filesystem holding the app's files, from the longest matching mount point. */
    private fun filesystemOfAppFiles(): String {
        val path = context.filesDir.canonicalPath
        return runCatching {
            File("/proc/self/mounts").readLines()
                .map { it.split(' ') }
                .filter { it.size > 2 && (path == it[1] || path.startsWith(it[1].trimEnd('/') + "/")) }
                .maxByOrNull { it[1].length }
                ?.let { "${it[2]} on ${it[1]}" }
        }.getOrNull() ?: "unknown"
    }

    @Test
    fun aBatchIsCommittedInTheLogAndANewProcessReadsIt() = runBlocking {
        val (noteId, first, second) = noteWithInk()
        repository().appendMutations(noteId, listOf(add(9, first), remove(101)))

        assertFalse(transactionsDir(noteId).exists())
        val commits = commits(noteId)
        assertEquals(2, commits.size)
        assertEquals(commits.map(TestCommit::sequence).distinct().size, commits.size)
        assertTrue("new commits carry a nonce: $commits", commits.all { it.nonce != 0L })
        val manifest = manifest(noteId)
        assertEquals(2, manifest.version)
        assertEquals(commits.maxOf(TestCommit::sequence), manifest.lastAppliedTransactionSequence)
        assertEquals(
            mapOf(first.pageId to (1..9).toList(), second.pageId to (102..108).toList()),
            open(noteId, first.pageId, second.pageId),
        )
    }

    /**
     * The first commit of a branch creates `commit.log`, and nothing else holds a copy of a
     * committed record, so the append also fsyncs the branch directory. This runs that directory
     * fsync on the device's own filesystem; a later append to the log fsyncs only the file.
     */
    @Test
    fun theFirstCommitAlsoSyncsTheBranchDirectoryOnThisFilesystem() = runBlocking {
        val (noteId, first, _) = emptyNote()
        assertFalse("the branch has committed nothing yet", commitLog(noteId).exists())
        val events = Collections.synchronizedList(mutableListOf<StorageWriteEvent>())
        fun commitAppends() = synchronized(events) {
            events.filter { it.kind == StorageWriteKind.APPEND && it.phase == StorageWritePhase.AFTER && it.file.name == "commit.log" }
        }

        StorageWriteProbe.observer = StorageWriteObserver { events += it }
        try {
            val repository = repository()
            repository.appendMutations(noteId, listOf(add(1, first)))
            val firstAppend = commitAppends().single()
            events.clear()
            repository.appendMutations(noteId, listOf(add(2, first)))
            val secondAppend = commitAppends().single()
            events.clear()
            repository().appendMutations(noteId, listOf(add(3, first)))
            val newProcessAppend = commitAppends().single()

            Log.i(TAG, "fs=${filesystemOfAppFiles()} firstCommitFsyncs=${firstAppend.fsyncs} laterCommitFsyncs=${secondAppend.fsyncs}")
            assertEquals("the log and its directory", 2, firstAppend.fsyncs)
            assertEquals("the log only", 1, secondAppend.fsyncs)
            assertEquals("what an earlier process may have left unsynced, then the log", 2, newProcessAppend.fsyncs)
        } finally {
            StorageWriteProbe.observer = null
        }
        assertEquals(mapOf(first.pageId to listOf(1, 2, 3)), open(noteId, first.pageId))
    }

    /**
     * After compaction the log is empty, so the next commit makes its entry durable again; the
     * compacted ink and the new stroke both survive a new process.
     */
    @Test
    fun compactionEmptiesTheLogAndTheNextCommitStillCounts() = runBlocking {
        val (noteId, first, second) = noteWithInk()
        repository().compact(noteId, branch, emptyList())

        assertEquals(0L, commitLog(noteId).length())
        assertEquals(0, storedManifest(noteId).pendingOperationCount)
        assertEquals(
            mapOf(first.pageId to (1..8).toList(), second.pageId to (101..108).toList()),
            open(noteId, first.pageId, second.pageId),
        )

        val events = Collections.synchronizedList(mutableListOf<StorageWriteEvent>())
        StorageWriteProbe.observer = StorageWriteObserver { events += it }
        try {
            repository().appendMutations(noteId, listOf(add(9, first), remove(108)))
        } finally {
            StorageWriteProbe.observer = null
        }
        val append = events.single { it.kind == StorageWriteKind.APPEND && it.phase == StorageWritePhase.AFTER && it.file.name == "commit.log" }
        assertEquals("a log the compaction left empty syncs its directory again", 2, append.fsyncs)
        assertEquals(1, commits(noteId).size)
        assertEquals(
            mapOf(first.pageId to (1..9).toList(), second.pageId to (101..107).toList()),
            open(noteId, first.pageId, second.pageId),
        )
    }

    /** A batch leaves the stored manifest alone; opening applies its commit in memory, without a rebuild. */
    @Test
    fun aCommitTheStoredManifestLacksIsAppliedOnOpen() = runBlocking {
        val (noteId, first, second) = noteWithInk()
        val before = storedManifest(noteId)

        repository().appendMutations(noteId, listOf(add(9, first), remove(101)))
        val lastCommit = commits(noteId).maxOf(TestCommit::sequence)
        assertTrue("$before", before.lastAppliedTransactionSequence < lastCommit)

        assertEquals(
            mapOf(first.pageId to (1..9).toList(), second.pageId to (102..108).toList()),
            open(noteId, first.pageId, second.pageId),
        )
        assertEquals("neither the batch nor opening wrote it", before, storedManifest(noteId))
        val applied = manifest(noteId)
        assertEquals(lastCommit, applied.lastAppliedTransactionSequence)
        assertEquals("applied, not rebuilt", before.storageGeneration, applied.storageGeneration)
        assertEquals(first.pageId, applied.strokePageIndex[9])
        assertFalse(101 in applied.strokePageIndex)
        assertEquals(emptyList<String>(), quarantineReasons(noteId))
    }

    /**
     * A branch as the previous version wrote it (old backups bring them back): the same page logs,
     * transactions in `page_transactions/<sequence>.bin`, a version 1 manifest. The last commit is
     * not in the manifest yet (a crash before its write), and a later attempt died staged with
     * stroke 555 in the page log. Opening converts the branch in place: no rebuild, every
     * committed stroke, not the dead one, and new batches keep working.
     */
    @Test
    fun aBranchInTheOlderFormatIsConvertedWhenOpened() = runBlocking {
        val (noteId, first, second) = noteWithInk()
        repository().appendMutations(noteId, listOf(add(9, first)))
        val beforeLast = manifest(noteId)
        repository().appendMutations(noteId, listOf(remove(101)))
        val converted = rewriteAsOlderFormat(noteId, beforeLast, deadStroke = strokeData(555, first), deadPage = first.pageId)
        val generation = storedManifest(noteId).storageGeneration
        assertEquals(1, storedManifest(noteId).version)
        assertEquals(converted.size + 1, transactionsDir(noteId).list().orEmpty().size)

        assertEquals(
            mapOf(first.pageId to (1..9).toList(), second.pageId to (102..108).toList()),
            open(noteId, first.pageId, second.pageId),
        )
        assertFalse(transactionsDir(noteId).exists())
        assertEquals(converted.map { it.sequence to it.nonce }, commits(noteId).map { it.sequence to it.nonce })
        val manifest = storedManifest(noteId)
        assertEquals(2, manifest.version)
        assertEquals("converted, not rebuilt", generation, manifest.storageGeneration)
        assertEquals(converted.last().sequence, manifest.lastAppliedTransactionSequence)
        assertFalse(101 in manifest.strokePageIndex)
        assertEquals(emptyList<String>(), quarantineReasons(noteId))

        // The next batch takes the dead attempt's sequence with a new nonce; 555 stays dead.
        repository().appendMutations(noteId, listOf(add(10, first)))
        assertEquals(converted.last().sequence + 1L, manifest(noteId).lastAppliedTransactionSequence)
        assertEquals(mapOf(first.pageId to (1..10).toList()), open(noteId, first.pageId))

        repository().compact(noteId, branch, emptyList())
        assertEquals(0L, commitLog(noteId).length())
        assertEquals(
            mapOf(first.pageId to (1..10).toList(), second.pageId to (102..108).toList()),
            open(noteId, first.pageId, second.pageId),
        )
    }

    /**
     * Rewrites the branch's commits as the previous version's transaction files, then drops
     * `commit.log`: each committed transaction gets its records back from the page logs, the
     * manifest goes back to [beforeLast] (written before the last transaction was applied) as
     * version 1, and an attempt that died staged follows the last. Returns the committed
     * transactions in order.
     */
    private fun rewriteAsOlderFormat(
        noteId: Long,
        beforeLast: PageStoreManifestSnapshot,
        deadStroke: StrokeData,
        deadPage: Long,
    ): List<OldTransaction> {
        val manifest = manifest(noteId)
        val commits = commits(noteId).sortedBy(TestCommit::sequence)
        assertTrue("needs at least two commits: $commits", commits.size >= 2)
        val shardIds = (commits.flatMap(TestCommit::pageIds) + 0L).distinct()
        val routed = shardIds.flatMap { pageId ->
            val log = pageLog(noteId, pageId, manifest.storageGeneration)
            if (log.isFile) recordLog.read(log).records.map { OldRouted(pageId, it) } else emptyList()
        }
        val transactions = commits.map { commit ->
            OldTransaction(
                sequence = commit.sequence,
                committed = true,
                resultingClearEpoch = commit.resultingClearEpoch,
                records = routed.filter { it.record.transactionSequence == commit.sequence && it.record.transactionNonce == commit.nonce },
                indexUpdates = commit.indexUpdates.map { OldIndexUpdate(it.strokeId, it.pageId) },
                pendingOperationDelta = commit.pendingOperationDelta,
                nonce = commit.nonce,
            )
        }
        transactions.forEach { assertTrue("records of ${it.sequence} found", it.records.isNotEmpty()) }
        transactions.forEach { writeTransactionFile(noteId, it) }

        val last = transactions.last()
        val deadSequence = last.sequence + 1L
        val deadNonce = Random.nextLong().let { if (it == 0L) 1L else it }
        val deadRecord = OldRecord(
            transactionSequence = deadSequence,
            clearEpoch = manifest.clearEpoch,
            operation = NoteOperation(OpType.ADD, stroke = deadStroke),
            transactionNonce = deadNonce,
        )
        recordLog.append(pageLog(noteId, deadPage, manifest.storageGeneration), listOf(deadRecord))
        writeTransactionFile(
            noteId,
            OldTransaction(
                sequence = deadSequence, committed = false, resultingClearEpoch = manifest.clearEpoch,
                records = listOf(OldRouted(deadPage, deadRecord)), indexUpdates = listOf(OldIndexUpdate(deadStroke.id, deadPage)),
                pendingOperationDelta = 1, nonce = deadNonce,
            ),
        )

        assertTrue(commitLog(noteId).delete())
        assertEquals(last.sequence - 1L, beforeLast.lastAppliedTransactionSequence)
        writeManifest(noteId, beforeLast.copy(version = 1))
        return transactions
    }

    private fun writeTransactionFile(noteId: Long, transaction: OldTransaction) =
        snapshots.write(File(transactionsDir(noteId), "${transaction.sequence}.bin"), OldTransaction.serializer(), transaction)

    /** A damaged commit log found by the next batch: the page store is rebuilt from the legacy files. */
    @Test
    fun aDamagedCommitLogIsRebuiltWhenTheNextBatchArrives() = runBlocking {
        val (noteId, first, second) = noteWithInk()
        appendUndecodableRecord(commitLog(noteId))

        repository().appendMutations(noteId, listOf(add(109, second)))

        assertEquals(
            mapOf(first.pageId to (1..8).toList(), second.pageId to (101..109).toList()),
            open(noteId, first.pageId, second.pageId),
        )
        assertFalse(fileStore.branchPageLegacySyncFile(noteId, branch).exists())
        assertEquals(listOf("page"), quarantineReasons(noteId))
        assertTrue("the rebuild left the log empty and readable", commits(noteId).isEmpty())
    }

    /** A damaged commit log found when the note is opened: rebuilt, and every page opens with its ink. */
    @Test
    fun aDamagedCommitLogIsRebuiltWhenTheNoteIsOpened() = runBlocking {
        val (noteId, first, second) = noteWithInk()
        val generation = storedManifest(noteId).storageGeneration
        appendUndecodableRecord(commitLog(noteId))

        assertEquals(
            mapOf(first.pageId to (1..8).toList(), second.pageId to (101..108).toList()),
            open(noteId, first.pageId, second.pageId),
        )
        assertNotEquals("rebuilt into a new generation", generation, storedManifest(noteId).storageGeneration)
        assertEquals(listOf("page"), quarantineReasons(noteId))
        assertTrue("the rebuild left the log empty and readable", commits(noteId).isEmpty())
    }

    /** `commit.log` and the page-log record as the app declares them (private there). */
    @Serializable
    private data class TestCommit(
        val version: Int = 1,
        val sequence: Long,
        @ProtoType(ProtoIntegerType.FIXED)
        val nonce: Long = 0L,
        val resultingClearEpoch: Long = 0L,
        val indexUpdates: List<OldIndexUpdate> = emptyList(),
        val pendingOperationDelta: Int = 0,
        val pageIds: List<Long> = emptyList(),
    )

    @Serializable
    private data class OldRecord(
        val version: Int = 1,
        val transactionSequence: Long,
        val clearEpoch: Long,
        val operation: NoteOperation,
        @ProtoType(ProtoIntegerType.FIXED)
        val transactionNonce: Long = 0L,
    )

    /** The routed record, index update and transaction file of the previous version. */
    @Serializable
    private data class OldRouted(val pageId: Long, val record: OldRecord)

    @Serializable
    private data class OldIndexUpdate(val strokeId: Int, val pageId: Long? = null)

    @Serializable
    private data class OldTransaction(
        val version: Int = 1,
        val sequence: Long,
        val committed: Boolean,
        val resultingClearEpoch: Long,
        val records: List<OldRouted>,
        val indexUpdates: List<OldIndexUpdate>,
        val pendingOperationDelta: Int,
        @ProtoType(ProtoIntegerType.FIXED)
        val nonce: Long = 0L,
    )

    private companion object {
        const val TAG = "PAGE_COMMIT_LOG"
    }
}
