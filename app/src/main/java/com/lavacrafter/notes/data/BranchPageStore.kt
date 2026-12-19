// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.util.Log
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.ensureNextMathDependencyGroupIdAtLeast
import com.lavacrafter.notes.math.ensureNextMathWidgetIdAtLeast
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import java.io.File
import java.io.IOException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoIntegerType
import kotlinx.serialization.protobuf.ProtoType
import kotlin.random.Random

/** Suffix of the file a page-store file replaced, kept to recover from when the file is damaged. */
internal const val PREVIOUS_FILE_SUFFIX = ".prev"

/** Where the page store keeps the version of [file] that it last replaced. */
internal fun previousFile(file: File): File = File(file.parentFile, file.name + PREVIOUS_FILE_SUFFIX)

/**
 * True for a kept previous version whose current file is whole: backups and copies leave it out.
 * Without the current file (a crash between keeping it and installing the new one), or with a damaged
 * one, it is the copy recovery needs.
 */
internal fun isRedundantPreviousFile(file: File): Boolean {
    if (!file.name.endsWith(PREVIOUS_FILE_SUFFIX)) return false
    val current = File(file.parentFile, file.name.removeSuffix(PREVIOUS_FILE_SUFFIX))
    return current.isFile && isWholeSnapshot { current.inputStream() }
}

/** Whether the snapshot [open] reads is as it was written, by the checksum its compression keeps. */
internal fun isWholeSnapshot(open: () -> java.io.InputStream): Boolean = try {
    val buffer = ByteArray(64 * 1024)
    java.util.zip.GZIPInputStream(open().buffered()).use { input -> while (input.read(buffer) >= 0) Unit }
    true
} catch (_: IOException) {
    false
}

/** One page as stored, its ink not yet built. */
internal class PageStoreReadPage(
    val noteId: Long,
    val branchId: String,
    val page: PageContentData,
    /** Already carrying the page's ID and index. */
    val strokes: List<StrokeData>,
    val mathWidgets: List<MathWidget>,
    val imageObjects: List<ImageObjectData>,
) {
    fun withMathWidgets(widgets: List<MathWidget>) = PageStoreReadPage(noteId, branchId, page, strokes, widgets, imageObjects)
}

/**
 * Every page of a branch as stored. [BranchPageStore.buildAggregate] takes each page as it
 * builds it, so a page's raw stroke data is released once its ink exists instead of staying reachable
 * until the last page is built.
 */
internal class PageStoreAggregateData(
    val manifest: PageStoreManifestSnapshot,
    pages: List<PageStoreReadPage>,
) {
    private val unbuilt: Array<PageStoreReadPage?> = pages.toTypedArray()

    /** The pages not yet taken by [takePage]; read under the lock, before any page is built. */
    val pages: List<PageStoreReadPage> get() = unbuilt.filterNotNull()

    val pageCount: Int get() = unbuilt.size

    fun takePage(index: Int): PageStoreReadPage =
        checkNotNull(unbuilt[index]) { "page $index of branch ${manifest.branchId} already built" }
            .also { unbuilt[index] = null }
}

@Serializable
internal data class PageStoreManifestSnapshot(
    val version: Int = 1,
    val branchId: String,
    val revision: Long = 1L,
    val storageGeneration: Long = 1L,
    val clearEpoch: Long = 0L,
    val pages: List<PageContentData>,
    val strokePageIndex: Map<Int, Long> = emptyMap(),
    val pendingOperationCount: Int = 0,
    val nextTransactionSequence: Long = 1L,
    val lastAppliedTransactionSequence: Long = 0L,
    /** Zero for manifests written before this field; then [revision] is the content revision. */
    val contentRevision: Long = 0L,
    /**
     * Pages that have never had content written: no ink, images or math of their own, and no
     * shard files to read (files left by an interrupted first write are ignored). Strokes in the
     * global shard can still belong to them. A missing shard of any other page is damage.
     * Readers that predate this field see such a page as damaged and rebuild from the legacy files.
     */
    val unwrittenPageIds: Set<Long> = emptySet(),
    /**
     * The highest transaction sequence already folded into the shard snapshots, when `commit.log`
     * was last emptied (compaction, a new generation). Every shard-log record above it needs a
     * commit in `commit.log`; one without proves the commit log lost commits. [UNKNOWN_SEQUENCE] in
     * manifests written before this field, and by readers that drop it: then nothing is salvaged.
     */
    val compactedThroughSequence: Long = UNKNOWN_SEQUENCE,
) {
    companion object {
        const val UNKNOWN_SEQUENCE = -1L
    }

    val effectiveContentRevision: Long get() = if (contentRevision > 0L) contentRevision else revision

    /** Every write that can change page content, page order or page metadata. */
    fun withContentChange(): PageStoreManifestSnapshot =
        copy(revision = revision + 1L, contentRevision = revision + 1L)
}

internal data class PageStoreAssetSources(val pages: List<PageContentData>, val images: List<ImageObjectData>)

@Serializable
private data class PageStrokeSnapshot(
    val version: Int = 1,
    val clearEpoch: Long,
    val strokes: List<StrokeData> = emptyList(),
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class PageStrokeOperationRecord(
    val version: Int = 1,
    val transactionSequence: Long,
    val clearEpoch: Long,
    val operation: NoteOperation,
    /** [PageStoreTransaction.nonce] of the attempt that wrote it; zero in records from older versions. */
    @ProtoType(ProtoIntegerType.FIXED)
    val transactionNonce: Long = 0L,
)

/** The start of a [PageStrokeOperationRecord], for a pass over a log that needs no stroke. */
@Serializable
private data class PageStrokeOperationHeader(val version: Int = 1, val transactionSequence: Long)

@Serializable
private data class RoutedPageOperation(
    /** Zero denotes the legacy/document-global shard. */
    val pageId: Long,
    val record: PageStrokeOperationRecord,
)

@Serializable
private data class StrokeIndexUpdate(
    val strokeId: Int,
    val pageId: Long? = null,
)

/**
 * How transactions were committed before `commit.log`: `page_transactions/<sequence>.bin`, written
 * staged and then committed, each time with every routed record. Only read now, to convert a branch
 * (old backups bring these files back), see [BranchPageStore.convertTransactionFiles].
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class PageStoreTransaction(
    val version: Int = 1,
    val sequence: Long,
    val committed: Boolean,
    val resultingClearEpoch: Long,
    val records: List<RoutedPageOperation>,
    val indexUpdates: List<StrokeIndexUpdate>,
    val pendingOperationDelta: Int,
    /**
     * Random per attempt, never zero for new writes; zero in older transactions. A sequence can be used again
     * after an attempt died before its commit was durable; replay accepts a log record only
     * when its nonce matches the committed transaction's, so the dead attempt's records stay dead.
     */
    @ProtoType(ProtoIntegerType.FIXED)
    val nonce: Long = 0L,
)

/**
 * One record of `commit.log`: the transaction [sequence] committed with [nonce]. Page-log records
 * count only when their sequence and nonce are here. It carries what the manifest needs to apply
 * the transaction, not the records themselves: those are durable in the page logs before this is
 * appended.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class PageStoreCommit(
    val version: Int = 1,
    val sequence: Long,
    /** Zero for transactions converted from files written before nonces existed. */
    @ProtoType(ProtoIntegerType.FIXED)
    val nonce: Long = 0L,
    val resultingClearEpoch: Long = 0L,
    val indexUpdates: List<StrokeIndexUpdate> = emptyList(),
    val pendingOperationDelta: Int = 0,
    /** Shards the transaction appended to; they are written once it is applied. */
    val pageIds: List<Long> = emptyList(),
    /** The logs of those shards as the transaction left them, except logs of the format without frames. */
    val logs: List<CommittedLog> = emptyList(),
)

/**
 * Everything before [end] in the shard's log is durable, as long as the log's frames have [run].
 * Fixed-size, so that the size of a commit is known before its logs are written.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class CommittedLog(
    val pageId: Long,
    @ProtoType(ProtoIntegerType.FIXED)
    val run: Long,
    @ProtoType(ProtoIntegerType.FIXED)
    val end: Long,
)

/**
 * A transaction whose commit record (its index updates, mostly) would be larger than the commit
 * log can hold; nothing of it was written. A stroke batch is split instead; a page operation's
 * transaction (global strokes of a copied page) fails.
 */
internal class PageStoreCommitTooLargeException(message: String) : IOException(message)

/**
 * The page manifest and `manifest.bin.prev` are both unreadable. What is left is a rebuild with the
 * pages in ID order and default page settings, which the user has to allow first.
 */
internal class PageStoreNeedsDegradedRecovery(file: File, message: String) : StorageCorruptionException(file, message)

/** What [BranchPageStore.repairFromOwnFiles] could not bring back as it was; empty [losses]: nothing. */
internal class PageStoreRepair(
    val losses: List<String>,
    val salvagedRecords: Int,
    /** Something the user made may be missing; false when [losses] were all made good. */
    val contentMayBeMissing: Boolean,
)

/** What [BranchPageStore.compact] could not fold; their logs and the commit log are kept. */
internal data class PageStoreCompaction(val skipped: List<StorageCorruptionException>)

internal data class PageStoreAggregate(
    val manifest: PageStoreManifestSnapshot,
    val strokes: List<Stroke>,
    val mathWidgets: List<MathWidget>,
    val imageObjects: List<ImageObjectData>,
)

/**
 * Stable-page-ID storage. A record in `commit.log` publishes a stroke batch, the manifest everything
 * else; generation directories let a migration install every shard before the manifest publishes
 * the new generation.
 */
