package com.lavacrafter.notes.data.storagelab

import android.content.Context
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.StorageWriteEvent
import com.lavacrafter.notes.data.StorageWriteKind
import com.lavacrafter.notes.data.StorageWriteObserver
import com.lavacrafter.notes.data.StorageWritePhase
import com.lavacrafter.notes.data.StorageWriteProbe
import com.lavacrafter.notes.data.StrokeBranchStore
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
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

    /** Power cut: appended bytes that were never fsynced are lost. */
    POWER_LOSS,
}

internal data class CrashPlan(val atEvent: Int, val kind: CrashKind, val tornFraction: Double = 0.5)

/** Everything one operation wrote, aggregated from the AFTER events of the write probe. */
internal data class WriteStats(
    val events: List<StorageWriteEvent>,
    private val noteDir: File,
) {
    private val completed = events.filter { it.phase == StorageWritePhase.AFTER }
    val writes: Int get() = completed.count { it.kind != StorageWriteKind.DELETE_TREE }
    val bytes: Long get() = completed.sumOf { it.bytes }
    val fsyncs: Int get() = completed.sumOf { it.fsyncs }
    val deletes: Int get() = completed.count { it.kind == StorageWriteKind.DELETE_TREE }
    fun count(kind: StorageWriteKind): Int = completed.count { it.kind == kind }

    /** Distinct files written, relative to the note directory. */
    val files: Set<String> get() = completed.filter { it.kind != StorageWriteKind.DELETE_TREE }
        .mapTo(sortedSetOf()) { relative(it.file) }

    /** Writes that landed in [pageId]'s stroke/object/math shard (any generation). */
    fun shardWrites(pageId: Long): Int = completed.count {
        it.kind != StorageWriteKind.DELETE_TREE && "/pages/$pageId/" in relative(it.file)
    }

    fun writesTo(filter: (String) -> Boolean): Int = completed.count {
        it.kind != StorageWriteKind.DELETE_TREE && filter(relative(it.file))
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

    /** File -> bytes known to be on stable storage, for the power-loss model. */
    private val durableLength = mutableMapOf<File, Long>()

    override fun onEvent(event: StorageWriteEvent) {
        if (fired) return
        val index = eventCount++
        trackDurability(event)
        if (plan == null || index != plan.atEvent) return
        crashImage = capture(event)
        crashedAt = event
        throw SimulatedCrash("simulated crash #$index ${event.kind} ${event.phase} ${event.file.name}")
    }

    private fun trackDurability(event: StorageWriteEvent) {
        val file = event.file
        when {
            event.kind == StorageWriteKind.APPEND && event.phase == StorageWritePhase.BEFORE ->
                durableLength.getOrPut(file) { file.length() }
            event.kind == StorageWriteKind.APPEND && event.phase == StorageWritePhase.AFTER && event.fsyncs > 0 ->
                durableLength[file] = file.length()
            event.kind == StorageWriteKind.TRUNCATE && event.phase == StorageWritePhase.AFTER ->
                durableLength[file] = 0L
        }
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
            CrashKind.POWER_LOSS -> durableLength.forEach { (file, durable) ->
                val copy = inImage(file)
                if (copy.isFile && copy.length() > durable) RandomAccessFile(copy, "rw").use { it.setLength(durable) }
            }
        }
        return DiskImage(target)
    }

    /** True when this crash kind produces a state distinct from process death at [event]. */
    companion object {
        fun appliesTo(kind: CrashKind, event: StorageWriteEvent): Boolean = when (kind) {
            CrashKind.PROCESS_DEATH, CrashKind.POWER_LOSS -> true
            CrashKind.TORN_WRITE ->
                (event.kind == StorageWriteKind.APPEND && event.phase == StorageWritePhase.AFTER && event.bytes > 1) ||
                    (event.phase == StorageWritePhase.STAGED && event.staging != null)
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
) {
    val openable: Boolean get() = openError == null
    override fun toString(): String =
        "Observation(open=${openError ?: "ok"} pages=$pages strokes=${strokes.entries.sortedBy { it.key }.map { "${it.key}@${it.value}" }}" +
            " legacy=${legacyStrokes?.entries?.sortedBy { it.key }?.map { "${it.key}@${it.value}" }})"
}

/** One note in a throwaway app files directory plus the tools to crash, reboot and look at it. */
@OptIn(ExperimentalSerializationApi::class)
internal class StorageLab(private val context: Context, val noteId: Long) {
    val branchId = DEFAULT_NOTE_BRANCH_ID
    val fileStore = NoteContentFileStore(context)
    val noteDir: File get() = fileStore.noteDir(noteId)
    private val scratch: File = Files.createTempDirectory("storage-lab").toFile()

    fun initializeNote() {
        PageMetadataStore(fileStore).initializeNote(noteId, NotePageDefaults())
    }

    /** A new process: fresh repository, fresh stroke-id counter, no in-memory caches. */
    fun newRepository(): NoteContentRepository = NoteContentRepository(context, StrokeManager())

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
        val session = newRepository().openDocumentSession(noteId, branchId)
        try {
            runBlocking { session.manifest(refresh = true) }
        } catch (failure: Throwable) {
            openError = "${failure::class.simpleName}: ${failure.message}"
        } finally {
            session.close()
        }
        val store = BranchPageStore(fileStore, StrokeManager(), ProtoBuf)
        var pages = emptyList<Long>()
        val strokes = mutableMapOf<Int, Long>()
        if (openError == null) {
            try {
                val manifest = store.readManifest(noteId, branchId)
                pages = manifest.pages.sortedBy { it.pageIndex }.map { it.pageId }
                pages.forEach { pageId ->
                    store.readPageStrokeData(noteId, branchId, pageId).forEach { strokes[it.id] = pageId }
                }
            } catch (failure: Throwable) {
                openError = "${failure::class.simpleName}: ${failure.message}"
            }
        }
        val legacy = runCatching {
            StrokeBranchStore(fileStore, StrokeManager(), ProtoBuf).readMergedStrokeData(noteId, branchId)
                .values.associate { it.id to it.pageId }
        }.getOrNull()
        return Observation(openError, pages, strokes, legacy)
    }

    fun close() {
        scratch.deleteRecursively()
        fileStore.deleteNoteFiles(noteId)
    }

    companion object {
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
