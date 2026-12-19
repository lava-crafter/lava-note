// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.net.Uri
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.data.BranchMathEmbedStore
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.ImageBranchStore
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.PageStoreManifestSnapshot
import com.lavacrafter.notes.data.PdfSourceInspector
import com.lavacrafter.notes.data.PdfSourcePageSize
import com.lavacrafter.notes.data.RecoverableCompressedSnapshotStore
import com.lavacrafter.notes.data.StorageWriteEvent
import com.lavacrafter.notes.data.StorageWriteKind
import com.lavacrafter.notes.data.StorageWriteObserver
import com.lavacrafter.notes.data.StorageWritePhase
import com.lavacrafter.notes.data.StorageWriteProbe
import com.lavacrafter.notes.data.StrokeBranchStore
import com.lavacrafter.notes.data.initializeLegacyNote
import com.lavacrafter.notes.data.isDeletion
import com.lavacrafter.notes.data.toSnapshot
import com.lavacrafter.notes.data.writesFile
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf

/** Raised by [CrashInjector] to abort the operation that was running when the "process died". */
internal class SimulatedCrash(message: String) : Error(message)

/** A byte-exact copy of a note directory; restoring it is the "reboot after the crash". */
internal class DiskImage internal constructor(val root: File) {
    fun dispose() {
        root.deleteRecursively()
    }
}

internal enum class CrashKind {
    /** Process killed: every byte handed to the OS survives. */
    PROCESS_DEATH,

    /** Process killed in the middle of the write: the last append / staged snapshot is cut short. */
    TORN_WRITE,

    /**
     * Power cut: appended bytes that were never fsynced are lost, and a log truncation that was
     * never fsynced is undone (the old records come back next to whatever replaced them).
     */
    POWER_LOSS,

    /**
     * Power cut after a log was emptied: the truncation reached the disk, but a snapshot or manifest
     * installed before it in the same operation did not, because its directory was not fsynced in
     * between. The old snapshot is back (or none, if there was none) and the log's records are gone.
     */
    LOST_RENAME,
}

internal data class CrashPlan(val atEvent: Int, val kind: CrashKind, val tornFraction: Double = 0.5)

/** Everything one operation wrote, aggregated from the AFTER events of the write probe. */
internal data class WriteStats(
    val events: List<StorageWriteEvent>,
    private val noteDir: File,
) {
    private val completed = events.filter { it.phase == StorageWritePhase.AFTER }
    val writes: Int get() = completed.count { it.kind.writesFile }
    val bytes: Long get() = completed.sumOf { it.bytes }
    val fsyncs: Int get() = completed.sumOf { it.fsyncs }
    val deletes: Int get() = completed.count { it.kind.isDeletion }
    fun count(kind: StorageWriteKind): Int = completed.count { it.kind == kind }

    /** Distinct files written, relative to the note directory. */
    val files: Set<String> get() = completed.filter { it.kind.writesFile }
        .mapTo(sortedSetOf()) { relative(it.file) }

    /** Writes that landed in [pageId]'s stroke/object/math shard (any generation). */
    fun shardWrites(pageId: Long): Int = completed.count {
        it.kind.writesFile && "/pages/$pageId/" in relative(it.file)
    }

    fun writesTo(filter: (String) -> Boolean): Int = completed.count {
        it.kind.writesFile && filter(relative(it.file))
    }

    private fun relative(file: File): String = "/" + file.relativeToOrSelf(noteDir).path.removeSuffix(".new")

    override fun toString(): String =
        "writes=$writes files=${files.size} bytes=$bytes fsyncs=$fsyncs deletes=$deletes"
}

internal class WriteRecorder : StorageWriteObserver {
    val events = mutableListOf<StorageWriteEvent>()
    override fun onEvent(event: StorageWriteEvent) {
        events += event
    }
}

/**
 * Counts every probe event and, at the planned one, captures the disk exactly as that crash
 * would leave it and aborts. Later events (a dying process's clean-up code) are ignored.
 */
