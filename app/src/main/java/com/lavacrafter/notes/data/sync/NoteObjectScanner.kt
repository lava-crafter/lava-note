// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalSerializationApi::class)

package com.lavacrafter.notes.data.sync

import android.util.Log
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.MathSourceSnapshotStore
import com.lavacrafter.notes.data.NoteBranchMeta
import com.lavacrafter.notes.data.NoteBranchStore
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteQuarantine
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.PageProbe
import com.lavacrafter.notes.data.PageStoreReadPage
import com.lavacrafter.notes.data.PageStoreScanState
import com.lavacrafter.notes.data.SharedNoteContentStore
import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.note.NoteObjectCodec
import com.lavacrafter.notes.sync.note.NoteObjectKey
import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf

/** The note's lock as the scanner uses it. */
internal interface NoteReadLock {
    suspend fun <T> read(noteId: Long, block: suspend () -> T): T

    /** Changes with every write to the note, once the write has released the lock. */
    fun writeGeneration(noteId: Long): Long
}

/**
 * The content objects of some notes with their hashes, for
 * `SyncIndex.scan(scan.objects, scan::covers)`.
 */
internal class NoteObjectScan private constructor(
    val objects: Map<ObjectKey, Pair<ContentHash, Long>>,
    /** Notes whose branches are known. */
    private val notes: Set<String>,
    /** A key stands for itself; a page list's also for the pages of its branch. */
    private val unknown: Map<ObjectKey, String>,
    /** Notes written while they were scanned: some of their objects may be older than others. Scan them again. */
    val changedMeanwhile: Set<String>,
    /** Why something in the scanned notes is not covered. */
    val problems: List<String>,
) {
    val complete: Boolean get() = problems.isEmpty() && changedMeanwhile.isEmpty()

    /**
     * Whether an object under [key] that [objects] lacks does not exist. False for other notes and
     * types, for whatever could not be read, and for a note written meanwhile, where it may be new.
     */
    fun covers(key: ObjectKey): Boolean {
        val parsed = NoteObjectKey.parse(key) ?: return false
        if (parsed.noteUuid !in notes || key in unknown) return false
        if (parsed.noteUuid in changedMeanwhile) return key in objects
        return parsed !is NoteObjectKey.Page || !unknown.containsKey(NoteObjectKey.PageList(parsed.noteUuid, parsed.branchId).toObjectKey())
    }

    class Builder(private val noteUuid: String) {
        private val objects = LinkedHashMap<ObjectKey, Pair<ContentHash, Long>>()
        private val unknown = LinkedHashMap<ObjectKey, String>()

        fun add(key: NoteObjectKey, hash: ContentHash, size: Long) {
            objects[key.toObjectKey()] = hash to size
        }

        fun unknown(key: NoteObjectKey, why: String) {
            unknown[key.toObjectKey()] = "$key: $why"
        }

        fun build(changedMeanwhile: Boolean) = NoteObjectScan(
            objects, setOf(noteUuid), unknown, if (changedMeanwhile) setOf(noteUuid) else emptySet(), unknown.values.toList(),
        )
    }

    companion object {
        /** Nothing about the note is known, not even its branches. */
        fun unreadable(noteUuid: String, why: String) = NoteObjectScan(emptyMap(), emptySet(), emptyMap(), emptySet(), listOf("note $noteUuid: $why"))

        fun of(scans: List<NoteObjectScan>) = NoteObjectScan(
            objects = LinkedHashMap<ObjectKey, Pair<ContentHash, Long>>().apply { scans.forEach { putAll(it.objects) } },
            notes = scans.flatMapTo(hashSetOf()) { it.notes },
            unknown = LinkedHashMap<ObjectKey, String>().apply { scans.forEach { putAll(it.unknown) } },
            changedMeanwhile = scans.flatMapTo(hashSetOf()) { it.changedMeanwhile },
            problems = scans.flatMap { it.problems },
        )
    }
}

/**
 * Finds a note's content objects and their hashes (docs/sync-objects.md, "Finding changes"). It
 * writes nothing but its cache and repairs nothing: what cannot be read is reported as unknown. One
 * scan runs at a time. It reads only what is saved; strokes still waiting to be saved come with the
 * next scan.
 */