@OptIn(ExperimentalSerializationApi::class)
internal class BranchPageStore(
    private val fileStore: NoteContentFileStore,
    private val strokeManager: StrokeManager,
    private val proto: ProtoBuf,
    private val onFileRead: ((File) -> Unit)? = null,
    private val afterTransactionCommitted: (() -> Unit)? = null,
    private val afterGenerationPublished: (() -> Unit)? = null,
    /** Receives log tails an append drops and old generations' dropped-tail files; null keeps them beside the log. */
    private val quarantine: NoteQuarantine? = null,
    /** Revision for a rebuild whose previous manifest is unreadable; must exceed any revision written before. */
    private val unknownRevisionFloor: () -> Long = System::currentTimeMillis,
    /** Largest commit record a transaction may have; the commit log reads none larger. */
    private val maxCommitBytes: Int = OperationLog.MAX_RECORD_BYTES,
) {
    private companion object {
        const val TAG = "BranchPageStore"
        const val GLOBAL_PAGE_ID = 0L

        /**
         * 2: transactions are committed in `commit.log`. A reader of version 1 would see no commit for
         * any page-log record and read the pages without their strokes; it refuses version 2 instead,
         * and rebuilds from the legacy files.
         */
        const val MANIFEST_VERSION = 2
        val READABLE_MANIFEST_VERSIONS = setOf(1, MANIFEST_VERSION)
        const val COMMIT_LOG_CACHE_LIMIT = 64
        val NOTHING_COMMITTED = OperationLog.CommittedEnds(emptyMap())
    }

    /** `commit.log` as last read or written, by path; reused while its length and mtime are unchanged. */
    private class CommitLogState(
        val length: Long,
        val lastModified: Long,
        val commits: List<PageStoreCommit>,
        /** [requireNoCommitsLost] has compared the shard logs with it; what this store appends or resets keeps that true. */
        @Volatile var checkedForLostCommits: Boolean = false,
    ) {
        val nonces: Map<Long, Long> = commits.associate { it.sequence to it.nonce }
        private val committedEnds: Map<Long, OperationLog.CommittedEnds> by lazy {
            commits.flatMap(PageStoreCommit::logs).groupBy(CommittedLog::pageId).mapValues { (_, logs) ->
                OperationLog.CommittedEnds(logs.groupBy(CommittedLog::run).mapValues { (_, ofRun) -> ofRun.maxOf(CommittedLog::end) })
            }
        }

        fun committedEnds(pageId: Long): OperationLog.CommittedEnds = committedEnds[pageId] ?: NOTHING_COMMITTED
        val highestSequence: Long get() = commits.maxOfOrNull(PageStoreCommit::sequence) ?: 0L
    }

    /** The most recently used branches only: each entry holds every commit since the last compaction. */
    private val commitLogs: MutableMap<String, CommitLogState> = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, CommitLogState>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CommitLogState>?) = size > COMMIT_LOG_CACHE_LIMIT
        },
    )

    private val snapshots = RecoverableCompressedSnapshotStore(proto)

    /** `commit.log` paths with the length they had when this process last fsynced or appended to them. */
    private val syncedCommitLogLengths = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /**
     * The highest revision read or written, by manifest path. Sessions hold revisions they read
     * through this store, so a rebuild over an unreadable manifest stays above them even if the
     * wall clock went back since an earlier such rebuild.
     */
    private val revisionsSeen = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val operationLog = OperationLog(
        name = "page op",
        encode = { record: PageStrokeOperationRecord -> proto.encodeToByteArray(PageStrokeOperationRecord.serializer(), record) },
        decode = { bytes -> proto.decodeFromByteArray(PageStrokeOperationRecord.serializer(), bytes) },
        syncBeforeFirstAppend = false,
    )
    private val operationHeaderLog = OperationLog(
        name = "page op header",
        encode = { header: PageStrokeOperationHeader -> proto.encodeToByteArray(PageStrokeOperationHeader.serializer(), header) },
        decode = { bytes -> proto.decodeFromByteArray(PageStrokeOperationHeader.serializer(), bytes) },
        syncBeforeFirstAppend = false,
    )
    private val commitLog = OperationLog(
        name = "page commit",
        encode = { commit: PageStoreCommit -> encodeCommit(commit) },
        decode = { bytes -> proto.decodeFromByteArray(PageStoreCommit.serializer(), bytes) },
    )

    fun isActive(noteId: Long, branchId: String): Boolean =
        fileStore.branchPageManifestFile(noteId, branchId).isFile

    /**
     * The manifest with every committed transaction applied. The stored one can lack any number of
     * them; they are applied here, in memory only. A branch still in the older format (transaction
     * files, version 1) is converted first, which does write.
     */
    fun readManifest(noteId: Long, branchId: String): PageStoreManifestSnapshot {
        var manifest = readManifestWithoutRecovery(noteId, branchId)
        if (manifest.version < MANIFEST_VERSION || fileStore.branchPageTransactionsDir(noteId, branchId).exists()) {
            manifest = convertTransactionFiles(noteId, branchId, manifest)
        }
        return withCommitsApplied(noteId, branchId, manifest)
    }

    /**
     * The page list as [readManifest] returns it, when that takes no write: null when the branch
     * has no page store or is still in the older format, which converting would rewrite.
     */
    fun readPagesWithoutWrite(noteId: Long, branchId: String): List<PageContentData>? {
        if (!isActive(noteId, branchId) || fileStore.branchPageTransactionsDir(noteId, branchId).exists()) return null
        val stored = readManifestWithoutRecovery(noteId, branchId)
        if (stored.version < MANIFEST_VERSION) return null
        return withCommitsApplied(noteId, branchId, stored).pages
    }

    /**
     * What of [branchId]'s page store is still in an older format, each part named: a version 1
     * manifest, transaction files, a log that does not start with a frame (in the current
     * generation, or `commit.log`). Empty when there is none. Reads only, and only the stored
     * manifest: nothing is converted. A damaged log that starts with no whole frame is named too.
     */
    fun olderFormatParts(noteId: Long, branchId: String): List<String> {
        val stored = readManifestWithoutRecovery(noteId, branchId)
        val parts = mutableListOf<String>()
        if (stored.version < MANIFEST_VERSION) parts += "manifest version ${stored.version}"
        if (fileStore.branchPageTransactionsDir(noteId, branchId).exists()) parts += "transaction files"
        val branchDir = fileStore.branchDir(noteId, branchId)
        olderFormatLogs(noteId, branchId, stored).forEach { parts += "older log ${it.relativeTo(branchDir).path}" }
        return parts
    }

    /** Whether a log of [branchId] is of the older format: emptying it, as [compact] does, ends that. */
    fun hasOlderFormatLog(noteId: Long, branchId: String): Boolean =
        olderFormatLogs(noteId, branchId, readManifestWithoutRecovery(noteId, branchId)).isNotEmpty()

    private fun olderFormatLogs(noteId: Long, branchId: String, stored: PageStoreManifestSnapshot): List<File> {
        val shardLogs = (stored.pages.map(PageContentData::pageId) + GLOBAL_PAGE_ID).map { pageId ->
            operationFile(noteId, branchId, stored.storageGeneration, pageId)
        }
        return (shardLogs + fileStore.branchPageCommitLogFile(noteId, branchId)).filter { log ->
            log.isFile && log.length() > 0L && !operationLog.startsWithFrame(log)
        }
    }

    private fun withCommitsApplied(noteId: Long, branchId: String, stored: PageStoreManifestSnapshot): PageStoreManifestSnapshot {
        val manifest = applyTransactions(stored, commitsAfter(noteId, branchId, stored.lastAppliedTransactionSequence))
        revisionsSeen.merge(fileStore.branchPageManifestFile(noteId, branchId).absolutePath, manifest.revision, ::maxOf)
        return manifest
    }

    /**
     * Moves a branch from transaction files to `commit.log`; every step can be redone after a crash.
     * The transactions are applied and repaired as before (their records are the only copy that
     * can fill a page log the transaction committed against), the manifest is written as version 2,
     * each committed transaction's sequence and nonce is appended to `commit.log` (the
     * page-log records need them to count) unless already there, and the directory goes. A staged,
     * uncommitted transaction leaves nothing: its records never counted.
     */
    private fun convertTransactionFiles(
        noteId: Long,
        branchId: String,
        stored: PageStoreManifestSnapshot,
    ): PageStoreManifestSnapshot {
        val directory = fileStore.branchPageTransactionsDir(noteId, branchId)
        val committed = readTransactionFiles(directory).filter(PageStoreTransaction::committed).sortedBy(PageStoreTransaction::sequence)
        // A version 1 manifest has no commit in `commit.log`: this conversion appends only after
        // writing version 2. One there is left from before a downgrade, by a build that knows no
        // `commit.log` and numbered its transactions from 1 again; its sequences and nonces name
        // other records, and readManifest would apply its later commits.
        if (stored.version < MANIFEST_VERSION) resetCommitLog(noteId, branchId)
        // Transaction files leave gaps (a staged transaction under a later committed one): no
        // commit-loss check until a compaction sets the watermark.
        var manifest = if (stored.version < MANIFEST_VERSION) stored.copy(compactedThroughSequence = PageStoreManifestSnapshot.UNKNOWN_SEQUENCE) else stored
        committed.filter { it.sequence > manifest.lastAppliedTransactionSequence }.forEach { transaction ->
            repairTransactionLogs(noteId, branchId, manifest.storageGeneration, transaction)
            manifest = applyTransaction(manifest, transaction.toCommit())
        }
        // Rewritten even when nothing was applied, to mark the branch as version 2. That alone
        // changes no content, so the revisions stay and sessions keep their pages. The version 1
        // manifest is no previous version a repair can read: the new one is kept instead.
        writeManifest(noteId, branchId, manifest, keepPrevious = false)
        keepPreviousByCopy(fileStore.branchPageManifestFile(noteId, branchId))
        val present = commitLogState(noteId, branchId).nonces.keys
        val missing = committed.filter { it.sequence !in present }
        // Already applied: only the commit proof is needed, not the index updates.
        if (missing.isNotEmpty()) {
            val commits = missing.map { PageStoreCommit(sequence = it.sequence, nonce = it.nonce, resultingClearEpoch = it.resultingClearEpoch) }
            // The repair may have started a log, and nothing else says what of it is committed. The
            // logs it did not start have no frames; a damaged one of those must fail only its page.
            val logs = committed.flatMap { it.records.map(RoutedPageOperation::pageId) }.distinct().mapNotNull { pageId ->
                operationFile(noteId, branchId, manifest.storageGeneration, pageId)
                    .takeIf { it.isFile && operationLog.startsWithFrame(it) }
                    ?.let(operationLog::read)?.let { CommittedLog(pageId, it.run, it.validEnd) }
            }
            appendCommits(noteId, branchId, commits.dropLast(1) + commits.last().copy(logs = logs))
        }
        deleteTree(directory)
        Log.i(TAG, "converted ${committed.size} transaction files noteId=$noteId branchId=$branchId")
        return manifest.copy(version = MANIFEST_VERSION)
    }

    /** Starts [branchId]'s page store with [pages] and no content: a new note's or a new empty branch's. */
    fun initializeEmpty(noteId: Long, branchId: String, pages: List<PageContentData>): PageStoreManifestSnapshot =
        replaceFromLegacy(noteId, branchId, pages, emptyList(), emptyList(), emptyList(), pendingOperationCount = 0)

    fun replaceFromLegacy(
        noteId: Long,
        branchId: String,
        pages: List<PageContentData>,
        strokes: List<StrokeData>,
        images: List<ImageObjectData>,
        mathWidgets: List<MathWidget>,
        pendingOperationCount: Int,
    ): PageStoreManifestSnapshot {
        // A damaged manifest is what this rebuild may be repairing. Without it, place the new
        // generation, revision and transaction watermark above anything still on disk.
        val previous = try {
            readManifestOrNull(noteId, branchId)
        } catch (damaged: StorageCorruptionException) {
            Log.w(TAG, "rebuilding over a damaged page store noteId=$noteId branchId=$branchId: ${damaged.message}")
            null
        }
        return publishGeneration(
            noteId, branchId, pages, strokes, images, mathWidgets, pendingOperationCount,
            previous, unreadablePrevious = previous == null && isActive(noteId, branchId),
        )
    }

    /**
     * Publishes a new generation holding exactly [pages] with [strokes], [images] and [mathWidgets],
     * replacing whatever the branch had. [previous] is the manifest it replaces, with its commits
     * applied; null with [unreadablePrevious] when there was one that could not be read.
     */
    private fun publishGeneration(
        noteId: Long,
        branchId: String,
        pages: List<PageContentData>,
        strokes: List<StrokeData>,
        images: List<ImageObjectData>,
        mathWidgets: List<MathWidget>,
        pendingOperationCount: Int,
        previous: PageStoreManifestSnapshot?,
        unreadablePrevious: Boolean,
    ): PageStoreManifestSnapshot {
        require(pages.isNotEmpty() && pages.all { it.pageId > 0L })
        val generation = maxOf(previous?.storageGeneration ?: 0L, highestGenerationOnDisk(noteId, branchId)) + 1L
        val clearEpoch = (previous?.clearEpoch ?: -1L) + 1L
        val revisionSeen = revisionsSeen[fileStore.branchPageManifestFile(noteId, branchId).absolutePath] ?: 0L
        val previousRevision = when {
            // A repair's [previous] lacks the commits the log lost; open sessions hold the revision with them.
            previous != null -> maxOf(previous.revision, revisionSeen)
            // Sessions hold the old revision and require it never to move backwards; counters
            // advance by one per write, so the wall clock is far above any of them, unless an
            // earlier rebuild like this one used a clock that has since gone back.
            unreadablePrevious -> maxOf(
                unknownRevisionFloor(),
                revisionSeen,
                1L,
            )
            else -> 0L
        }
        val transactionWatermark = previous?.lastAppliedTransactionSequence
            ?: highestCommittedSequenceOnDisk(noteId, branchId)
        val orderedPages = pages.sortedBy(PageContentData::pageIndex)
        val validPageIds = orderedPages.mapTo(hashSetOf(), PageContentData::pageId)
        val normalizedStrokes = strokes.mapNotNull { stroke ->
            val resolvedPage = if (stroke.pageId > 0L) {
                orderedPages.firstOrNull { it.pageId == stroke.pageId }
            } else {
                orderedPages.getOrNull(stroke.pageIndex)
            }
            if (resolvedPage == null) null
            else stroke.copy(pageId = resolvedPage.pageId, pageIndex = resolvedPage.pageIndex)
        }
        if (normalizedStrokes.size != strokes.size) {
            Log.w(TAG, "migration dropped ${strokes.size - normalizedStrokes.size} orphan strokes noteId=$noteId branchId=$branchId")
        }
        val pageLocalStrokes = normalizedStrokes.filter {
            it.coordinateSpace != StrokeCoordinateSpace.DocumentGlobal && it.pageId in validPageIds
        }.groupBy(StrokeData::pageId)
        val globalStrokes = normalizedStrokes.filter {
            it.coordinateSpace == StrokeCoordinateSpace.DocumentGlobal || it.pageId !in validPageIds
        }
        val imagesByPage = images.filter { it.pageId in validPageIds }.groupBy(ImageObjectData::pageId)
        val mathByPage = mathWidgets.filter { it.notePageId in validPageIds }.groupBy { requireNotNull(it.notePageId) }

        // The global shard goes last: a generation that has one is complete ([newestCompleteGeneration]).
        deletingGenerationOnFailure(noteId, branchId, generation) {
            orderedPages.forEach { page ->
                val directory = pageGenerationDir(noteId, branchId, page.pageId, generation)
                writeStrokeSnapshot(directory, clearEpoch, pageLocalStrokes[page.pageId].orEmpty())
                writeImages(directory, imagesByPage[page.pageId].orEmpty())
                writeMath(directory, mathByPage[page.pageId].orEmpty())
            }
            writeStrokeSnapshot(globalGenerationDir(noteId, branchId, generation), clearEpoch, globalStrokes)
        }

        val manifest = PageStoreManifestSnapshot(
            branchId = branchId,
            revision = previousRevision + 1L,
            contentRevision = previousRevision + 1L,
            storageGeneration = generation,
            clearEpoch = clearEpoch,
            pages = orderedPages,
            strokePageIndex = normalizedStrokes.associate { stroke ->
                stroke.id to if (stroke.coordinateSpace == StrokeCoordinateSpace.DocumentGlobal) {
                    GLOBAL_PAGE_ID
                } else {
                    stroke.pageId.takeIf(validPageIds::contains) ?: GLOBAL_PAGE_ID
                }
            },
            pendingOperationCount = pendingOperationCount.coerceAtLeast(0),
            // Old commits (and transaction files) can survive a crash after publishing the manifest
            // but before pruning them. Keep their sequences below the new generation's watermark.
            nextTransactionSequence = previous?.nextTransactionSequence ?: (transactionWatermark + 1L),
            lastAppliedTransactionSequence = transactionWatermark,
            // The new generation holds everything up to here, and the commit log is emptied below.
            compactedThroughSequence = transactionWatermark,
        )

        deletingGenerationOnFailure(noteId, branchId, generation) {
            verifyGeneration(noteId, branchId, manifest, normalizedStrokes, images, mathWidgets)
        }
        // The old generation and its commits are dropped below, so the new one must be durable first:
        // its files, the directories made for them, and the manifest. A first generation replaces none.
        val replacesGeneration = previous != null || unreadablePrevious || isActive(noteId, branchId)
        if (replacesGeneration) syncGenerationDirectories(noteId, branchId, orderedPages, generation)
        // Until the new manifest is installed, an older `.prev` still serves the old generation, which
        // the repair may just have used it for. From then on only the new generation counts, and
        // stroke batches do not write the manifest: without a copy of this one there would be
        // nothing to fall back on until the next page operation.
        writeManifest(noteId, branchId, manifest, keepPrevious = false)
        if (replacesGeneration) syncManifest(noteId, branchId)
        keepPreviousByCopy(fileStore.branchPageManifestFile(noteId, branchId))
        afterGenerationPublished?.invoke()
        deleteTree(fileStore.branchPageTransactionsDir(noteId, branchId))
        resetCommitLog(noteId, branchId)
        cleanupOldGenerations(noteId, branchId, generation)
        Log.d(TAG, "published noteId=$noteId branchId=$branchId generation=$generation pages=${pages.size}")
        return manifest
    }

    fun readPage(noteId: Long, branchId: String, pageId: Long): DocumentPageSnapshot {
        val manifest = readManifest(noteId, branchId)
        return readPage(noteId, branchId, manifest, pageId)
    }

    fun readPage(
        noteId: Long,
        branchId: String,
        manifest: PageStoreManifestSnapshot,
        pageId: Long,
        checkActive: () -> Unit = {},
        reusable: List<Stroke> = emptyList(),
    ): DocumentPageSnapshot = buildPage(readPageData(noteId, branchId, manifest, pageId), checkActive, reusable)

    /**
     * Everything [readPage] reads, without building native ink: the caller holds the
     * note lock for this and calls [buildPage] after releasing it.
     */
    fun readPageData(
        noteId: Long,
        branchId: String,
        manifest: PageStoreManifestSnapshot,
        pageId: Long,
    ): PageStoreReadPage {
        val page = manifest.pages.firstOrNull { it.pageId == pageId }
            ?: throw IOException("Unknown pageId=$pageId noteId=$noteId branchId=$branchId")
        // Missing or damaged math and images fail the page before any ink is built.
        val widgets = readPageMathWidgets(noteId, branchId, manifest, pageId)
        val images = readPageImages(noteId, branchId, manifest, pageId)
        val strokes = readPageStrokeData(noteId, branchId, manifest, pageId)
        return PageStoreReadPage(noteId, branchId, page, strokes, widgets, images)
    }

    /** Builds [data]'s native ink; reads nothing, so it needs no lock. */
    fun buildPage(
        data: PageStoreReadPage,
        checkActive: () -> Unit = {},
        reusable: List<Stroke> = emptyList(),
    ): DocumentPageSnapshot {
        val pageId = data.page.pageId
        val diagnostic = com.lavacrafter.notes.performance.NativeConstructionDiagnostics.observer
        val diagnosticTicket = diagnostic?.pageStarted(data.noteId, data.branchId, pageId)
        val strokes = mutableListOf<Stroke>()
        var rebuildFailed = false
        var rebuildCancelled = false
        try {
            checkActive()
            strokeManager.rebuildStrokeBatch(reusable.associateBy(Stroke::id)) { rebuild ->
                rebuildCancellablePageRows(data.strokes, strokes, checkActive, rebuild)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            rebuildCancelled = true
            throw cancelled
        } catch (failure: Throwable) {
            rebuildFailed = true
            throw failure
        } finally {
            if (diagnostic != null && diagnosticTicket != null) {
                diagnostic.pageFinished(diagnosticTicket, strokes.size, rebuildFailed, rebuildCancelled)
            }
        }
        return DocumentPageSnapshot(
            pageId = pageId,
            pageIndex = data.page.pageIndex,
            pageContent = data.page,
            strokes = strokes,
            mathWidgets = data.mathWidgets,
            imageObjects = data.imageObjects,
        )
    }

    /** Refreshing math must not construct then discard the page's immutable native ink. */
    internal fun readPageMathWidgets(
        noteId: Long,
        branchId: String,
        manifest: PageStoreManifestSnapshot,
        pageId: Long,
    ): List<MathWidget> {
        val page = manifest.pages.firstOrNull { it.pageId == pageId }
            ?: throw IOException("Unknown pageId=$pageId noteId=$noteId branchId=$branchId")
        if (pageId in manifest.unwrittenPageIds) return emptyList()
        val widgets = readMath(pageGenerationDir(noteId, branchId, pageId, manifest.storageGeneration)).map { widget ->
            widget.copy(notePageId = pageId, pageIndex = notePageIndexToStoredMathPageIndex(page.pageIndex))
        }
        ensureNextMathWidgetIdAtLeast((widgets.maxOfOrNull(MathWidget::id) ?: 0L) + 1L)
        ensureNextMathDependencyGroupIdAtLeast((widgets.mapNotNull { it.dependency?.groupId }.maxOrNull() ?: 0L) + 1L)
        return widgets
    }

    /** The page's images as [readPage] returns them, without building its ink. */
    internal fun readPageImages(
        noteId: Long,
        branchId: String,
        manifest: PageStoreManifestSnapshot,
        pageId: Long,
    ): List<ImageObjectData> {
        val page = manifest.pages.firstOrNull { it.pageId == pageId }
            ?: throw IOException("Unknown pageId=$pageId noteId=$noteId branchId=$branchId")
        if (pageId in manifest.unwrittenPageIds) return emptyList()
        return readImages(pageGenerationDir(noteId, branchId, pageId, manifest.storageGeneration)).map { image ->
            image.copy(pageId = pageId, pageIndex = page.pageIndex)
        }
    }

    /**
     * What the asset scan needs: every page (their backgrounds) and every page's images,
     * without ink, math, recovery or repair. Throws when any of it cannot be read.
     */
    internal fun readAssetSourcesForScan(noteId: Long, branchId: String): PageStoreAssetSources {
        val stored = readManifestWithoutRecovery(noteId, branchId)
        // A committed transaction the manifest has not applied can make an unwritten page a written
        // one, whose images count. Applying one of a branch not yet converted takes a repair, and
        // commits beside a version 1 manifest are not its own; the scan gives up on both instead.
        val after = stored.lastAppliedTransactionSequence
        if (readTransactionFiles(fileStore.branchPageTransactionsDir(noteId, branchId), after).any { it.committed } ||
            (stored.version < MANIFEST_VERSION && commitsAfter(noteId, branchId, after).isNotEmpty())
        ) {
            throw IOException("Page store has unconverted committed transactions noteId=$noteId branchId=$branchId")
        }
        val manifest = withCommitsApplied(noteId, branchId, stored)
        val images = manifest.pages
            .filter { it.pageId !in manifest.unwrittenPageIds }
            .flatMap { page -> readImages(pageGenerationDir(noteId, branchId, page.pageId, manifest.storageGeneration)) }
        return PageStoreAssetSources(manifest.pages, images)
    }

    internal fun readPageStrokeData(noteId: Long, branchId: String, pageId: Long): List<StrokeData> =
        readPageStrokeData(noteId, branchId, readManifest(noteId, branchId), pageId)

    /** [pageId]'s strokes: its own and the global shard's that belong to it, all placed on it. */
    internal fun readPageStrokeData(
        noteId: Long,
        branchId: String,
        manifest: PageStoreManifestSnapshot,
        pageId: Long,
    ): List<StrokeData> {
        val page = manifest.pages.firstOrNull { it.pageId == pageId }
            ?: throw IOException("Unknown pageId=$pageId noteId=$noteId branchId=$branchId")
        val localData = if (pageId in manifest.unwrittenPageIds) emptyList() else readMergedStrokeData(noteId, branchId, pageId, manifest)
        val globalData = readMergedStrokeData(noteId, branchId, GLOBAL_PAGE_ID, manifest).filter { stroke -> stroke.pageId == pageId || (stroke.pageId <= 0L && stroke.pageIndex == page.pageIndex) }
        return (localData + globalData).map { it.copy(pageId = pageId, pageIndex = page.pageIndex) }
    }

    fun loadAggregate(noteId: Long, branchId: String): PageStoreAggregate = buildAggregate(readAggregateData(noteId, branchId))

    /** Every page's data, as [loadAggregate] reads it, without building ink. */
    fun readAggregateData(noteId: Long, branchId: String): PageStoreAggregateData {
        val manifest = readManifest(noteId, branchId)
        return PageStoreAggregateData(manifest, manifest.pages.map { readPageData(noteId, branchId, manifest, it.pageId) })
    }

    fun buildAggregate(data: PageStoreAggregateData, checkActive: () -> Unit = {}): PageStoreAggregate {
        val manifest = data.manifest
        val pages = List(data.pageCount) { index -> buildPage(data.takePage(index), checkActive) }
        val strokesById = linkedMapOf<Int, Stroke>()
        pages.flatMap(DocumentPageSnapshot::strokes).forEach { strokesById[it.id] = it }
        return PageStoreAggregate(
            manifest = manifest,
            strokes = strokesById.values.toList(),
            mathWidgets = pages.flatMap(DocumentPageSnapshot::mathWidgets).distinctBy(MathWidget::id),
            imageObjects = pages.flatMap(DocumentPageSnapshot::imageObjects).distinctBy(ImageObjectData::id),
        )
    }

    /**
     * Commits one transaction and leaves the manifest as it is: [readManifest] applies the commit,
     * and the next write that needs the manifest stores the result.
     */
    fun appendMutations(noteId: Long, branchId: String, mutations: List<BranchNoteMutation>) {
        if (mutations.isEmpty()) return
        appendSplitting(noteId, branchId, mutations, mutations.size)
    }

    /**
     * Commits [mutations] as one transaction, or, when its commit record would be too large, as
     * several in order: each commit then holds a prefix of the batch, so a crash between them leaves
     * a state the batch passed through. [pendingOperationDelta] counts the user's operations once.
     */
    private fun appendSplitting(noteId: Long, branchId: String, mutations: List<BranchNoteMutation>, pendingOperationDelta: Int) {
        try {
            appendTransaction(noteId, branchId, mutations, pendingOperationDelta)
        } catch (tooLarge: PageStoreCommitTooLargeException) {
            val (first, second) = splitForCommit(mutations) ?: throw tooLarge
            Log.w(TAG, "splitting a stroke batch of ${mutations.size} changes: ${tooLarge.message}")
            appendSplitting(noteId, branchId, first, pendingOperationDelta)
            appendSplitting(noteId, branchId, second, 0)
        }
    }

    /** Two halves applied in order equal [mutations]; null when it is a single change that cannot be split. */
    private fun splitForCommit(mutations: List<BranchNoteMutation>): Pair<List<BranchNoteMutation>, List<BranchNoteMutation>>? {
        if (mutations.size > 1) return mutations.subList(0, mutations.size / 2) to mutations.subList(mutations.size / 2, mutations.size)
        val only = mutations.single()
        if (only.type != OpType.REMOVE_MANY || only.targetIds.size < 2) return null
        val half = only.targetIds.size / 2
        return listOf(only.copy(targetIds = only.targetIds.subList(0, half))) to listOf(only.copy(targetIds = only.targetIds.subList(half, only.targetIds.size)))
    }

    private fun appendTransaction(noteId: Long, branchId: String, mutations: List<BranchNoteMutation>, pendingOperationDelta: Int) {
        val manifest = readManifest(noteId, branchId)
        // An attempt that died before its commit was durable may have left records under this
        // sequence; nothing else marks them. The nonce keeps those records out of this transaction.
        val sequence = manifest.nextTransactionSequence
        val nonce = newTransactionNonce()
        var epoch = manifest.clearEpoch
        val simulatedIndex = manifest.strokePageIndex.toMutableMap()
        val records = mutableListOf<RoutedPageOperation>()
        val updates = linkedMapOf<Int, Long?>()

        mutations.forEach { mutation ->
            when (mutation.type) {
                OpType.CLEAR -> {
                    epoch += 1L
                    // A new epoch starts the index empty (applyTransaction); a removal per stroke would
                    // only grow the commit record towards the log's record limit.
                    updates.clear()
                    simulatedIndex.clear()
                    records.clear()
                }
                OpType.ADD -> mutation.stroke?.let { stroke ->
                    val raw = strokeManager.toStrokeData(stroke)
                    if (raw.points.isEmpty()) return@let
                    val data = withResolvedPage(manifest, raw) ?: run {
                        // The legacy log keeps it as an orphan, which a rebuild drops. There the
                        // orphan also replaces the stroke's earlier position (same id), so that
                        // position goes here too.
                        Log.w(TAG, "append skipped stroke ${raw.id} of an absent page pageId=${raw.pageId} pageIndex=${raw.pageIndex} noteId=$noteId branchId=$branchId")
                        simulatedIndex.remove(raw.id)?.let { oldPageId ->
                            records += routedRemove(sequence, nonce, epoch, oldPageId, listOf(raw.id))
                            updates[raw.id] = null
                        }
                        return@let
                    }
                    val targetPageId = if (data.coordinateSpace == StrokeCoordinateSpace.DocumentGlobal) GLOBAL_PAGE_ID else data.pageId
                    simulatedIndex[data.id]?.takeIf { it != targetPageId }?.let { oldPageId ->
                        records += routedRemove(sequence, nonce, epoch, oldPageId, listOf(data.id))
                    }
                    records += RoutedPageOperation(
                        targetPageId,
                        PageStrokeOperationRecord(
                            transactionSequence = sequence,
                            clearEpoch = epoch,
                            operation = NoteOperation(OpType.ADD, stroke = data),
                            transactionNonce = nonce,
                        ),
                    )
                    simulatedIndex[data.id] = targetPageId
                    updates[data.id] = targetPageId
                }
                OpType.REMOVE_MANY -> {
                    mutation.targetIds.groupBy { simulatedIndex[it] ?: GLOBAL_PAGE_ID }.forEach { (pageId, ids) ->
                        records += routedRemove(sequence, nonce, epoch, pageId, ids)
                    }
                    mutation.targetIds.forEach { id ->
                        simulatedIndex.remove(id)
                        updates[id] = null
                    }
                }
            }
        }

        commitTransaction(noteId, branchId, manifest, sequence, nonce, epoch, records, updates, pendingOperationDelta) {
            // First content of an unwritten page: its shard files go first, the transaction that
            // makes it written (applyTransactions) after them.
            records.mapTo(linkedSetOf(), RoutedPageOperation::pageId).filter { it in manifest.unwrittenPageIds }
                .forEach { pageId -> materializePage(noteId, branchId, manifest, pageId) }
        }
    }

    /**
     * Logs and commits one transaction; [applyTransaction] then gives the manifest with it. Each page
     * log is durable (and, when new, its directory entry) before the commit is appended: the
     * commit is the only thing that makes its records count, and nothing else holds a copy of them.
     * A commit record over [maxCommitBytes] throws [PageStoreCommitTooLargeException] before
     * anything is written, [beforeLogs] included.
     */
    private fun commitTransaction(
        noteId: Long,
        branchId: String,
        manifest: PageStoreManifestSnapshot,
        sequence: Long,
        nonce: Long,
        resultingClearEpoch: Long,
        records: List<RoutedPageOperation>,
        updates: Map<Int, Long?>,
        pendingOperationDelta: Int,
        beforeLogs: () -> Unit = {},
    ): PageStoreCommit {
        val byPage = records.groupBy(RoutedPageOperation::pageId)
        val commit = PageStoreCommit(
            sequence = sequence,
            nonce = nonce,
            resultingClearEpoch = resultingClearEpoch,
            indexUpdates = updates.map { (id, pageId) -> StrokeIndexUpdate(id, pageId) },
            pendingOperationDelta = pendingOperationDelta,
            pageIds = byPage.keys.toList(),
            // Placeholders of the size the real ones will have.
            logs = byPage.keys.map { CommittedLog(it, run = -1L, end = -1L) },
        )
        // Otherwise the page logs would take records that the commit log then refuses to commit.
        val commitBytes = encodeCommit(commit).size
        if (commitBytes > maxCommitBytes) {
            throw PageStoreCommitTooLargeException(
                "page commit of ${updates.size} index updates is $commitBytes bytes, over $maxCommitBytes noteId=$noteId branchId=$branchId",
            )
        }
        requireNoCommitsLost(noteId, branchId, manifest)
        // None in a store of an older version, or in one copied or restored from a backup. The current one was just read.
        val manifestFile = fileStore.branchPageManifestFile(noteId, branchId)
        if (!previousFile(manifestFile).isFile) keepPreviousByCopy(manifestFile)
        beforeLogs()
        val committed = commitLogState(noteId, branchId)
        val logs = byPage.mapNotNull { (pageId, routed) ->
            val file = operationFile(noteId, branchId, manifest.storageGeneration, pageId)
            val appended = appendRecords(noteId, file, routed.map(RoutedPageOperation::record), committed.committedEnds(pageId))
            if (appended.run == 0L) null else CommittedLog(pageId, appended.run, appended.end)
        }
        return commit.copy(logs = logs).also {
            appendCommits(noteId, branchId, listOf(it))
            afterTransactionCommitted?.invoke()
        }
    }

    /**
     * Writes empty shard files for an unwritten page, [images] or [math] in place of the empty
     * ones when given. The page stays unwritten until a commit names it or a manifest without it is
     * published.
     */
    private fun materializePage(
        noteId: Long,
        branchId: String,
        manifest: PageStoreManifestSnapshot,
        pageId: Long,
        images: List<ImageObjectData> = emptyList(),
        math: List<MathWidget> = emptyList(),
    ) {
        val directory = pageGenerationDir(noteId, branchId, pageId, manifest.storageGeneration)
        writeStrokeSnapshot(directory, manifest.clearEpoch, emptyList())
        writeImages(directory, images)
        writeMath(directory, math)
    }

    /**
     * Replaces the images of each page in [pageIds] with those of [imageObjects] on it, with one
     * manifest write. [manifest]: the current manifest, when the caller has read it and nothing
     * has written this page store since (see [applyPageList]).
     */
    fun replaceImagePages(
        noteId: Long,
        branchId: String,
        pageIds: Set<Long>,
        imageObjects: List<ImageObjectData>,
        manifest: PageStoreManifestSnapshot = readManifest(noteId, branchId),
    ) {
        val validIds = manifest.pages.mapTo(hashSetOf(), PageContentData::pageId)
        val imagePageIds = imageObjects.mapTo(hashSetOf(), ImageObjectData::pageId)
        // An unwritten page already reads as having no images: saving none leaves it unwritten.
        val written = pageIds.filter { it in validIds && (it !in manifest.unwrittenPageIds || it in imagePageIds) }
        if (written.isEmpty()) return
        written.forEach { pageId ->
            val images = imageObjects.filter { it.pageId == pageId }
            if (pageId in manifest.unwrittenPageIds) {
                materializePage(noteId, branchId, manifest, pageId, images = images)
            } else {
                writeImages(pageGenerationDir(noteId, branchId, pageId, manifest.storageGeneration), images, keepPrevious = true)
            }
        }
        publishManifest(noteId, branchId, manifest.withContentChange().copy(unwrittenPageIds = manifest.unwrittenPageIds - written.toSet()))
    }

    fun replaceMathPage(noteId: Long, branchId: String, pageIndex: Int, widgets: List<MathWidget>) {
        val manifest = readManifest(noteId, branchId)
        val page = manifest.pages.firstOrNull { it.pageIndex == pageIndex } ?: return
        writePageMath(
            noteId, branchId, manifest, page.pageId,
            widgets.map { it.copy(notePageId = page.pageId, pageIndex = notePageIndexToStoredMathPageIndex(pageIndex)) },
        )
        publishManifest(noteId, branchId, manifest.withContentChange().copy(unwrittenPageIds = manifest.unwrittenPageIds - page.pageId))
    }

    private fun writePageMath(noteId: Long, branchId: String, manifest: PageStoreManifestSnapshot, pageId: Long, widgets: List<MathWidget>) {
        if (pageId in manifest.unwrittenPageIds) {
            materializePage(noteId, branchId, manifest, pageId, math = widgets)
        } else {
            writeMath(pageGenerationDir(noteId, branchId, pageId, manifest.storageGeneration), widgets, keepPrevious = true)
        }
    }

    /**
     * Publishes [pages], the page list a page operation produced, with one manifest
     * write. Pages new to the list have no content and become unwritten. Pages that left it
     * are deleted: their strokes in the global shard by one transaction before the manifest,
     * their page-local strokes from the stroke index in the manifest, their directory after it.
     *
     * [manifest]: the current manifest, when the caller has read it and nothing has written this
     * page store since (it holds the note lock throughout). It carries the whole stroke index, so
     * reading it twice is not free.
     */
    fun applyPageList(
        noteId: Long,
        branchId: String,
        pages: List<PageContentData>,
        manifest: PageStoreManifestSnapshot = readManifest(noteId, branchId),
    ) {
        val ordered = pages.sortedBy(PageContentData::pageIndex)
        val ids = ordered.map(PageContentData::pageId).toSet()
        requireValidPageList(ordered)
        if (ordered == manifest.pages) return
        val previous = manifest.pages.mapTo(linkedSetOf(), PageContentData::pageId)
        val removed = previous - ids
        // A deleted page's log may be the only one that shows the loss.
        if (removed.isNotEmpty()) requireNoCommitsLost(noteId, branchId, manifest)
        if (globalStrokeIdsOf(noteId, branchId, manifest, removed).isNotEmpty()) {
            // Removing them takes a commit, and the page list a manifest: a crash between the two
            // would keep the page without them. A new generation does both at once. Global strokes
            // come from versions before page-local ink, so this is rare.
            republishWithPageList(noteId, branchId, manifest, ordered, previous)
            removed.forEach { pageId -> deletePageDirectory(noteId, File(fileStore.branchPageShardsDir(noteId, branchId), pageId.toString())) }
            return
        }
        publishManifest(
            noteId,
            branchId,
            manifest.withContentChange().copy(
                pages = ordered,
                strokePageIndex = manifest.strokePageIndex.filterValues { it !in removed },
                unwrittenPageIds = manifest.unwrittenPageIds - removed + (ids - previous),
            ),
        )
        removed.forEach { pageId -> deletePageDirectory(noteId, File(fileStore.branchPageShardsDir(noteId, branchId), pageId.toString())) }
    }

    /**
     * Publishes a new generation with [ordered] as the page list: pages of [manifest] keep their
     * content (global strokes included), pages it does not list are new and empty, and pages it
     * lists that [ordered] does not are gone.
     */
    private fun republishWithPageList(
        noteId: Long,
        branchId: String,
        manifest: PageStoreManifestSnapshot,
        ordered: List<PageContentData>,
        previousIds: Set<Long>,
    ) {
        val kept = ordered.filter { it.pageId in previousIds }
        val strokes = kept.flatMap { page -> readPageStrokeData(noteId, branchId, manifest, page.pageId) }
            .map { stroke -> stroke.copy(pageIndex = ordered.first { it.pageId == stroke.pageId }.pageIndex) }
        val images = kept.flatMap { page -> readPageImages(noteId, branchId, manifest, page.pageId) }
        val math = kept.flatMap { page -> readPageMathWidgets(noteId, branchId, manifest, page.pageId) }
        publishGeneration(
            noteId, branchId, ordered, strokes, images, math,
            pendingOperationCount = manifest.pendingOperationCount,
            previous = manifest,
            unreadablePrevious = false,
        )
    }

    /**
     * Publishes [pages], in which [targetPageId], a page [manifest] does not list, is a copy of
     * [sourcePageId], one it does. [strokes], [images] and [math] are the copy's content, already
     * on [targetPageId] with their new IDs. The copy of an unwritten page is unwritten too: it can
     * hold global strokes only. A copy that [checkPageCopy] refuses throws [IllegalStateException]
     * and writes nothing.
     */
    fun copyPage(
        noteId: Long,
        branchId: String,
        pages: List<PageContentData>,
        sourcePageId: Long,
        targetPageId: Long,
        strokes: List<StrokeData>,
        images: List<ImageObjectData>,
        math: List<MathWidget>,
        manifest: PageStoreManifestSnapshot = readManifest(noteId, branchId),
    ) {
        checkPageCopy(noteId, branchId, pages, sourcePageId, targetPageId, strokes, images, math, manifest)
        val ordered = pages.sortedBy(PageContentData::pageIndex)
        val target = ordered.first { it.pageId == targetPageId }
        val copies = strokes.map { it.copy(pageId = targetPageId, pageIndex = target.pageIndex) }
        val (globalCopies, localCopies) = copies.partition { it.coordinateSpace == StrokeCoordinateSpace.DocumentGlobal }
        val sourceUnwritten = sourcePageId in manifest.unwrittenPageIds

        if (!sourceUnwritten) {
            val directory = pageGenerationDir(noteId, branchId, targetPageId, manifest.storageGeneration)
            writeStrokeSnapshot(directory, manifest.clearEpoch, localCopies)
            writeImages(directory, images)
            writeMath(directory, math)
        }
        var next = manifest
        if (globalCopies.isNotEmpty()) {
            val sequence = manifest.nextTransactionSequence
            val nonce = newTransactionNonce()
            val committed = commitTransaction(
                noteId, branchId, manifest, sequence, nonce, manifest.clearEpoch,
                records = globalCopies.map { stroke ->
                    RoutedPageOperation(
                        GLOBAL_PAGE_ID,
                        PageStrokeOperationRecord(
                            transactionSequence = sequence,
                            clearEpoch = manifest.clearEpoch,
                            operation = NoteOperation(OpType.ADD, stroke = stroke),
                            transactionNonce = nonce,
                        ),
                    )
                },
                updates = globalCopies.associate { it.id to GLOBAL_PAGE_ID },
                pendingOperationDelta = 0,
            )
            next = applyTransaction(next, committed)
        }
        publishManifest(
            noteId,
            branchId,
            next.withContentChange().copy(
                pages = ordered,
                strokePageIndex = next.strokePageIndex + localCopies.associate { it.id to targetPageId },
                unwrittenPageIds = if (sourceUnwritten) next.unwrittenPageIds + targetPageId else next.unwrittenPageIds,
            ),
        )
    }

    /**
     * Throws [IllegalStateException] unless [copyPage] can take this copy: [pages] must be
     * [manifest]'s list with [targetPageId] added, the copy of an unwritten page may hold global
     * strokes only, and no copied stroke ID may be in the stroke index, where it would move that
     * stroke to the copy. The caller computed the copy from [manifest], so a refusal is a bug; it
     * checks before writing the legacy files, so that a refused copy reaches neither side.
     */
    fun checkPageCopy(
        noteId: Long,
        branchId: String,
        pages: List<PageContentData>,
        sourcePageId: Long,
        targetPageId: Long,
        strokes: List<StrokeData>,
        images: List<ImageObjectData>,
        math: List<MathWidget>,
        manifest: PageStoreManifestSnapshot,
    ) {
        requireValidPageList(pages.sortedBy(PageContentData::pageIndex))
        val previous = manifest.pages.mapTo(linkedSetOf(), PageContentData::pageId)
        check(sourcePageId in previous && targetPageId !in previous && pages.map(PageContentData::pageId).toSet() == previous + targetPageId) {
            "Page copy $sourcePageId -> $targetPageId does not match the manifest noteId=$noteId branchId=$branchId"
        }
        val local = strokes.filterNot { it.coordinateSpace == StrokeCoordinateSpace.DocumentGlobal }
        check(sourcePageId !in manifest.unwrittenPageIds || (local.isEmpty() && images.isEmpty() && math.isEmpty())) {
            "Content on the copy of unwritten page $sourcePageId noteId=$noteId branchId=$branchId"
        }
        check(strokes.none { it.id in manifest.strokePageIndex }) { "Copied stroke IDs in use noteId=$noteId branchId=$branchId" }
    }

    /**
     * True when [pageId] is listed and holds nothing: no strokes, whether in its own shard or in
     * the global shard by its page, no images and no math. The global shard is read only when the
     * stroke index points into it.
     */
    fun pageHoldsNothing(noteId: Long, branchId: String, pageId: Long): Boolean {
        val manifest = readManifest(noteId, branchId)
        if (manifest.pages.none { it.pageId == pageId }) return false
        if (pageId in manifest.strokePageIndex.values) return false
        if (globalStrokeIdsOf(noteId, branchId, manifest, setOf(pageId)).isNotEmpty()) return false
        if (pageId in manifest.unwrittenPageIds) return true
        return readMergedStrokeData(noteId, branchId, pageId, manifest).isEmpty() &&
            readPageImages(noteId, branchId, manifest, pageId).isEmpty() &&
            readPageMathWidgets(noteId, branchId, manifest, pageId).isEmpty()
    }

    private fun requireValidPageList(ordered: List<PageContentData>) {
        val ids = ordered.map(PageContentData::pageId)
        require(ids.isNotEmpty() && ids.all { it > 0L } && ids.toSet().size == ids.size) { "Invalid page list $ids" }
    }

    /** IDs of global-shard strokes that belong to [pageIds], by the rule [readPageStrokeData] reads them with. */
    private fun globalStrokeIdsOf(noteId: Long, branchId: String, manifest: PageStoreManifestSnapshot, pageIds: Set<Long>): List<Int> {
        if (pageIds.isEmpty() || manifest.strokePageIndex.values.none { it == GLOBAL_PAGE_ID }) return emptyList()
        val indexes = manifest.pages.filter { it.pageId in pageIds }.mapTo(hashSetOf(), PageContentData::pageIndex)
        return readMergedStrokeData(noteId, branchId, GLOBAL_PAGE_ID, manifest)
            .filter { it.pageId in pageIds || (it.pageId <= 0L && it.pageIndex in indexes) }
            .map(StrokeData::id)
    }

    /**
     * Replaces the math of each page in [widgetsByPage] with its list, written as given, with one
     * manifest write. Pages not in the manifest are skipped; when none is left nothing is written.
     * [manifest] as for [replaceImagePages].
     */
    fun replaceMathPages(
        noteId: Long,
        branchId: String,
        widgetsByPage: Map<Long, List<MathWidget>>,
        manifest: PageStoreManifestSnapshot = readManifest(noteId, branchId),
    ) {
        val validIds = manifest.pages.mapTo(hashSetOf(), PageContentData::pageId)
        val pages = widgetsByPage.filterKeys(validIds::contains)
        if (pages.isEmpty()) return
        pages.forEach { (pageId, widgets) -> writePageMath(noteId, branchId, manifest, pageId, widgets) }
        publishManifest(noteId, branchId, manifest.withContentChange().copy(unwrittenPageIds = manifest.unwrittenPageIds - pages.keys))
    }

    /**
     * Compacts one shard at a time; no aggregate stroke list is materialized. A shard without
     * operation records is left as is: a stale-epoch snapshot already reads as empty, and each
     * rewrite is an fsynced AtomicFile, so rewriting every page made the cost scale with page count.
     */
    fun compact(noteId: Long, branchId: String): PageStoreCompaction {
        val manifest = readManifest(noteId, branchId)
        // Before any log is emptied: one shard's log alone may not show that commits are lost.
        requireNoCommitsLost(noteId, branchId, manifest)
        val shards = manifest.pages.map(PageContentData::pageId).filter { it !in manifest.unwrittenPageIds } + GLOBAL_PAGE_ID
        val skipped = mutableListOf<StorageCorruptionException>()
        val folded = mutableListOf<File>()
        shards.forEach { pageId ->
            val directory = shardDir(noteId, branchId, pageId, manifest.storageGeneration)
            if (File(directory, "strokes.ops").length() == 0L) return@forEach
            // One damaged shard must not stop the others from being folded. It keeps its log,
            // and the commit log its records need to count as committed.
            val merged = try {
                readMergedStrokeData(noteId, branchId, pageId, manifest)
            } catch (damaged: StorageCorruptionException) {
                Log.w(TAG, "compaction skipped ${directory.path}: ${damaged.message}")
                skipped += damaged
                return@forEach
            }
            installStrokeSnapshot(directory, manifest.clearEpoch, merged, keepPrevious = true)
            folded += directory
        }
        // No log is emptied before the snapshot that replaces it is durable, nor the commit log
        // before the manifest. All renames come first: the first fsync then usually covers the rest.
        folded.forEach(::syncInstalledSnapshots)
        writeManifest(
            noteId,
            branchId,
            // Same content in fewer files: retained page models stay valid.
            manifest.copy(
                revision = manifest.revision + 1L,
                contentRevision = manifest.effectiveContentRevision,
                pendingOperationCount = if (skipped.isEmpty()) 0 else manifest.pendingOperationCount,
                // A skipped shard keeps its records and the commit log they need, so nothing moves then.
                compactedThroughSequence = if (skipped.isEmpty()) manifest.lastAppliedTransactionSequence else manifest.compactedThroughSequence,
            ),
        )
        val dropCommits = skipped.isEmpty() && fileStore.branchPageCommitLogFile(noteId, branchId).length() > 0L
        if (dropCommits) syncManifest(noteId, branchId)
        folded.forEach(::emptyStrokeLog)
        // Every log is folded and truncated, so no record needs a commit any more. The truncations
        // and this reset are not fsynced: a power cut can undo any of them, and either way a
        // record reads as its snapshot already has it, or as dead. A later commit never vouches for
        // an undone record: it has a higher sequence, or reuses a dead attempt's with another nonce.
        if (dropCommits) resetCommitLog(noteId, branchId)
        deleteOrphanPageDirectories(noteId, branchId, manifest)
        return PageStoreCompaction(skipped)
    }

    /**
     * Replaces [branchId]'s page store with a new generation built from its own files, for damage
     * in any of them, which the caller keeps in [beforeReplacing] ([quarantineForRepair]):
     *
     * - The page list is the manifest's, else `manifest.bin.prev`'s (one write older): pages whose
     *   directory is gone are dropped, directories it does not list are added at the end. With
     *   neither readable, [allowDegraded] lists every page directory by ID with default page
     *   settings; without it this throws [PageStoreNeedsDegradedRecovery].
     * - The commits are those of `commit.log` and, in a branch still in the older format, of its
     *   transaction files; the records of a damaged one are taken.
     * - A shard is its snapshot, else its `.prev` (one compaction older), else empty, plus the
     *   records of its log that count: committed ones, and, when the commit log lost commits
     *   ([commitsLost]), every record above `compactedThroughSequence` whose sequence it does not
     *   name at all (an interrupted append's are taken too). A stroke found in several shards stays
     *   in the one whose record for it is newest; a shard that removed it has no say in the others.
     * - From a snapshot's `.prev`, strokes that a readable manifest no longer lists were erased since.
     * - Images and math are the page's files, else their `.prev` (one save older, less what another
     *   page's file has now and images whose file is gone), else none.
     * - With no page left to list, a new one, whose ID is [newPageId], takes their place.
     *
     * A file that is whole but cannot be read ([UnreadableUndamagedFileException]) stops the repair.
     * Everything is read first; [beforeReplacing] then runs, and only after it is anything written.
     *
     * Returns what could not be brought back as it was.
     */
    fun repairFromOwnFiles(
        noteId: Long,
        branchId: String,
        allowDegraded: Boolean = false,
        newPageId: () -> Long = { throw IOException("No page ID for a new page") },
        beforeReplacing: () -> Unit = {},
    ): PageStoreRepair {
        val losses = mutableListOf<String>()
        var contentMayBeMissing = false
        val manifestFile = fileStore.branchPageManifestFile(noteId, branchId)
        val stored = try {
            readManifestWithoutRecovery(noteId, branchId)
        } catch (undamaged: UnreadableUndamagedFileException) {
            throw undamaged
        } catch (failure: IOException) {
            losses += "manifest unreadable: ${failure.message}"
            null
        }
        val previous = if (stored != null) null else readPreviousManifest(noteId, branchId)
        if (stored == null && previous == null && !allowDegraded) {
            throw PageStoreNeedsDegradedRecovery(manifestFile, "Page manifest and its previous version are unreadable noteId=$noteId branchId=$branchId")
        }
        val commitFile = fileStore.branchPageCommitLogFile(noteId, branchId)
        // See [convertTransactionFiles]: next to a version 1 manifest, a commit log is a leftover.
        val olderFormat = stored != null && stored.version < MANIFEST_VERSION
        val salvagedCommits = if (olderFormat) OperationLog.Salvaged(emptyList(), damaged = false) else commitLog.salvage(commitFile)
        val transactions = salvageTransactionFiles(noteId, branchId, losses)
        val commits = (transactions.committed.map { it.toCommit() } + salvagedCommits.records)
            .groupBy(PageStoreCommit::sequence).mapValues { (_, list) -> list.last() }
        val base = (stored ?: previous)?.let { manifest ->
            applyTransactions(manifest, commits.values.filter { it.sequence > manifest.lastAppliedTransactionSequence }.sortedBy(PageStoreCommit::sequence))
        }
        val generation = base?.storageGeneration ?: newestCompleteGeneration(noteId, branchId)
        val pageDirIds = fileStore.branchPageShardsDir(noteId, branchId).listFiles().orEmpty()
            .filter { File(it, "g$generation").isDirectory }.mapNotNull { it.name.toLongOrNull() }.toSet()
        val pages: List<PageContentData> = when {
            stored != null -> base!!.pages.sortedBy(PageContentData::pageIndex)
            previous != null -> {
                losses += "page list from manifest.bin.prev"
                contentMayBeMissing = true
                val listed = base!!.pages.sortedBy(PageContentData::pageIndex)
                    // An unwritten page is only its background. Without that file it was deleted since.
                    .filter { it.pageId in pageDirIds || (it.pageId in base.unwrittenPageIds && !isBackgroundFileMissing(fileStore, noteId, it)) }
                listed + (pageDirIds - base.pages.map(PageContentData::pageId).toSet()).sorted().map { PageContentData(pageId = it) }
            }
            else -> {
                losses += "page list rebuilt from page directories with default settings"
                contentMayBeMissing = true
                pageDirIds.sorted().map { PageContentData(pageId = it) }
            }
        }.ifEmpty {
            // Every page was one that was never written on, and those have no directory.
            losses += "no page left to list; a blank one added"
            listOf(PageContentData(pageId = newPageId()))
        }.mapIndexed { index, page -> page.copy(pageIndex = index) }
        val unwritten = base?.unwrittenPageIds.orEmpty()
        // Transaction files leave gaps that are no loss, as [convertTransactionFiles] explains.
        val compactedThrough = (stored ?: previous)?.compactedThroughSequence?.takeUnless { olderFormat }
            ?: PageStoreManifestSnapshot.UNKNOWN_SEQUENCE

        // The shard logs, read whole whatever the commit log says. An unwritten page's files are an
        // interrupted first write, unless lost commits made it written.
        val writtenIds = pages.map(PageContentData::pageId).filter { it !in unwritten } + GLOBAL_PAGE_ID
        val maybeWrittenIds = pages.map(PageContentData::pageId).filter { it in unwritten && it in pageDirIds }
        val logs = (writtenIds + maybeWrittenIds).associateWith { pageId ->
            val file = operationFile(noteId, branchId, generation, pageId)
            val records = operationLog.salvage(file).also {
                if (it.damaged) {
                    losses += "log of shard $pageId damaged"
                    contentMayBeMissing = true
                }
            }.records
            // As the conversion does: a transaction the manifest lacks may hold the only copy of its records.
            val missing = transactions.committed.filter { it.sequence > ((stored ?: previous)?.lastAppliedTransactionSequence ?: Long.MAX_VALUE) }
                .filter { transaction -> records.none { it.transactionSequence == transaction.sequence && it.transactionNonce == transaction.nonce } }
                .flatMap { transaction -> transaction.records.filter { it.pageId == pageId }.map(RoutedPageOperation::record) }
            if (missing.isEmpty()) records else (records + missing).sortedBy(PageStrokeOperationRecord::transactionSequence)
        }
        val lost = commitsLost(
            salvagedCommits.damaged, commits.keys, compactedThrough,
            base?.nextTransactionSequence ?: ((commits.keys.maxOrNull() ?: compactedThrough) + 1L),
            logs.values.flatten().map(PageStrokeOperationRecord::transactionSequence),
        )
        if (lost) losses += "commit log lost commits; uncommitted records taken"
        fun counts(record: PageStrokeOperationRecord): Boolean {
            val nonce = commits[record.transactionSequence]?.nonce
            return if (nonce != null) nonce == record.transactionNonce
            else (lost && record.transactionSequence > compactedThrough) || record.transactionSequence in transactions.damagedSequences
        }
        val counted = logs.mapValues { (_, records) -> records.filter(::counts) }
        // A manifest older than the last write (manifest.bin.prev, or none) may still list a page as
        // unwritten that has been written since: then its files count.
        val shardIds = writtenIds + maybeWrittenIds.filter { stored == null || counted.getValue(it).isNotEmpty() }

        val shardSnapshots = shardIds.associateWith { pageId ->
            readWithPrevious(File(shardDir(noteId, branchId, pageId, generation), "strokes.snapshot"), losses, ::readStrokeSnapshotFile)
                .also { if (it == null || it.fromPrevious) contentMayBeMissing = true }
        }
        // Without the current manifest the clear epoch is the newest one anything has: a compaction
        // since `manifest.bin.prev` may have folded the clear into the snapshots and emptied the commit log.
        val snapshotEpoch = if (stored != null) 0L else shardSnapshots.values.filterNotNull().maxOfOrNull { it.content.clearEpoch } ?: 0L
        val epoch = maxOf(
            maxOf(base?.clearEpoch ?: 0L, snapshotEpoch),
            counted.values.flatten().maxOfOrNull(PageStrokeOperationRecord::clearEpoch) ?: 0L,
        )

        // Stroke ID -> (sequence of its newest record, shard); a snapshot counts as sequence 0.
        val newest = hashMapOf<Int, Pair<Long, Long>>()
        // Each shard's strokes in the order its reads give, which is the order they are drawn in.
        val shardStrokes = linkedMapOf<Long, Map<Int, Pair<Long, StrokeData>>>()
        var salvagedRecords = 0
        val images = linkedMapOf<Long, ReadOrPrevious<List<ImageObjectData>>>()
        val math = linkedMapOf<Long, ReadOrPrevious<List<MathWidget>>>()
        shardIds.forEach { pageId ->
            val directory = shardDir(noteId, branchId, pageId, generation)
            val snapshot = shardSnapshots.getValue(pageId)
            val shard = linkedMapOf<Int, Pair<Long, StrokeData>>()
            if (snapshot != null && snapshot.content.clearEpoch == epoch) {
                snapshot.content.strokes
                    // The compaction that replaced the `.prev` may have folded in an erase.
                    .filter { !snapshot.fromPrevious || stored == null || it.id in base!!.strokePageIndex }
                    .forEach { shard[it.id] = 0L to it }
            }
            counted.getValue(pageId).filter { it.clearEpoch == epoch }.forEach { record ->
                if (commits[record.transactionSequence] == null) salvagedRecords += 1
                when (record.operation.type) {
                    OpType.ADD -> record.operation.stroke?.let { shard[it.id] = record.transactionSequence to it }
                    // A removal only says that the stroke left this shard. The sequence of the add that
                    // put it in another one is gone once that shard is folded, so the two cannot be compared.
                    OpType.REMOVE_MANY -> record.operation.targetIds.forEach(shard::remove)
                    OpType.CLEAR -> shard.clear()
                }
            }
            shardStrokes[pageId] = shard
            shard.forEach { (id, change) ->
                val (sequence, _) = change
                val known = newest[id]
                if (known == null || sequence > known.first || (sequence == known.first && base?.strokePageIndex?.get(id) == pageId)) {
                    newest[id] = sequence to pageId
                }
            }
            if (pageId != GLOBAL_PAGE_ID) {
                readWithPrevious(File(directory, "objects.bin"), losses, ::readImagesFile)
                    .also { if (it == null || it.fromPrevious) contentMayBeMissing = true }
                    ?.let { read ->
                        // Asset cleanup does not count a `.prev` as a reference: without its file, the image was deleted since.
                        images[pageId] = if (!read.fromPrevious) read
                        else ReadOrPrevious(read.content.filterNot { isAssetFileMissing(fileStore, noteId, it.sourcePath, "images") }, fromPrevious = true)
                    }
                readWithPrevious(File(directory, "math.bin"), losses, ::readMathFile)
                    .also { if (it == null || it.fromPrevious) contentMayBeMissing = true }
                    ?.let { math[pageId] = it }
            }
        }
        val strokes = shardStrokes.flatMap { (pageId, shard) ->
            val kept = shard.values.map { it.second }.filter { newest.getValue(it.id).second == pageId }
            val page = pages.firstOrNull { it.pageId == pageId }
            when {
                pageId == GLOBAL_PAGE_ID -> kept
                page != null -> kept.map { it.copy(pageId = page.pageId, pageIndex = page.pageIndex) }
                else -> emptyList()
            }
        }
        beforeReplacing()
        publishGeneration(
            noteId, branchId, pages, strokes,
            images.values.withoutMovedItems(ImageObjectData::id), math.values.withoutMovedItems(MathWidget::id),
            pendingOperationCount = base?.pendingOperationCount ?: 0,
            previous = stored?.let { base },
            unreadablePrevious = stored == null,
        )
        Log.w(TAG, "repaired page store from its own files noteId=$noteId branchId=$branchId pages=${pages.size} salvaged=$salvagedRecords losses=$losses")
        return PageStoreRepair(losses, salvagedRecords, contentMayBeMissing)
    }

    /**
     * Copies what [repairFromOwnFiles] reads into a new quarantine entry: the manifest and its
     * `.prev`, the commit log, transaction files of the older format, and every file of every shard
     * directory, with their path in the branch as name. To be done before the repair, which replaces them.
     *
     * [earlier] is the copy made for an attempt that failed: it serves again when no file has changed
     * since; otherwise the new one replaces it, so that repeated attempts do not fill the disk.
     */
    fun quarantineForRepair(noteId: Long, branchId: String, reason: String, earlier: RepairQuarantine? = null): RepairQuarantine {
        val quarantine = checkNotNull(quarantine) { "A repair needs a quarantine" }
        val branchDir = fileStore.branchDir(noteId, branchId)
        val manifestFile = fileStore.branchPageManifestFile(noteId, branchId)
        val shardFiles = (fileStore.branchPageShardsDir(noteId, branchId).listFiles().orEmpty().toList() + fileStore.branchGlobalShardDir(noteId, branchId))
            .flatMap { it.walkTopDown().filter(File::isFile).toList() }
        val files = listOf(manifestFile, previousFile(manifestFile), fileStore.branchPageCommitLogFile(noteId, branchId)).filter(File::isFile) +
            fileStore.branchPageTransactionsDir(noteId, branchId).listFiles().orEmpty().filter(File::isFile) + shardFiles
        val state = files.associate { it.path to (it.length() to it.lastModified()) }
        if (earlier != null && earlier.state == state && earlier.entry.isDirectory) return earlier
        val entry = quarantine.newEntry(noteId, "page-store-repair", "branch=$branchId $reason")
        try {
            files.forEach { file -> quarantine.copyFile(entry, file, file.relativeTo(branchDir).path.replace(File.separatorChar, '_')) }
        } catch (failure: Throwable) {
            // Out of space, a part copy would only take more of it at every attempt.
            entry.deleteRecursively()
            throw failure
        }
        earlier?.entry?.deleteRecursively()
        return RepairQuarantine(entry, state)
    }

    /** A copy [quarantineForRepair] made, with the length and modification time of each file it copied. */
    class RepairQuarantine internal constructor(internal val entry: File, internal val state: Map<String, Pair<Long, Long>>)

    /**
     * True when `commit.log` no longer names commits that happened: it is damaged before its end,
     * or a shard-log record above [compactedThrough] has a sequence it does not name other than
     * [nextSequence]. Sequences are handed out one by one, and an attempt that dies before its commit
     * leaves [nextSequence] to the next one, so a record of any other unnamed sequence had a commit
     * that is gone. A record under [nextSequence] itself is taken for such an attempt: the loss of the
     * last commit alone is not detected. With [compactedThrough] unknown, records may be leftovers
     * of a compaction and nothing is concluded.
     */
    private fun commitsLost(
        damaged: Boolean,
        commits: Set<Long>,
        compactedThrough: Long,
        nextSequence: Long,
        recordSequences: List<Long>,
    ): Boolean {
        if (damaged) return true
        if (compactedThrough == PageStoreManifestSnapshot.UNKNOWN_SEQUENCE) return false
        return recordSequences.any { it > compactedThrough && it !in commits && it != nextSequence }
    }

    /**
     * Throws when the shard logs together show that `commit.log` lost commits ([commitsLost]). To be
     * called before anything takes the next sequence or empties or deletes a log, as all of them would
     * destroy records a repair can still take. Reads every shard log once for each commit log that this store did not
     * write itself. A damaged shard log shows nothing here and fails its page alone.
     */
    private fun requireNoCommitsLost(noteId: Long, branchId: String, manifest: PageStoreManifestSnapshot) {
        val state = commitLogState(noteId, branchId)
        if (state.checkedForLostCommits) return
        if (manifest.compactedThroughSequence != PageStoreManifestSnapshot.UNKNOWN_SEQUENCE) {
            // Unwritten pages too: the commit that made one written may be among the lost.
            val sequences = (manifest.pages.map(PageContentData::pageId) + GLOBAL_PAGE_ID).flatMap { pageId ->
                val file = operationFile(noteId, branchId, manifest.storageGeneration, pageId)
                if (file.length() == 0L) return@flatMap emptyList()
                try {
                    operationHeaderLog.read(file, state.committedEnds(pageId)).records.map(PageStrokeOperationHeader::transactionSequence)
                } catch (damaged: StorageCorruptionException) {
                    Log.w(TAG, "not checked for lost commits: ${damaged.message}")
                    emptyList()
                }
            }
            if (commitsLost(false, state.nonces.keys, manifest.compactedThroughSequence, manifest.nextTransactionSequence, sequences)) {
                throw StorageCorruptionException(
                    fileStore.branchPageCommitLogFile(noteId, branchId),
                    "Commit log lacks commits of shard records noteId=$noteId branchId=$branchId",
                )
            }
        }
        state.checkedForLostCommits = true
    }

    /** [read] of [file], else of its `.prev` (noted in [losses]), else null (noted too). */
    private fun <T> readWithPrevious(file: File, losses: MutableList<String>, read: (File) -> T): ReadOrPrevious<T>? {
        try {
            return ReadOrPrevious(read(file), fromPrevious = false)
        } catch (undamaged: UnreadableUndamagedFileException) {
            throw undamaged
        } catch (damage: IOException) {
            val previous = previousFile(file)
            if (previous.isFile) {
                try {
                    return ReadOrPrevious(read(previous), fromPrevious = true).also { losses += "${file.parentFile?.parentFile?.name}/${file.name} from ${previous.name}" }
                } catch (undamaged: UnreadableUndamagedFileException) {
                    throw undamaged
                } catch (_: IOException) {
                }
            }
            losses += "${file.parentFile?.parentFile?.name}/${file.name} lost: ${damage.message}"
            return null
        }
    }

    private class ReadOrPrevious<T>(val content: T, val fromPrevious: Boolean)

    /**
     * The items of every page. A page read from its `.prev` can still hold one that has moved to another
     * page since, which then is in that page's current file: it stays only there.
     */
    private fun <T> Collection<ReadOrPrevious<List<T>>>.withoutMovedItems(id: (T) -> Long): List<T> {
        val current = filterNot { it.fromPrevious }.flatMapTo(hashSetOf()) { it.content.map(id) }
        return flatMap { page -> if (page.fromPrevious) page.content.filter { id(it) !in current } else page.content }
    }

    /** [damagedSequences]: transactions that cannot say whether they were committed. */
    private class SalvagedTransactions(val committed: List<PageStoreTransaction>, val damagedSequences: Set<Long>)

    /** The transaction files a branch of the older format still has, the damaged ones by their names. */
    private fun salvageTransactionFiles(noteId: Long, branchId: String, losses: MutableList<String>): SalvagedTransactions {
        val damaged = mutableSetOf<Long>()
        val readable = fileStore.branchPageTransactionsDir(noteId, branchId).listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".bin") }
            .mapNotNull { file ->
                try {
                    readTransaction(file)
                } catch (undamaged: UnreadableUndamagedFileException) {
                    throw undamaged
                } catch (failure: IOException) {
                    losses += "transaction file ${file.name} damaged; its records taken"
                    file.name.removeSuffix(".bin").toLongOrNull()?.let(damaged::add)
                    null
                }
            }
        return SalvagedTransactions(readable.filter(PageStoreTransaction::committed).sortedBy(PageStoreTransaction::sequence), damaged)
    }

    /** `manifest.bin.prev` when it belongs to this branch and its generation is still on disk. */
    private fun readPreviousManifest(noteId: Long, branchId: String): PageStoreManifestSnapshot? {
        val file = previousFile(fileStore.branchPageManifestFile(noteId, branchId))
        if (!file.isFile) return null
        val manifest = when (val result = snapshots.read(file, PageStoreManifestSnapshot.serializer(), PageStoreManifestSnapshot::version, READABLE_MANIFEST_VERSIONS)) {
            is SnapshotReadResult.Present -> result.value
            SnapshotReadResult.Missing -> return null
            is SnapshotReadResult.UnsupportedVersion -> throw UnreadableUndamagedFileException(file, "Unsupported page manifest version=${result.version} ${file.path}")
            is SnapshotReadResult.Unreadable -> if (result.cause.saysNothingOfTheFile()) throw unreadable(file, "Unreadable page manifest ${file.path}", result.cause) else return null
        }
        val generationPresent = fileStore.branchGlobalShardDir(noteId, branchId).resolve("g${manifest.storageGeneration}").isDirectory
        return manifest.takeIf { it.branchId == branchId && it.version == MANIFEST_VERSION && generationPresent }
    }

    /**
     * Page directories of pages no longer in the page list: a page delete whose directory removal
     * failed or was cut short. Deleted pages are not quarantined (the legacy files do not keep
     * them either); only dropped log tails (`strokes.ops.dropped-*`) in them are rescued. A failure is retried next time.
     */
    private fun deleteOrphanPageDirectories(noteId: Long, branchId: String, manifest: PageStoreManifestSnapshot) {
        val pageIds = manifest.pages.mapTo(hashSetOf(), PageContentData::pageId)
        fileStore.branchPageShardsDir(noteId, branchId).listFiles().orEmpty()
            .filter { it.isDirectory && it.name.toLongOrNull()?.let { id -> id !in pageIds } == true }
            .forEach { pageDir -> deletePageDirectory(noteId, pageDir) }
    }

    private fun deletePageDirectory(noteId: Long, pageDir: File) {
        try {
            pageDir.listFiles().orEmpty().filter(File::isDirectory).forEach { rescueDroppedTails(noteId, it) }
            deleteTree(pageDir)
        } catch (failure: IOException) {
            Log.e(TAG, "kept page directory ${pageDir.path}", failure)
        }
    }

    fun delete(noteId: Long, branchId: String) {
        val manifestFile = fileStore.branchPageManifestFile(noteId, branchId)
        if (manifestFile.exists()) {
            StorageWriteProbe.bracket(StorageWriteKind.DELETE_FILE, manifestFile) { manifestFile.delete() }
        }
        deleteTree(fileStore.branchPageShardsDir(noteId, branchId))
        deleteTree(fileStore.branchGlobalShardDir(noteId, branchId))
        deleteTree(fileStore.branchPageTransactionsDir(noteId, branchId))
        val commitLogFile = fileStore.branchPageCommitLogFile(noteId, branchId)
        if (commitLogFile.exists()) {
            StorageWriteProbe.bracket(StorageWriteKind.DELETE_FILE, commitLogFile) { commitLogFile.delete() }
        }
        commitLogs.remove(commitLogFile.absolutePath)
    }

    private fun verifyGeneration(
        noteId: Long,
        branchId: String,
        manifest: PageStoreManifestSnapshot,
        expectedStrokes: List<StrokeData>,
        expectedImages: List<ImageObjectData>,
        expectedMath: List<MathWidget>,
    ) {
        val actualStrokes = mutableListOf<StrokeData>()
        val actualImages = mutableListOf<ImageObjectData>()
        val actualMath = mutableListOf<MathWidget>()
        manifest.pages.filter { it.pageId !in manifest.unwrittenPageIds }.forEach { page ->
            val dir = pageGenerationDir(noteId, branchId, page.pageId, manifest.storageGeneration)
            actualStrokes += readStrokeSnapshot(dir).strokes
            actualImages += readImages(dir)
            actualMath += readMath(dir)
        }
        actualStrokes += readStrokeSnapshot(globalGenerationDir(noteId, branchId, manifest.storageGeneration)).strokes
        if (actualStrokes.sortedBy(StrokeData::id) != expectedStrokes.sortedBy(StrokeData::id) ||
            actualImages.sortedBy(ImageObjectData::id) != expectedImages.filter { image -> manifest.pages.any { it.pageId == image.pageId } }.sortedBy(ImageObjectData::id) ||
            actualMath.map(MathWidget::toSnapshot).sortedBy { it.id } != expectedMath.filter { widget -> manifest.pages.any { it.pageId == widget.notePageId } }.map(MathWidget::toSnapshot).sortedBy { it.id }
        ) {
            throw IOException("Page-store migration verification failed noteId=$noteId branchId=$branchId")
        }
    }

    private fun readMergedStrokeData(
        noteId: Long,
        branchId: String,
        pageId: Long,
        manifest: PageStoreManifestSnapshot,
    ): List<StrokeData> {
        val directory = shardDir(noteId, branchId, pageId, manifest.storageGeneration)
        val snapshot = readStrokeSnapshot(directory)
        val map = linkedMapOf<Int, StrokeData>()
        if (snapshot.clearEpoch == manifest.clearEpoch) snapshot.strokes.forEach { map[it.id] = it }
        // Checked against the commit log as it is on disk now: a changed or missing log is read
        // again, a damaged one throws.
        val commits = commitLogState(noteId, branchId)
        val committed = commits.nonces
        val records = readRecords(File(directory, "strokes.ops"), commits.committedEnds(pageId))
        if (commitsLost(false, committed.keys, manifest.compactedThroughSequence, manifest.nextTransactionSequence, records.map(PageStrokeOperationRecord::transactionSequence))) {
            throw StorageCorruptionException(
                fileStore.branchPageCommitLogFile(noteId, branchId),
                "Commit log lacks commits of records in ${directory.path}",
            )
        }
        records.forEach { record ->
            if (record.clearEpoch != manifest.clearEpoch ||
                committed[record.transactionSequence] != record.transactionNonce) return@forEach
            when (record.operation.type) {
                OpType.ADD -> record.operation.stroke?.let { map[it.id] = it }
                OpType.REMOVE_MANY -> record.operation.targetIds.forEach(map::remove)
                OpType.CLEAR -> map.clear()
            }
        }
        return map.values.toList()
    }

    /**
     * The stroke with its page resolved as the legacy append resolves it (a positive page ID, else
     * the page at its index) and as a rebuild keeps it; null when a rebuild would drop it. Stored
     * resolved, a record stays on its page when page indexes change without a rebuild.
     */
    private fun withResolvedPage(manifest: PageStoreManifestSnapshot, stroke: StrokeData): StrokeData? {
        val page = if (stroke.pageId > 0L) manifest.pages.firstOrNull { it.pageId == stroke.pageId }
        else manifest.pages.getOrNull(stroke.pageIndex)
        return page?.let { stroke.copy(pageId = it.pageId, pageIndex = it.pageIndex) }
    }

    private fun routedRemove(sequence: Long, nonce: Long, epoch: Long, pageId: Long, ids: List<Int>) =
        RoutedPageOperation(
            pageId,
            PageStrokeOperationRecord(
                transactionSequence = sequence,
                clearEpoch = epoch,
                operation = NoteOperation(OpType.REMOVE_MANY, targetIds = ids),
                transactionNonce = nonce,
            ),
        )

    private fun newTransactionNonce(): Long {
        while (true) Random.nextLong().takeIf { it != 0L }?.let { return it }
    }

    private fun applyTransaction(manifest: PageStoreManifestSnapshot, commit: PageStoreCommit): PageStoreManifestSnapshot =
        applyTransactions(manifest, listOf(commit))

    /** Applies [commits] in order, with one copy of the index: thousands can be waiting between compactions. */
    private fun applyTransactions(manifest: PageStoreManifestSnapshot, commits: List<PageStoreCommit>): PageStoreManifestSnapshot {
        if (commits.isEmpty()) return manifest
        val index = manifest.strokePageIndex.toMutableMap()
        val unwritten = manifest.unwrittenPageIds.toMutableSet()
        var clearEpoch = manifest.clearEpoch
        commits.forEach { commit ->
            if (commit.resultingClearEpoch != clearEpoch) {
                index.clear()
                clearEpoch = commit.resultingClearEpoch
            }
            commit.indexUpdates.forEach { update ->
                if (update.pageId == null) index.remove(update.strokeId) else index[update.strokeId] = update.pageId
            }
            // The transaction's pages were materialized before it was logged.
            unwritten -= commit.pageIds.toSet()
        }
        val lastSequence = commits.maxOf(PageStoreCommit::sequence)
        // Each commit is a content change of its own, whether or not a manifest was written for it.
        val revision = manifest.revision + commits.size
        return manifest.copy(
            revision = revision,
            contentRevision = revision,
            clearEpoch = clearEpoch,
            strokePageIndex = index,
            unwrittenPageIds = unwritten,
            pendingOperationCount = manifest.pendingOperationCount + commits.sumOf(PageStoreCommit::pendingOperationDelta),
            nextTransactionSequence = maxOf(manifest.nextTransactionSequence, lastSequence + 1L),
            lastAppliedTransactionSequence = maxOf(manifest.lastAppliedTransactionSequence, lastSequence),
        )
    }

    private fun PageStoreTransaction.toCommit() = PageStoreCommit(
        sequence = sequence,
        nonce = nonce,
        resultingClearEpoch = resultingClearEpoch,
        indexUpdates = indexUpdates,
        pendingOperationDelta = pendingOperationDelta,
        pageIds = records.map(RoutedPageOperation::pageId).distinct(),
    )

    private fun encodeCommit(commit: PageStoreCommit): ByteArray = proto.encodeToByteArray(PageStoreCommit.serializer(), commit)

    /** Commits a manifest that has applied those up to [sequence] lacks, in order. */
    private fun commitsAfter(noteId: Long, branchId: String, sequence: Long): List<PageStoreCommit> =
        commitLogState(noteId, branchId).commits.filter { it.sequence > sequence }.sortedBy(PageStoreCommit::sequence)

    /**
     * The commit log as it is on disk: read again whenever its length or mtime differs from the
     * last read or write through this store. Every append changes the length, so another writer,
     * a restore or a reset is noticed; a damaged log throws on that read.
     */
    private fun commitLogState(noteId: Long, branchId: String): CommitLogState {
        val file = fileStore.branchPageCommitLogFile(noteId, branchId)
        val length = file.length()
        val lastModified = file.lastModified()
        commitLogs[file.absolutePath]?.takeIf { it.length == length && it.lastModified == lastModified }?.let { return it }
        onFileRead?.invoke(file)
        val contents = if (file.isFile) commitLog.read(file) else null
        return CommitLogState(length, lastModified, contents?.records.orEmpty()).also { commitLogs[file.absolutePath] = it }
    }

    private fun appendCommits(noteId: Long, branchId: String, commits: List<PageStoreCommit>) {
        val file = fileStore.branchPageCommitLogFile(noteId, branchId)
        val before = commitLogState(noteId, branchId)
        try {
            commitLog.append(file, commits, droppedTailDirectory = droppedCommits(noteId, file))
        } catch (failure: Throwable) {
            commitLogs.remove(file.absolutePath)
            throw failure
        }
        // A torn tail the append cut held no commit this store read: reads stop before it.
        commitLogs[file.absolutePath] = CommitLogState(file.length(), file.lastModified(), before.commits + commits, before.checkedForLostCommits)
        // The append's fsync covered the whole file.
        syncedCommitLogLengths[file.absolutePath] = file.length()
    }

    private fun droppedCommits(noteId: Long, file: File): (() -> File)? {
        val quarantine = quarantine ?: return null
        return { quarantine.newEntry(noteId, "dropped-tail", "commit log ${file.path}") }
    }

    private fun resetCommitLog(noteId: Long, branchId: String) {
        val file = fileStore.branchPageCommitLogFile(noteId, branchId)
        if (!file.exists()) {
            commitLogs.remove(file.absolutePath)
            return
        }
        // The commits are already replaced, or were left by another build: failing to keep their torn
        // tail, which holds no strokes, must not fail the rebuild, compaction or conversion.
        try {
            commitLog.keepDroppedTail(file, droppedCommits(noteId, file))
        } catch (failure: IOException) {
            Log.e(TAG, "dropped the torn tail of ${file.path}: it could not be quarantined", failure)
        }
        commitLog.reset(file, sync = false)
        commitLogs[file.absolutePath] = CommitLogState(file.length(), file.lastModified(), emptyList(), checkedForLostCommits = true)
    }

    /**
     * Higher than any sequence a commit or transaction file on disk names, for a rebuild that has
     * no readable manifest watermark. An unreadable commit log names none it can show; a bound is the
     * stored manifest's next sequence plus the commits it may lack: sequences advance by one per
     * commit, and the log has fewer commits than bytes. Without a manifest the wall clock bounds them.
     */
    private fun highestCommittedSequenceOnDisk(noteId: Long, branchId: String): Long {
        val fromLog = try {
            commitLogState(noteId, branchId).highestSequence
        } catch (damaged: IOException) {
            Log.w(TAG, "commit log unreadable for a rebuild noteId=$noteId branchId=$branchId: ${damaged.message}")
            val stored = try {
                readManifestWithoutRecovery(noteId, branchId)
            } catch (_: IOException) {
                null
            }
            stored?.let { it.nextTransactionSequence + fileStore.branchPageCommitLogFile(noteId, branchId).length() }
                ?: maxOf(unknownRevisionFloor(), 1L)
        }
        return maxOf(fromLog, highestTransactionSequenceOnDisk(noteId, branchId))
    }

    /**
     * Transaction files in [directory] whose sequence is above [after] (and those with other names,
     * which are read rather than ignored).
     */
    private fun readTransactionFiles(directory: File, after: Long = Long.MIN_VALUE): List<PageStoreTransaction> =
        directory.listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".bin") }
            .filter { file -> file.name.removeSuffix(".bin").toLongOrNull()?.let { it > after } ?: true }
            .mapNotNull { readTransaction(it) }
            .filter { it.sequence > after }

    /**
     * Before nonces and directory fsyncs, a committed transaction's records could be missing from
     * a page log; its own copy fills them in. Only conversion still has such a copy.
     */
    private fun repairTransactionLogs(
        noteId: Long,
        branchId: String,
        generation: Long,
        transaction: PageStoreTransaction,
    ) {
        transaction.records.groupBy(RoutedPageOperation::pageId).forEach { (pageId, routed) ->
            val file = operationFile(noteId, branchId, generation, pageId)
            // Records of a dead attempt can share the sequence; only this attempt's nonce counts.
            val present = readRecords(file).any {
                it.transactionSequence == transaction.sequence && it.transactionNonce == transaction.nonce
            }
            if (!present) appendRecords(noteId, file, routed.map(RoutedPageOperation::record))
        }
    }

    private fun readTransaction(file: File): PageStoreTransaction? {
        onFileRead?.invoke(file)
        return when (val result = snapshots.read(file, PageStoreTransaction.serializer(), PageStoreTransaction::version, setOf(1))) {
            is SnapshotReadResult.Present -> result.value
            SnapshotReadResult.Missing -> null
            is SnapshotReadResult.UnsupportedVersion -> throw UnreadableUndamagedFileException(file, "Unsupported page transaction ${result.version} ${file.path}")
            is SnapshotReadResult.Unreadable -> throw unreadable(file, "Unreadable page transaction ${file.path}", result.cause)
        }
    }

    /**
     * The manifest of [targetBranchId], whose other files were just copied from [sourceBranchId] as
     * they are: the source's manifest as stored, naming the target. Its commits are not applied, so
     * the copied commit log applies to it as it does to the source's, and a manifest of the older
     * format stays one, to be converted on open. Durable when it returns.
     */
    fun writeCopiedManifest(noteId: Long, sourceBranchId: String, targetBranchId: String) {
        val stored = readManifestWithoutRecovery(noteId, sourceBranchId)
        val file = fileStore.branchPageManifestFile(noteId, targetBranchId)
        snapshots.write(file, PageStoreManifestSnapshot.serializer(), stored.copy(branchId = targetBranchId))
        revisionsSeen.merge(file.absolutePath, stored.revision, ::maxOf)
        syncManifest(noteId, targetBranchId)
        keepPreviousByCopy(file)
    }

    private fun readManifestWithoutRecovery(noteId: Long, branchId: String): PageStoreManifestSnapshot {
        val file = fileStore.branchPageManifestFile(noteId, branchId)
        onFileRead?.invoke(file)
        return when (val result = snapshots.read(file, PageStoreManifestSnapshot.serializer(), PageStoreManifestSnapshot::version, READABLE_MANIFEST_VERSIONS)) {
            is SnapshotReadResult.Present -> result.value.also {
                if (it.branchId != branchId) throw StorageCorruptionException(file, "Page manifest branch mismatch ${file.path}")
                revisionsSeen.merge(file.absolutePath, it.revision, ::maxOf)
            }
            SnapshotReadResult.Missing -> throw IOException("Missing page manifest noteId=$noteId branchId=$branchId")
            is SnapshotReadResult.UnsupportedVersion -> throw UnreadableUndamagedFileException(file, "Unsupported page manifest version=${result.version} ${file.path}")
            is SnapshotReadResult.Unreadable -> throw unreadable(file, "Unreadable page manifest noteId=$noteId branchId=$branchId", result.cause)
        }
    }

    private fun readManifestOrNull(noteId: Long, branchId: String): PageStoreManifestSnapshot? =
        if (isActive(noteId, branchId)) readManifest(noteId, branchId) else null

    /**
     * Keeps the manifest it replaces as `manifest.bin.prev`, the page list to fall back on when this
     * one is damaged. A manifest can apply commits that an earlier process appended to `commit.log`
     * without its fsync; that log is fsynced first, so that the manifest cannot outlive them.
     */
    private fun writeManifest(noteId: Long, branchId: String, manifest: PageStoreManifestSnapshot, keepPrevious: Boolean = true) {
        val file = fileStore.branchPageManifestFile(noteId, branchId)
        syncCommitLogOnce(noteId, branchId)
        if (keepPrevious) keepPreviousByCopy(file)
        snapshots.write(file, PageStoreManifestSnapshot.serializer(), manifest.copy(version = MANIFEST_VERSION))
        revisionsSeen.merge(file.absolutePath, manifest.revision, ::maxOf)
    }

    /**
     * fsyncs `commit.log` unless this process already did at its present length, or wrote all of it
     * (each append is fsynced). Another process's append is fsynced by that process; one that died
     * before its fsync left bytes that only reach the disk this way.
     */
    private fun syncCommitLogOnce(noteId: Long, branchId: String) {
        val file = fileStore.branchPageCommitLogFile(noteId, branchId)
        val length = file.length()
        if (length == 0L || syncedCommitLogLengths[file.absolutePath] == length) return
        StorageWriteProbe.bracket(StorageWriteKind.FILE_SYNC, file, fsyncs = 1) {
            java.io.RandomAccessFile(file, "rw").use { it.fd.sync() }
        }
        syncedCommitLogLengths[file.absolutePath] = length
    }

    /** Copies [file] to its `.prev`, replacing an older one. Not fsynced: a torn copy only fails to help. */
    private fun keepPreviousByCopy(file: File) {
        if (!file.isFile) return
        val previous = previousFile(file)
        StorageWriteProbe.bracket(StorageWriteKind.KEEP_PREVIOUS, previous, bytes = file.length()) {
            file.copyTo(previous, overwrite = true)
        }
    }

    /**
     * Renames [file] to its `.prev`, for a writer about to install a new one. Until it does, [file]
     * is missing; a reader then finds the new one staged, or sees damage and recovers from the `.prev`.
     */
    private fun keepPreviousByRename(file: File) {
        if (!file.isFile) return
        val previous = previousFile(file)
        StorageWriteProbe.bracket(StorageWriteKind.KEEP_PREVIOUS, previous, bytes = file.length()) {
            if (previous.exists() && !previous.delete()) throw IOException("Unable to replace ${previous.path}")
            if (!file.renameTo(previous)) throw IOException("Unable to keep ${file.path} as ${previous.name}")
        }
    }

    /**
     * [writeManifest] for a content change, durable when it returns. Stroke batches do not write the
     * manifest again: if a power cut took this one and kept later commits, their pages could be missing from
     * it or still unwritten.
     */
    private fun publishManifest(noteId: Long, branchId: String, manifest: PageStoreManifestSnapshot) {
        writeManifest(noteId, branchId, manifest)
        syncManifest(noteId, branchId)
    }

    private fun writeStrokeSnapshot(directory: File, clearEpoch: Long, strokes: List<StrokeData>) {
        installStrokeSnapshot(directory, clearEpoch, strokes)
        emptyStrokeLog(directory)
    }

    /** [keepPrevious]: compaction keeps the snapshot it replaces as `strokes.snapshot.prev`. */
    private fun installStrokeSnapshot(directory: File, clearEpoch: Long, strokes: List<StrokeData>, keepPrevious: Boolean = false) {
        directory.mkdirs()
        val file = File(directory, "strokes.snapshot")
        replacingKeepingPrevious(file, keepPrevious) {
            snapshots.write(file, PageStrokeSnapshot.serializer(), PageStrokeSnapshot(clearEpoch = clearEpoch, strokes = strokes))
        }
    }

    /**
     * Not fsynced on its own: replaying the old committed records over the snapshot that
     * already contains them gives the same strokes, and the next append's fsync covers it.
     */
    private fun emptyStrokeLog(directory: File) = operationLog.reset(File(directory, "strokes.ops"), sync = false)

    /** Makes the last manifest write durable. */
    private fun syncManifest(noteId: Long, branchId: String) =
        syncInstalledSnapshots(requireNotNull(fileStore.branchPageManifestFile(noteId, branchId).parentFile))

    private fun readStrokeSnapshot(directory: File): PageStrokeSnapshot = readStrokeSnapshotFile(File(directory, "strokes.snapshot"))

    private fun readStrokeSnapshotFile(file: File): PageStrokeSnapshot {
        onFileRead?.invoke(file)
        return when (val result = snapshots.read(file, PageStrokeSnapshot.serializer(), PageStrokeSnapshot::version, setOf(1))) {
            is SnapshotReadResult.Present -> result.value
            SnapshotReadResult.Missing -> throw StorageCorruptionException(file, "Missing page stroke snapshot ${file.path}")
            is SnapshotReadResult.UnsupportedVersion -> throw UnreadableUndamagedFileException(file, "Unsupported page stroke snapshot ${result.version} ${file.path}")
            is SnapshotReadResult.Unreadable -> throw unreadable(file, "Unreadable page stroke snapshot ${file.path}", result.cause)
        }
    }

    /**
     * A page's images are kept in ID order, the order the legacy list has within a page once its
     * page indexes are current (it sorts by index, then ID). The legacy list's own order within a
     * page depends on indexes left stale by page moves, and any legacy page operation that
     * reconciles it reorders it; a page-store order taken from it would then change on a rebuild.
     */
    /** [keepPrevious]: the file replaced is kept as `objects.bin.prev` (see [replacingKeepingPrevious]). */
    private fun writeImages(directory: File, images: List<ImageObjectData>, keepPrevious: Boolean = false) {
        directory.mkdirs()
        val file = File(directory, "objects.bin")
        replacingKeepingPrevious(file, keepPrevious) {
            snapshots.write(file, ImageObjectSnapshot.serializer(), ImageObjectSnapshot(objects = images.sortedBy(ImageObjectData::id)))
        }
    }

    /**
     * Runs [write], which replaces [file]; with [keepPrevious] the old file is first renamed to its
     * `.prev`, and renamed back if [write] fails, so a failed write leaves the file as it was.
     */
    private inline fun replacingKeepingPrevious(file: File, keepPrevious: Boolean, write: () -> Unit) {
        val kept = keepPrevious && file.isFile
        if (kept) keepPreviousByRename(file)
        try {
            write()
        } catch (failure: Throwable) {
            if (kept && !file.exists()) previousFile(file).renameTo(file)
            throw failure
        }
    }

    private fun readImages(directory: File): List<ImageObjectData> = readImagesFile(File(directory, "objects.bin"))

    private fun readImagesFile(file: File): List<ImageObjectData> {
        onFileRead?.invoke(file)
        return when (val result = snapshots.read(file, ImageObjectSnapshot.serializer(), ImageObjectSnapshot::version, setOf(2))) {
            is SnapshotReadResult.Present -> result.value.objects
            // Every published generation writes objects.bin for every page; reading a missing one
            // as "no images" would let the next write make the loss permanent.
            SnapshotReadResult.Missing -> throw StorageCorruptionException(file, "Missing page objects ${file.path}")
            is SnapshotReadResult.UnsupportedVersion -> throw UnreadableUndamagedFileException(file, "Unsupported page objects ${result.version} ${file.path}")
            is SnapshotReadResult.Unreadable -> throw unreadable(file, "Unreadable page objects ${file.path}", result.cause)
        }
    }

    private fun writeMath(directory: File, widgets: List<MathWidget>, keepPrevious: Boolean = false) {
        directory.mkdirs()
        val file = File(directory, "math.bin")
        replacingKeepingPrevious(file, keepPrevious) {
            snapshots.write(
                file,
                MathSnapshot.serializer(),
                widgets.map(MathWidget::toSnapshot).let { data -> MathSnapshot(version = requiredMathWidgetFileVersion(data), widgets = data) },
            )
        }
    }

    private fun readMath(directory: File): List<MathWidget> = readMathFile(File(directory, "math.bin"))

    private fun readMathFile(file: File): List<MathWidget> {
        onFileRead?.invoke(file)
        return when (val result = snapshots.read(file, MathSnapshot.serializer(), MathSnapshot::version, READABLE_MATH_SNAPSHOT_VERSIONS)) {
            is SnapshotReadResult.Present -> result.value.widgets.map { it.toMathWidget() }
            SnapshotReadResult.Missing -> throw StorageCorruptionException(file, "Missing page math ${file.path}")
            is SnapshotReadResult.UnsupportedVersion -> throw UnreadableUndamagedFileException(file, "Unsupported page math ${result.version} ${file.path}")
            is SnapshotReadResult.Unreadable -> throw unreadable(file, "Unreadable page math ${file.path}", result.cause)
        }
    }

    /**
     * Durable before the transaction that refers to them is marked committed. A corrupt log
     * refuses the batch; the caller repairs the store and tries again.
     */
    private fun appendRecords(
        noteId: Long,
        file: File,
        records: List<PageStrokeOperationRecord>,
        committed: OperationLog.CommittedEnds? = null,
    ): OperationLog.Appended {
        val quarantine = quarantine
        return operationLog.append(
            file,
            records,
            committed,
            droppedTailDirectory = quarantine?.let { { it.newEntry(noteId, "dropped-tail", "page log ${file.path}") } },
        )
    }

    private fun readRecords(file: File, committed: OperationLog.CommittedEnds? = null): List<PageStrokeOperationRecord> {
        onFileRead?.invoke(file)
        if (!file.isFile) return emptyList()
        return operationLog.read(file, committed).records
    }

    private fun pageGenerationDir(noteId: Long, branchId: String, pageId: Long, generation: Long): File =
        File(File(fileStore.branchPageShardsDir(noteId, branchId), pageId.toString()), "g$generation")

    private fun globalGenerationDir(noteId: Long, branchId: String, generation: Long): File =
        File(fileStore.branchGlobalShardDir(noteId, branchId), "g$generation")

    private fun operationFile(noteId: Long, branchId: String, generation: Long, pageId: Long): File =
        File(shardDir(noteId, branchId, pageId, generation), "strokes.ops")

    private fun shardDir(noteId: Long, branchId: String, pageId: Long, generation: Long): File =
        if (pageId == GLOBAL_PAGE_ID) globalGenerationDir(noteId, branchId, generation)
        else pageGenerationDir(noteId, branchId, pageId, generation)

    private fun syncGenerationDirectories(noteId: Long, branchId: String, pages: List<PageContentData>, generation: Long) {
        val shards = pages.map { pageGenerationDir(noteId, branchId, it.pageId, generation) } + globalGenerationDir(noteId, branchId, generation)
        // Children before parents; the branch directory follows with the manifest.
        (shards + shards.map { requireNotNull(it.parentFile) } + fileStore.branchPageShardsDir(noteId, branchId)).distinct()
            .forEach(::syncInstalledSnapshots)
    }

    /** Runs [write], which writes files of [generation]; if it cannot, none of them stay: they take space and are no use. */
    private inline fun deletingGenerationOnFailure(noteId: Long, branchId: String, generation: Long, write: () -> Unit) {
        try {
            write()
        } catch (failure: IOException) {
            generationDirs(noteId, branchId).filter { it.name == "g$generation" }.forEach(::deleteTree)
            throw failure
        }
    }

    private fun generationDirs(noteId: Long, branchId: String): List<File> =
        fileStore.branchPageShardsDir(noteId, branchId).listFiles().orEmpty().flatMap { it.listFiles().orEmpty().toList() } +
            fileStore.branchGlobalShardDir(noteId, branchId).listFiles().orEmpty()

    /**
     * For a repair without any manifest: the newest generation with a global shard, which
     * [publishGeneration] writes last. A newer one without it is what a write that never finished left.
     */
    private fun newestCompleteGeneration(noteId: Long, branchId: String): Long =
        fileStore.branchGlobalShardDir(noteId, branchId).listFiles().orEmpty()
            .filter { directory -> File(directory, "strokes.snapshot").let { it.isFile || previousFile(it).isFile } }
            .mapNotNull { it.name.removePrefix("g").toLongOrNull() }
            .maxOrNull() ?: highestGenerationOnDisk(noteId, branchId)

    /** True for failures to read that come from the process, not from the bytes of the file. */
    private fun Throwable.saysNothingOfTheFile(): Boolean = this is Error || this is java.io.FileNotFoundException

    private fun unreadable(file: File, message: String, cause: Throwable): StorageCorruptionException =
        if (cause.saysNothingOfTheFile()) UnreadableUndamagedFileException(file, message, cause) else StorageCorruptionException(file, message, cause)

    private fun cleanupOldGenerations(noteId: Long, branchId: String, retainedGeneration: Long) {
        generationDirs(noteId, branchId).filter { it.name != "g$retainedGeneration" }.forEach { directory ->
            // The new generation is already published: failing to keep the dropped log tails must not
            // fail the write that published it. Their directory stays for a later cleanup.
            try {
                rescueDroppedTails(noteId, directory)
            } catch (failure: IOException) {
                Log.e(TAG, "kept old generation ${directory.path}: its dropped tails could not be quarantined", failure)
                return@forEach
            }
            deleteTree(directory)
        }
    }

    /** Copies the `strokes.ops.dropped-*` files out of a generation about to be deleted. */
    private fun rescueDroppedTails(noteId: Long, directory: File) {
        val quarantine = quarantine ?: return
        val dropped = directory.listFiles().orEmpty().filter { it.isFile && ".dropped-" in it.name }
        if (dropped.isEmpty()) return
        val entry = quarantine.newEntry(noteId, "dropped-tail", "from old generation ${directory.path}")
        dropped.forEach { quarantine.copyFile(entry, it, "${directory.parentFile?.name}-${directory.name}-${it.name}") }
    }

    private fun highestGenerationOnDisk(noteId: Long, branchId: String): Long {
        fun generationOf(directory: File): Long = directory.name.removePrefix("g").toLongOrNull()
            ?.takeIf { directory.name.startsWith("g") } ?: 0L
        return generationDirs(noteId, branchId).maxOfOrNull(::generationOf) ?: 0L
    }

    private fun highestTransactionSequenceOnDisk(noteId: Long, branchId: String): Long =
        fileStore.branchPageTransactionsDir(noteId, branchId).listFiles().orEmpty()
            .mapNotNull { it.name.substringBefore('.').toLongOrNull() }
            .maxOrNull() ?: 0L

    private fun deleteTree(directory: File) {
        if (!directory.exists()) return
        StorageWriteProbe.bracket(StorageWriteKind.DELETE_TREE, directory) { directory.deleteRecursively() }
    }
}