internal class CrashInjector(
    private val noteDir: File,
    private val plan: CrashPlan?,
    private val tmpParent: File,
) : StorageWriteObserver {
    var eventCount = 0
        private set
    var crashImage: DiskImage? = null
        private set
    var crashedAt: StorageWriteEvent? = null
        private set
    val fired: Boolean get() = crashImage != null

    /**
     * For [CrashKind.POWER_LOSS] when the crash also undid a truncation that was never fsynced:
     * the same power cut with every truncation kept (only unsynced appends lost). Comparing the
     * two separates divergences caused by the truncation from those caused by lost appends.
     */
    var appendsOnlyImage: DiskImage? = null
        private set
    val rolledBackTruncation: Boolean get() = appendsOnlyImage != null

    /** What a power cut leaves of a log file that has unsynced changes. */
    private sealed interface Durable {
        /** Only the first [length] bytes of the current file are on stable storage. */
        data class Prefix(val length: Long) : Durable

        /** The file was truncated without fsync; stable storage still holds [bytes]. */
        class Content(val bytes: ByteArray) : Durable
    }

    /** Log files with changes that are not yet on stable storage, for the power-loss model. */
    private val durable = mutableMapOf<File, Durable>()

    /**
     * Snapshots installed in this operation whose directory was not fsynced since, with what the
     * file held before (null: it did not exist). Those a log truncation followed are [atRisk].
     */
    private val installed = mutableMapOf<File, ByteArray?>()
    private val atRisk = mutableMapOf<File, ByteArray?>()

    /** [CrashKind.LOST_RENAME]: the crash image differs from what process death leaves. */
    val lostRename: Boolean get() = atRisk.isNotEmpty()

    /** The next operation starts; what the previous one renamed has reached the disk by now. */
    fun operationStarts() {
        if (fired) return
        installed.clear()
        atRisk.clear()
    }

    override fun onEvent(event: StorageWriteEvent) {
        if (fired) return
        val index = eventCount++
        trackDurability(event)
        if (plan == null || index != plan.atEvent) return
        crashImage = capture(event)
        crashedAt = event
        throw SimulatedCrash("simulated crash #$index ${event.kind} ${event.phase} ${event.file.name}")
    }

    /**
     * Snapshot installs, marker writes, deletes and renames are treated as durable once their
     * AFTER event fires. Log appends and truncations are durable only when the event reports an
     * fsync; until then the last durable contents are remembered here.
     */
    private fun trackDurability(event: StorageWriteEvent) {
        val file = event.file
        trackRenames(event)
        when {
            event.kind == StorageWriteKind.APPEND && event.phase == StorageWritePhase.BEFORE ->
                durable.getOrPut(file) { Durable.Prefix(file.length()) }
            event.kind == StorageWriteKind.TRUNCATE && event.phase == StorageWritePhase.BEFORE ->
                // Whatever was durable before the truncation is what a power cut brings back.
                durable[file] = Durable.Content(durableBytes(file))
            (event.kind == StorageWriteKind.APPEND || event.kind == StorageWriteKind.TRUNCATE) &&
                event.phase == StorageWritePhase.AFTER && event.fsyncs > 0 ->
                durable.remove(file)
            event.kind.isDeletion && event.phase == StorageWritePhase.AFTER ->
                durable.keys.removeAll { it == file || it.startsWith(file) }
        }
    }

    private fun trackRenames(event: StorageWriteEvent) {
        val file = event.file
        when {
            event.kind == StorageWriteKind.SNAPSHOT && event.phase == StorageWritePhase.BEFORE && file.name in LOG_BACKED_SNAPSHOTS ->
                if (file !in installed) installed[file] = if (file.isFile) file.readBytes() else null
            event.kind == StorageWriteKind.TRUNCATE && event.phase == StorageWritePhase.BEFORE && file.length() > 0L ->
                installed.forEach { (target, old) -> if (target !in atRisk) atRisk[target] = old }
            event.kind == StorageWriteKind.DIRECTORY_SYNC && event.phase == StorageWritePhase.AFTER -> {
                installed.keys.removeAll { it.parentFile == file }
                atRisk.keys.removeAll { it.parentFile == file }
            }
            event.kind.isDeletion && event.phase == StorageWritePhase.AFTER -> {
                installed.keys.removeAll { it == file || it.startsWith(file) }
                atRisk.keys.removeAll { it == file || it.startsWith(file) }
            }
        }
    }

    private fun durableBytes(file: File): ByteArray = when (val state = durable[file]) {
        is Durable.Content -> state.bytes
        is Durable.Prefix -> file.readBytes().copyOf(state.length.toInt())
        null -> if (file.isFile) file.readBytes() else ByteArray(0)
    }

    private fun capture(event: StorageWriteEvent): DiskImage {
        val target = Files.createTempDirectory(tmpParent.toPath(), "crash").toFile()
        noteDir.copyRecursively(target, overwrite = true)
        fun inImage(file: File) = File(target, file.relativeTo(noteDir).path)
        when (plan!!.kind) {
            CrashKind.PROCESS_DEATH -> Unit
            CrashKind.TORN_WRITE -> when {
                event.kind == StorageWriteKind.APPEND && event.phase == StorageWritePhase.AFTER -> {
                    val file = inImage(event.file)
                    val keep = file.length() - event.bytes + (event.bytes * plan.tornFraction).toLong()
                    RandomAccessFile(file, "rw").use { it.setLength(keep.coerceAtLeast(0L)) }
                }
                event.phase == StorageWritePhase.STAGED && event.staging != null -> {
                    val staged = inImage(event.staging)
                    RandomAccessFile(staged, "rw").use { it.setLength((event.bytes * plan.tornFraction).toLong()) }
                }
            }
            CrashKind.LOST_RENAME -> atRisk.forEach { (file, old) ->
                val copy = inImage(file)
                if (old != null) copy.writeBytes(old) else copy.delete()
            }
            CrashKind.POWER_LOSS -> {
                // Unsynced appends are lost; a truncated log keeps only what was fsynced after it (nothing).
                durable.forEach { (file, state) ->
                    val copy = inImage(file)
                    val keep = if (state is Durable.Prefix) state.length else 0L
                    if (copy.isFile && copy.length() > keep) RandomAccessFile(copy, "rw").use { it.setLength(keep) }
                }
                // Then undo the unsynced truncations themselves: the old records come back.
                val undone = durable.filter { (file, state) ->
                    val copy = inImage(file)
                    state is Durable.Content && !(copy.isFile && copy.readBytes().contentEquals(state.bytes))
                }
                if (undone.isNotEmpty()) {
                    val appendsOnly = Files.createTempDirectory(tmpParent.toPath(), "crash-appends").toFile()
                    target.copyRecursively(appendsOnly, overwrite = true)
                    appendsOnlyImage = DiskImage(appendsOnly)
                    undone.forEach { (file, state) ->
                        val copy = inImage(file)
                        copy.parentFile?.mkdirs()
                        copy.writeBytes((state as Durable.Content).bytes)
                    }
                }
            }
        }
        return DiskImage(target)
    }

    companion object {
        /** Snapshots whose contents a log also holds until the log is emptied. */
        private val LOG_BACKED_SNAPSHOTS = setOf("strokes.snapshot", "manifest.bin", "snapshot.bin")

        /**
         * True when this crash kind can produce a state distinct from process death at [event].
         * [unsynced] is [powerLossDiffers] for that event.
         */
        fun appliesTo(kind: CrashKind, event: StorageWriteEvent, unsynced: Boolean): Boolean = when (kind) {
            CrashKind.PROCESS_DEATH -> true
            CrashKind.POWER_LOSS -> unsynced
            // The matrix drops the crash points where nothing was at risk ([lostRename]).
            CrashKind.LOST_RENAME -> event.phase == StorageWritePhase.AFTER
            CrashKind.TORN_WRITE ->
                (event.kind == StorageWriteKind.APPEND && event.phase == StorageWritePhase.AFTER && event.bytes > 1) ||
                    (event.phase == StorageWritePhase.STAGED && event.staging != null)
        }

        /**
         * For each event of a replay, whether some log then has an append or truncation that was
         * not fsynced, so a power cut there leaves a different disk than process death. Mirrors
         * [trackDurability], counting a change once it has happened (its AFTER event).
         */
        fun powerLossDiffers(events: List<StorageWriteEvent>): BooleanArray {
            val unsynced = mutableSetOf<File>()
            return BooleanArray(events.size) { index ->
                val event = events[index]
                if (event.phase == StorageWritePhase.AFTER) {
                    when {
                        event.kind == StorageWriteKind.APPEND || event.kind == StorageWriteKind.TRUNCATE ->
                            if (event.fsyncs > 0) unsynced.remove(event.file) else unsynced.add(event.file)
                        event.kind.isDeletion -> unsynced.removeAll { it == event.file || it.startsWith(event.file) }
                    }
                }
                unsynced.isNotEmpty()
            }
        }
    }
}