internal class NoteObjectScanner(
    private val fileStore: NoteContentFileStore,
    private val branchStore: NoteBranchStore,
    private val pageMetadataStore: PageMetadataStore,
    private val pageStore: BranchPageStore,
    private val cache: PageHashCache,
    private val lock: NoteReadLock,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Scanned(val noteUuid: String, val generation: Long, val scan: NoteObjectScan)

    private val oneAtATime = Mutex()

    /** Complete scans of this process, by note ID; they hold until the note is written. */
    private val scanned = HashMap<Long, Scanned>()

    /** Without a way to set a source aside, one that cannot be read fails the read and stays. */
    private val mathSource = MathSourceSnapshotStore(ProtoBuf)
    private val quarantine = NoteQuarantine(fileStore)

    /** Runs on the caller's dispatcher and reads files there. Can be cancelled between pages. */
    suspend fun scan(noteId: Long, noteUuid: String): NoteObjectScan = oneAtATime.withLock {
        scanned[noteId]?.takeIf { it.noteUuid == noteUuid && it.generation == lock.writeGeneration(noteId) }?.let { return@withLock it.scan }
        scanned.remove(noteId)

        val before = cache.read(noteUuid)
        val head = lock.read(noteId) { readHead(noteId, before) }
        val branches = head.branches.getOrElse { return@withLock NoteObjectScan.unreadable(noteUuid, it.describe()) }
        val result = NoteObjectScan.Builder(noteUuid)
        result.addEncoded(NoteObjectKey.Meta(noteUuid), head.meta)
        result.addEncoded(NoteObjectKey.Math(noteUuid), head.math)

        val hashes = branches.mapNotNull { branch ->
            scanBranch(noteId, noteUuid, branch.branchId, before.branches.firstOrNull { it.branchId == branch.branchId }, result)
        }
        val after = PageHashes(PageHashes.RULES, hashes, head.replacedMath)
        if (after != before) cache.write(noteUuid, after)

        val scan = result.build(changedMeanwhile = lock.writeGeneration(noteId) != head.generation)
        scan.problems.forEach { Log.w(TAG, "scan noteId=$noteId left out $it") }
        if (scan.complete) scanned[noteId] = Scanned(noteUuid, head.generation, scan)
        scan
    }

    /** The bytes of one object as it is now; null when it does not exist. Throws when it cannot be read. */
    suspend fun read(noteId: Long, key: NoteObjectKey): ByteArray? = lock.read(noteId) {
        when (key) {
            is NoteObjectKey.Meta -> readMeta(noteId, readBranches(noteId))
            is NoteObjectKey.Math -> readMath(noteId, cache.read(key.noteUuid).replacedMath)
            is NoteObjectKey.PageList -> readState(noteId, key.branchId)?.let { encodePageList(it) }
            is NoteObjectKey.Page -> readState(noteId, key.branchId)
                ?.takeIf { state -> state.manifest.pages.any { it.pageId == key.pageId } }
                ?.let { state -> encodePage(pageStore.readPageForScan(noteId, key.branchId, state, key.pageId)) }
        }
    }?.invoke()

    /** Forgets everything about notes not in [noteUuids], which must be all notes there are. */
    suspend fun retainOnly(noteUuids: Set<String>) = oneAtATime.withLock {
        scanned.values.removeAll { it.noteUuid !in noteUuids }
        cache.retainOnly(noteUuids)
    }

    private class Head(
        val generation: Long,
        val branches: Result<List<NoteBranchMeta>>,
        val meta: Result<() -> ByteArray>,
        /** Null: the note has no math workspace of its own. */
        val math: Result<(() -> ByteArray)?>,
        val replacedMath: Set<String>,
    )

    private suspend fun readHead(noteId: Long, before: PageHashes): Head {
        val generation = lock.writeGeneration(noteId)
        val branches = reading { readBranches(noteId) }
        val math = reading { readMath(noteId, before.replacedMath) }
        return Head(
            generation,
            branches,
            meta = reading { readMeta(noteId, branches.getOrThrow()) },
            math = math,
            replacedMath = if (math.getOrNull() == null) before.replacedMath else mathSetAside(noteId),
        )
    }

    /** Throws for a registry that is missing or that opening the note would first put in order. */
    private suspend fun readBranches(noteId: Long): List<NoteBranchMeta> =
        branchStore.readBranchesWithoutWrite(noteId) ?: throw IOException("branch registry missing, unreadable or not in order")

    private fun readMeta(noteId: Long, branches: List<NoteBranchMeta>): () -> ByteArray {
        val meta = noteMetaObject(pageMetadataStore.readDefaults(noteId), branches)
        return { NoteObjectCodec.encode(meta) }
    }

    private fun mathSetAside(noteId: Long): Set<String> = quarantine.entries(noteId, SharedNoteContentStore.UNREADABLE_MATH_SOURCE)

    /** [replaced]: the workspaces set aside that a new one has followed. */
    private fun readMath(noteId: Long, replaced: Set<String>): (() -> ByteArray)? {
        val math = noteMathObject(mathSource.read(fileStore.mathSnapshotFile(noteId)))
        if (math != null) return { NoteObjectCodec.encode(math) }
        // Opening a note moves a damaged workspace out of the way; the user did not delete it.
        if (!replaced.containsAll(mathSetAside(noteId))) throw IOException("math workspace was unreadable and set aside")
        return null
    }

    private suspend fun readState(noteId: Long, branchId: String): PageStoreScanState? =
        if (readBranches(noteId).none { it.branchId == branchId }) null else pageStore.readScanState(noteId, branchId, clock())

    private fun encodePageList(state: PageStoreScanState): () -> ByteArray = { NoteObjectCodec.encode(state.manifest.pages.toPageListObject()) }

    private fun encodePage(page: PageStoreReadPage): () -> ByteArray = { NoteObjectCodec.encode(page.toPageObject()) }

    /** One page as a batch took it from the store: its cached hash, or what to encode. */
    private class Taken(val page: PageContentData, val probe: PageProbe, val meta: String, val cached: PageHashEntry?, val read: PageStoreReadPage?)

    /**
     * Adds the branch's page list and pages to [result] and returns what to cache. The pages are read
     * in batches; when the note was written between two, the page list is read again and the
     * pages already done stay as they were.
     */
    private suspend fun scanBranch(
        noteId: Long,
        noteUuid: String,
        branchId: String,
        cached: BranchPageHashes?,
        result: NoteObjectScan.Builder,
    ): BranchPageHashes? {
        val known = cached?.pages.orEmpty().associateBy(PageHashEntry::pageId)
        val done = HashMap<Long, Pair<PageHashEntry, Boolean>>()
        val failed = HashMap<Long, String>()
        var state: PageStoreScanState? = null
        var generation = 0L
        try {
            do {
                currentCoroutineContext().ensureActive()
                val batch = lock.read(noteId) {
                    val now = lock.writeGeneration(noteId)
                    val current = state?.takeIf { now == generation } ?: pageStore.readScanState(noteId, branchId, clock()).also {
                        state = it
                        generation = now
                    }
                    takePages(noteId, branchId, current, known, failed) { it !in done && it !in failed }
                }
                for (taken in batch) {
                    currentCoroutineContext().ensureActive()
                    val id = taken.page.pageId
                    try {
                        done[id] = (taken.cached ?: hash(noteId, taken)) to taken.probe.settled
                    } catch (e: IllegalArgumentException) {
                        failed[id] = e.describe()
                    }
                }
                val pages = checkNotNull(state).manifest.pages
            } while (pages.any { it.pageId !in done && it.pageId !in failed })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Without its page list nothing of the branch is known, whatever was read of it.
            result.unknown(NoteObjectKey.PageList(noteUuid, branchId), e.describe())
            return cached
        }
        val last = checkNotNull(state)
        val list = encodePageList(last)()
        result.add(NoteObjectKey.PageList(noteUuid, branchId), ContentHash.of(list), list.size.toLong())
        val settled = mutableListOf<PageHashEntry>()
        for (page in last.manifest.pages) {
            val key = NoteObjectKey.Page(noteUuid, branchId, page.pageId)
            val (entry, keep) = done[page.pageId] ?: run {
                result.unknown(key, failed.getValue(page.pageId))
                continue
            }
            result.add(key, entry.contentHash(), entry.size)
            if (keep) settled += entry
        }
        return BranchPageHashes(branchId, settled)
    }

    /** Under the lock: up to [BATCH_PAGES] pages that have to be read, and those between them that do not. */
    private fun takePages(
        noteId: Long,
        branchId: String,
        state: PageStoreScanState,
        known: Map<Long, PageHashEntry>,
        failed: MutableMap<Long, String>,
        wanted: (Long) -> Boolean,
    ): List<Taken> {
        val batch = mutableListOf<Taken>()
        val until = System.nanoTime() + BATCH_NANOS
        var read = 0
        for (page in state.manifest.pages) {
            if (!wanted(page.pageId)) continue
            try {
                val meta = ContentHash.of(NoteObjectCodec.encode(page.toPageMeta())).toHex()
                // Before the page is read: a file that changes in between must not look unchanged later.
                val probe = pageStore.probePage(noteId, branchId, state, page, clock())
                val cached = known[page.pageId]?.takeIf { probe.settled && it.meta == meta && it.fingerprint == probe.fingerprint }
                batch += Taken(page, probe, meta, cached, if (cached != null) null else pageStore.readPageForScan(noteId, branchId, state, page.pageId))
                if (cached == null) read++
            } catch (e: Exception) {
                failed[page.pageId] = e.describe()
                read++
            }
            if (read >= BATCH_PAGES || System.nanoTime() >= until) break
        }
        return batch
    }

    private fun hash(noteId: Long, taken: Taken): PageHashEntry {
        val bytes = encodePage(checkNotNull(taken.read))()
        if (bytes.size > LARGE_OBJECT_BYTES) Log.w(TAG, "noteId=$noteId page ${taken.page.pageId} is an object of ${bytes.size} bytes")
        return PageHashEntry(taken.page.pageId, taken.probe.fingerprint, taken.meta, ContentHash.of(bytes).toHex(), bytes.size.toLong())
    }

    private fun NoteObjectScan.Builder.addEncoded(key: NoteObjectKey, encode: Result<(() -> ByteArray)?>) {
        val bytes = encode.mapCatching { it?.invoke() }.getOrElse { return unknown(key, it.describe()) } ?: return
        add(key, ContentHash.of(bytes), bytes.size.toLong())
    }

    private inline fun <T> reading(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private fun Throwable.describe(): String = "${javaClass.simpleName}: $message"

    companion object {
        const val BATCH_PAGES = 16
        private const val BATCH_NANOS = 20_000_000L

        /** A quarter of what a session fetches at most. */
        private const val LARGE_OBJECT_BYTES = 16 shl 20
        private const val TAG = "NoteObjects"

        fun cacheDirectory(noBackupDirectory: File) = File(noBackupDirectory, "sync/page-hashes")
    }
}
