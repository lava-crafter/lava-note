// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import com.lavacrafter.notes.manager.StrokeManager
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.protobuf.ProtoBuf

@OptIn(ExperimentalSerializationApi::class)
class PageMetadataStore(
    private val fileStore: NoteContentFileStore,
    private val proto: ProtoBuf = ProtoBuf,
) {
    private val snapshots = RecoverableCompressedSnapshotStore(proto)
    @Synchronized
    fun initializeNote(noteId: Long, defaults: NotePageDefaults): PageContentData {
        fileStore.ensureNoteDir(noteId)
        writeDefaults(noteId, defaults)
        val pageId = allocatePageIds(noteId, 1).single()
        val now = System.currentTimeMillis()
        val page = PageContentData(
            pageId = pageId,
            pageIndex = 0,
            pageKind = NotePageKind.STANDARD,
            pageSize = defaults.defaultPageSize.copy(),
            background = defaults.defaultBackground.copy(params = defaults.defaultBackground.params.toMap()),
            createdAt = now,
            updatedAt = now,
        )
        // The branch first: a note whose registry is missing is rebuilt from its branch directories.
        BranchPageStore(fileStore, StrokeManager(), proto).initializeEmpty(noteId, DEFAULT_NOTE_BRANCH_ID, listOf(page))
        writeCompressedAtomically(
            target = fileStore.branchesFile(noteId),
            serializer = NoteBranchSnapshot.serializer(),
            value = NoteBranchSnapshot(
                activeBranchId = DEFAULT_NOTE_BRANCH_ID,
                branches = listOf(defaultNoteBranch(now)),
            ),
        )
        return page
    }

    @Synchronized
    fun readDefaults(noteId: Long): NotePageDefaults {
        return when (val result = readCompressed(
            fileStore.pageDefaultsFile(noteId),
            NotePageDefaultsSnapshot.serializer(),
        )) {
            is SnapshotReadResult.Present -> result.value.defaults.withLegacyCornellAsBlank()
            SnapshotReadResult.Missing -> NotePageDefaults()
            is SnapshotReadResult.UnsupportedVersion -> throw IOException("Unsupported page defaults version=${result.version}")
            is SnapshotReadResult.Unreadable -> throw IOException("Unreadable page defaults", result.cause)
        }
    }

    @Synchronized
    fun writeDefaults(noteId: Long, defaults: NotePageDefaults) {
        fileStore.ensureNoteDir(noteId)
        writeCompressedAtomically(
            target = fileStore.pageDefaultsFile(noteId),
            serializer = NotePageDefaultsSnapshot.serializer(),
            value = NotePageDefaultsSnapshot(defaults = defaults.withLegacyCornellAsBlank()),
        )
    }

    @Synchronized
    fun allocatePageIds(noteId: Long, count: Int): List<Long> {
        require(count >= 0)
        if (count == 0) return emptyList()
        fileStore.ensureNoteDir(noteId)
        val current = readCompressed(
            fileStore.pageIdAllocatorFile(noteId),
            PageIdAllocatorState.serializer(),
        ).allocatorOrRecovered(noteId)
        val first = current.nextPageId.coerceAtLeast(1L)
        val next = Math.addExact(first, count.toLong())
        writeCompressedAtomically(
            target = fileStore.pageIdAllocatorFile(noteId),
            serializer = PageIdAllocatorState.serializer(),
            value = current.copy(nextPageId = next),
        )
        return List(count) { offset -> first + offset }
    }

    /**
     * [count] new image object IDs, each at least [floor], what the caller knows from the content it writes to.
     * The counter is kept above every image ID saved in the note: it is written, with its
     * directory fsynced, before the caller writes any image with these IDs, so neither a crash nor
     * a power cut can hand them out again. [recover] returns the largest image ID in the note plus
     * one; it runs when the note has no counter.
     */
    @Synchronized
    fun allocateImageObjectIds(noteId: Long, count: Int, floor: Long, recover: () -> Long): List<Long> {
        require(count >= 0)
        if (count == 0) return emptyList()
        fileStore.ensureNoteDir(noteId)
        val file = fileStore.pageIdAllocatorFile(noteId)
        val current = try {
            readCompressed(file, PageIdAllocatorState.serializer()).allocatorOrRecovered(noteId)
        } catch (error: IOException) {
            // The page counter cannot be rebuilt, so this file is not rewritten; IDs come from the note's contents.
            android.util.Log.w("PageMetadataStore", "image IDs without a counter noteId=$noteId", error)
            val first = maxOf(floor, recover(), 1L)
            return List(count) { offset -> first + offset }
        }
        val stored = if (current.nextImageObjectId > 0L) current.nextImageObjectId else recover()
        val first = maxOf(stored, floor, 1L)
        writeImageCounter(noteId, current.copy(nextImageObjectId = Math.addExact(first, count.toLong())))
        return List(count) { offset -> first + offset }
    }

    /** Sets up the image counter if it has none (once per note) and returns its value; zero if it cannot. */
    @Synchronized
    fun initializeNextImageObjectId(noteId: Long, recover: () -> Long): Long {
        val file = fileStore.pageIdAllocatorFile(noteId)
        val current = try {
            readCompressed(file, PageIdAllocatorState.serializer()).allocatorOrRecovered(noteId)
        } catch (error: IOException) {
            android.util.Log.w("PageMetadataStore", "no image counter noteId=$noteId", error)
            return 0L
        }
        if (current.nextImageObjectId > 0L) return current.nextImageObjectId
        val next = maxOf(recover(), 1L)
        fileStore.ensureNoteDir(noteId)
        writeImageCounter(noteId, current.copy(nextImageObjectId = next))
        return next
    }

    /** The page counter as stored; null when it is missing or unreadable (recovering it writes). */
    @Synchronized
    fun peekNextPageId(noteId: Long): Long? {
        val read = readCompressed(fileStore.pageIdAllocatorFile(noteId), PageIdAllocatorState.serializer())
        return (read as? SnapshotReadResult.Present)?.value?.nextPageId
    }

    /** The next image ID the counter would hand out, without moving it; zero when there is no counter yet. */
    @Synchronized
    fun peekNextImageObjectId(noteId: Long): Long {
        val read = readCompressed(fileStore.pageIdAllocatorFile(noteId), PageIdAllocatorState.serializer())
        return (read as? SnapshotReadResult.Present)?.value?.nextImageObjectId ?: 0L
    }

    /**
     * Moves the counter past IDs chosen elsewhere (the canvas) or found in content (a rebuild);
     * writes only when it has to move. Callers raise it before they write those IDs. A note
     * without a readable counter is left alone: its next allocation recovers it from the content.
     */
    @Synchronized
    fun ensureNextImageObjectIdAtLeast(noteId: Long, next: Long) {
        val file = fileStore.pageIdAllocatorFile(noteId)
        val read = readCompressed(file, PageIdAllocatorState.serializer())
        val current = (read as? SnapshotReadResult.Present)?.value ?: return // recovered on the next allocation
        if (current.nextImageObjectId >= next || current.nextImageObjectId == 0L) return
        writeImageCounter(noteId, current.copy(nextImageObjectId = next))
    }

    /**
     * AtomicFile fsyncs the file, not its directory: without the directory fsync a power cut can
     * lose the rename and bring back a smaller counter while an image with a newer ID survives.
     */
    private fun writeImageCounter(noteId: Long, state: PageIdAllocatorState) {
        val file = fileStore.pageIdAllocatorFile(noteId)
        writeCompressedAtomically(file, PageIdAllocatorState.serializer(), state)
        val directory = requireNotNull(file.parentFile)
        StorageWriteProbe.bracket(StorageWriteKind.DIRECTORY_SYNC, directory, fsyncs = 1) { fsyncDirectory(directory) }
    }

    @Synchronized
    fun ensureNextPageIdAtLeast(noteId: Long, nextPageId: Long) {
        val targetNext = nextPageId.coerceAtLeast(1L)
        val file = fileStore.pageIdAllocatorFile(noteId)
        val current = readCompressed(file, PageIdAllocatorState.serializer()).allocatorOrRecovered(noteId)
        if (current.nextPageId >= targetNext) return
        fileStore.ensureNoteDir(noteId)
        writeCompressedAtomically(
            target = file,
            serializer = PageIdAllocatorState.serializer(),
            value = current.copy(nextPageId = targetNext),
        )
    }

    private fun <T> readCompressed(file: File, serializer: KSerializer<T>): SnapshotReadResult<T> {
        return snapshots.read(file, serializer)
    }

    private fun <T> writeCompressedAtomically(target: File, serializer: KSerializer<T>, value: T) {
        snapshots.write(target, serializer, value)
    }

    private fun SnapshotReadResult<PageIdAllocatorState>.allocatorOrRecovered(noteId: Long): PageIdAllocatorState {
        when (this) {
            is SnapshotReadResult.Present -> return value
            SnapshotReadResult.Missing, is SnapshotReadResult.Unreadable, is SnapshotReadResult.UnsupportedVersion -> Unit
        }
        val pageIds = fileStore.branchesDir(noteId).listFiles().orEmpty()
            .filter { it.isDirectory }
            .flatMap { directory -> recoverablePageIds(noteId, directory) }
        return PageIdAllocatorState((pageIds.maxOrNull() ?: 0L) + 1L)
    }

    /**
     * Every page ID a branch directory shows: its page store's list and page directories, and the
     * legacy page list, retired or not. Throws when none of them can be read.
     */
    private fun recoverablePageIds(noteId: Long, directory: File): List<Long> {
        val branchId = directory.name
        val listed = if (!fileStore.branchPageManifestFile(noteId, branchId).isFile) null else try {
            BranchPageStore(fileStore, StrokeManager(), proto).readManifest(noteId, branchId).pages.map(PageContentData::pageId)
        } catch (failure: IOException) {
            null
        }
        val shardIds = fileStore.branchPageShardsDir(noteId, branchId).listFiles().orEmpty().mapNotNull { it.name.toLongOrNull() }
        val legacy = listOf(directory, File(directory, NoteContentFileStore.LEGACY_RETIRED_DIR)).mapNotNull { dir ->
            (snapshots.read(File(dir, "page_content.bin"), PageContentSnapshot.serializer(), PageContentSnapshot::version, setOf(2))
                as? SnapshotReadResult.Present)?.value?.entries?.map(PageContentData::pageId)
        }
        if (listed == null && shardIds.isEmpty() && legacy.isEmpty()) {
            throw IOException("Cannot recover page ID allocator: no readable page list in ${directory.name}")
        }
        return listed.orEmpty() + shardIds + legacy.flatten()
    }
}