/** What an app launching on the current disk contents would end up with. */
internal data class Observation(
    /** Failure of the first open (session manifest load, which also runs crash recovery). */
    val openError: String?,
    val pages: List<Long>,
    /** stroke id -> page, as the page store reports it. */
    val strokes: Map<Int, Long>,
    /** stroke id -> page, as the legacy log+snapshot report it; null when unreadable. */
    val legacyStrokes: Map<Int, Long>?,
    /** image id -> page, as the page store reports it. */
    val images: Map<Long, Long> = emptyMap(),
    /** page -> labels of its math widgets (sorted), as the page store reports them. */
    val math: Map<Long, List<String>> = emptyMap(),
    /** As [images] and [math], from the legacy files; null when unreadable. */
    val legacyImages: Map<Long, Long>? = emptyMap(),
    val legacyMath: Map<Long, List<String>>? = emptyMap(),
) {
    val openable: Boolean get() = openError == null
    override fun toString(): String =
        "Observation(open=${openError ?: "ok"} pages=$pages strokes=${strokes.entries.sortedBy { it.key }.map { "${it.key}@${it.value}" }}" +
            " legacy=${legacyStrokes?.entries?.sortedBy { it.key }?.map { "${it.key}@${it.value}" }}" +
            (if (images.isEmpty() && legacyImages.isNullOrEmpty()) "" else " images=$images legacyImages=$legacyImages") +
            (if (math.isEmpty() && legacyMath.isNullOrEmpty()) "" else " math=$math legacyMath=$legacyMath") + ")"
}

/** One note in a throwaway app files directory plus the tools to crash, reboot and look at it. */
@OptIn(ExperimentalSerializationApi::class)
internal class StorageLab(private val context: Context, val noteId: Long) {
    val branchId = DEFAULT_NOTE_BRANCH_ID
    val fileStore = NoteContentFileStore(context)
    val noteDir: File get() = fileStore.noteDir(noteId)
    private val scratch: File = Files.createTempDirectory("storage-lab").toFile()

    /**
     * The note as versions before the page store left a new one: legacy files only. The first open
     * ([activatePageStore]) migrates it and retires them, which every lab test thus starts with.
     */
    fun initializeNote() {
        initializeLegacyNote(fileStore, noteId)
    }

    /** The note as the app creates one now: its page store only. */
    fun initializeNewNote() {
        PageMetadataStore(fileStore).initializeNote(noteId, NotePageDefaults())
    }

    /** A new process: fresh repository, fresh stroke-id counter, no in-memory caches. */
    fun newRepository(strokeManager: StrokeManager = StrokeManager()): NoteContentRepository =
        NoteContentRepository(context, strokeManager, FakePdfInspector)

    /** A PDF source the lab's inspector reads as [pageCount] A4 pages (Pdfium is device-only). */
    fun pdfSource(pageCount: Int): Uri =
        Uri.fromFile(File(scratch, "source-$pageCount.pdf").apply { if (!exists()) writeText("pages=$pageCount") })

    /** A small PNG to import. */
    fun imageSource(): Uri {
        val file = File(scratch, "source.png")
        if (!file.exists()) {
            val bitmap = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.BLUE)
                FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } finally {
                bitmap.recycle()
            }
        }
        return Uri.fromFile(file)
    }

    /** A source whose bytes cannot be read: the import fails after it started. */
    fun unreadableSource(extension: String): Uri = Uri.fromFile(File(scratch, "missing.$extension"))

    fun capture(): DiskImage {
        val target = Files.createTempDirectory(scratch.toPath(), "image").toFile()
        noteDir.copyRecursively(target, overwrite = true)
        return DiskImage(target)
    }

    fun restore(image: DiskImage) {
        noteDir.deleteRecursively()
        image.root.copyRecursively(noteDir, overwrite = true)
    }

    /** Opens the note the way the app does (this runs migration and crash recovery). */
    fun activatePageStore() {
        val session = newRepository().openDocumentSession(noteId, branchId)
        try {
            runBlocking { session.manifest(refresh = true) }
        } finally {
            session.close()
        }
    }

    fun <T> recording(block: () -> T): Pair<T, WriteStats> {
        val recorder = WriteRecorder()
        val previous = StorageWriteProbe.observer
        StorageWriteProbe.observer = recorder
        try {
            val result = block()
            return result to WriteStats(recorder.events.toList(), noteDir)
        } finally {
            StorageWriteProbe.observer = previous
        }
    }

    /**
     * Runs [block] with a crash planned. Returns the injector; its [CrashInjector.crashImage] is
     * the disk the crash leaves behind, or null when the block finished before the planned event.
     */
    fun runWithCrash(plan: CrashPlan?, block: () -> Unit): CrashInjector {
        val injector = CrashInjector(noteDir, plan, scratch)
        val previous = StorageWriteProbe.observer
        StorageWriteProbe.observer = injector
        try {
            block()
        } catch (failure: Throwable) {
            if (!injector.fired) throw failure
        } finally {
            StorageWriteProbe.observer = previous
        }
        return injector
    }

    fun observe(): Observation {
        var openError: String? = null
        val repository = newRepository()
        val session = repository.openDocumentSession(noteId, branchId)
        try {
            runBlocking {
                session.manifest(refresh = true)
                // Reading every page, as scrolling through the note does, repairs what is damaged.
                repository.readAllPages(noteId, branchId)
            }
        } catch (failure: Throwable) {
            openError = "${failure::class.simpleName}: ${failure.message}"
        } finally {
            session.close()
        }
        val store = BranchPageStore(fileStore, StrokeManager(), ProtoBuf)
        var pages = emptyList<Long>()
        val strokes = mutableMapOf<Int, Long>()
        val images = mutableMapOf<Long, Long>()
        val math = mutableMapOf<Long, List<String>>()
        if (openError == null) {
            try {
                val manifest = store.readManifest(noteId, branchId)
                pages = manifest.pages.sortedBy { it.pageIndex }.map { it.pageId }
                pages.forEach { pageId ->
                    store.readPageStrokeData(noteId, branchId, pageId).forEach { strokes[it.id] = pageId }
                    store.readPageImages(noteId, branchId, manifest, pageId).forEach { images[it.id] = pageId }
                    store.readPageMathWidgets(noteId, branchId, manifest, pageId).map(::mathLabel).sorted()
                        .takeIf { it.isNotEmpty() }?.let { math[pageId] = it }
                }
            } catch (failure: Throwable) {
                openError = "${failure::class.simpleName}: ${failure.message}"
            }
        }
        val legacy = runCatching {
            StrokeBranchStore(fileStore, StrokeManager(), ProtoBuf).readMergedStrokeData(noteId, branchId)
                .values.associate { it.id to it.pageId }
        }.getOrNull()
        val legacyImages = runCatching {
            ImageBranchStore(fileStore, ProtoBuf).readImageObjects(noteId, branchId).associate { it.id to it.pageId }
        }.getOrNull()
        val legacyMath = runCatching {
            BranchMathEmbedStore(fileStore, ProtoBuf).readWidgets(noteId, branchId)
                .groupBy { it.notePageId ?: 0L }
                .mapValues { (_, widgets) -> widgets.map(::mathLabel).sorted() }
        }.getOrNull()
        return Observation(openError, pages, strokes, legacy, images, math, legacyImages, legacyMath)
    }

    /**
     * The page store judged by itself. Copies the note, repairs each branch of the copy from its own
     * files ([BranchPageStore.repairFromOwnFiles]: page list from the manifest, stroke index and
     * content from the shards) and compares the two item by item: page list with metadata, stroke
     * index, and each page's strokes, images and math as the read paths return them. A repair that
     * reports losses is a difference too. Empty when the manifest and the shards agree and nothing is
     * damaged, so that the next crash recovery would not change what the user sees. [onlyBranches]:
     * those branches only (all when empty).
     */
    fun pageStoreDifferencesFromRepair(vararg onlyBranches: String): List<String> {
        val differences = mutableListOf<String>()
        val copyId = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
        val copyDir = fileStore.noteDir(copyId)
        try {
            noteDir.copyRecursively(copyDir, overwrite = true)
            val store = BranchPageStore(fileStore, StrokeManager(), ProtoBuf)
            fileStore.existingBranchIds(noteId)
                .filter { store.isActive(noteId, it) && (onlyBranches.isEmpty() || it in onlyBranches) }.forEach { branch ->
                if (fileStore.branchPageLegacySyncFile(noteId, branch).exists()) {
                    differences += "branch=$branch: pending-sync marker left behind"
                }
                val repair = store.repairFromOwnFiles(copyId, branch)
                if (repair.losses.isNotEmpty()) differences += "branch=$branch: repair losses ${repair.losses}"
                differences += comparePageStores(store, branch, copyId)
            }
        } catch (failure: Throwable) {
            if (failure is SimulatedCrash) throw failure
            differences += "comparison failed: ${failure::class.simpleName}: ${failure.message}"
        } finally {
            copyDir.deleteRecursively()
        }
        return differences
    }

    /** Replaces the page manifest with [transform] of it, as a different writer would have left it. */
    fun rewriteManifest(transform: (PageStoreManifestSnapshot) -> PageStoreManifestSnapshot) {
        val file = fileStore.branchPageManifestFile(noteId, branchId)
        val manifest = BranchPageStore(fileStore, StrokeManager(), ProtoBuf).readManifest(noteId, branchId)
        RecoverableCompressedSnapshotStore(ProtoBuf).write(file, PageStoreManifestSnapshot.serializer(), transform(manifest))
    }

    /** Files [stats] wrote into the page store (manifest, shards, commit log), relative to the note. */
    fun pageStoreFiles(stats: WriteStats): List<String> {
        val prefixes = listOf(
            fileStore.branchPageManifestFile(noteId, branchId),
            fileStore.branchPageShardsDir(noteId, branchId),
            fileStore.branchGlobalShardDir(noteId, branchId),
            fileStore.branchPageTransactionsDir(noteId, branchId),
            fileStore.branchPageCommitLogFile(noteId, branchId),
        ).map { "/" + it.relativeTo(noteDir).path }
        return stats.files.filter { file -> prefixes.any(file::startsWith) }
    }

    /** The page's directory of shard files in the current generation. */
    fun pageDir(pageId: Long): File {
        val manifest = BranchPageStore(fileStore, StrokeManager(), ProtoBuf).readManifest(noteId, branchId)
        return File(File(fileStore.branchPageShardsDir(noteId, branchId), pageId.toString()), "g${manifest.storageGeneration}")
    }

    fun assertPageStoreConsistent(context: String = "") {
        val differences = pageStoreDifferencesFromRepair()
        if (differences.isNotEmpty()) {
            throw AssertionError("$context page store differs from a repair from its own files:\n  " + differences.joinToString("\n  "))
        }
    }

    private fun comparePageStores(store: BranchPageStore, branch: String, rebuiltId: Long): List<String> {
        val out = mutableListOf<String>()
        val actual = store.readManifest(noteId, branch)
        val rebuilt = store.readManifest(rebuiltId, branch)
        fun differ(what: String, mine: Any?, theirs: Any?) {
            if (mine != theirs) out += "branch=$branch $what: page store=$mine repaired=$theirs"
        }
        differ("pages", actual.pages, rebuilt.pages)
        differ("strokePageIndex", actual.strokePageIndex.toSortedMap(), rebuilt.strokePageIndex.toSortedMap())
        if (actual.pages.map { it.pageId } != rebuilt.pages.map { it.pageId }) return out
        rebuilt.pages.forEach { page ->
            val id = page.pageId
            differ(
                "strokes of page $id",
                store.readPageStrokeData(noteId, branch, id),
                store.readPageStrokeData(rebuiltId, branch, id),
            )
            differ(
                "images of page $id",
                store.readPageImages(noteId, branch, actual, id),
                store.readPageImages(rebuiltId, branch, rebuilt, id),
            )
            differ(
                "math of page $id",
                store.readPageMathWidgets(noteId, branch, actual, id).map(MathWidget::toSnapshot),
                store.readPageMathWidgets(rebuiltId, branch, rebuilt, id).map(MathWidget::toSnapshot),
            )
        }
        return out
    }

    fun close() {
        scratch.deleteRecursively()
        fileStore.deleteNoteFiles(noteId)
    }

    companion object {
        /** Reads `pages=N` written by [pdfSource] (bytes after the digits are padding); anything else is not a PDF. */
        private val FakePdfInspector = PdfSourceInspector { file ->
            val text = file.readText()
            text.takeIf { it.startsWith("pages=") }?.removePrefix("pages=")?.takeWhile(Char::isDigit)?.toIntOrNull()?.takeIf { it > 0 }
                ?.let { count -> List(count) { PdfSourcePageSize(595f, 842f) } }
        }

        /** Copies keep the label and get a new ID, so the model follows math by label. */
        fun mathLabel(widget: MathWidget): String = widget.label ?: "id${widget.id}"

        fun mathWidget(id: Long, label: String, pageId: Long, pageIndex: Int): MathWidget = MathWidget(
            id = id,
            bounds = RectF(10f, 10f, 90f, 60f),
            label = label,
            storageRole = MathWidgetStorageRole.NOTE_PAGE,
            notePageId = pageId,
            pageIndex = notePageIndexToStoredMathPageIndex(pageIndex),
        )

        fun stroke(id: Int, pageId: Long, pageIndex: Int, space: StrokeCoordinateSpace = StrokeCoordinateSpace.PageLocal): Stroke =
            Stroke(
                id = id,
                brush = Brush(type = ToolType.PEN, color = 0xff000000.toInt(), size = 4f),
                inkStroke = allocateWithoutConstructor(InkStroke::class.java),
                points = listOf(StrokePoint(id.toFloat(), 2f, 1f, 1L), StrokePoint(id.toFloat() + 2f, 4f, 1f, 2L)),
                pageIndex = pageIndex,
                pageId = pageId,
                coordinateSpace = space,
            )

        // The Ink JNI is device-only; strokes are only ever serialized in host tests.
        @Suppress("UNCHECKED_CAST")
        private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
            val field = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
            field.isAccessible = true
            return (field.get(null) as sun.misc.Unsafe).allocateInstance(clazz) as T
        }
    }
}
