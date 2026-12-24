// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.util.Log
import com.lavacrafter.notes.manager.Stroke
import java.io.Closeable
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Strokes are still only in memory; they are kept and written again. */
internal class UnsavedStrokesException(cause: Throwable? = null) : IOException("Some strokes are not saved yet", cause)

/**
 * Stroke changes on their way to disk. A batch leaves only once [write] returned, so a failed write
 * (no space, an I/O error) loses nothing while the process lives: it is tried again, in order.
 *
 * Each branch has its own queue: a batch never overtakes an earlier one of its branch, and a
 * branch that cannot be written does not hold up the others. A failed batch is written again
 * from its start even if part of it reached the disk. That is safe because it directly follows itself:
 * the last change to a stroke in the batch decides that stroke, however often the batch is applied.
 *
 * After a failure only the timer and [retry] write that branch; its new batches just queue. An attempt can
 * cost a rebuild of the page store, too much for every stroke.
 */
internal class UnsavedStrokes(
    private val scope: CoroutineScope,
    /** Whether the branch is still on disk; what is left for a deleted note or branch is dropped. */
    private val branchExists: (noteId: Long, branchId: String) -> Boolean,
    private val firstRetryMillis: Long = 2_000L,
    private val lastRetryMillis: Long = 30_000L,
    private val write: suspend (noteId: Long, mutations: List<BranchNoteMutation>) -> Unit,
) {
    private class Batch(val number: Long, val mutations: List<BranchNoteMutation>) {
        var attempted = false
    }

    /** In [Note.branches] only while it has batches. */
    private class Branch {
        val batches = ArrayDeque<Batch>()
        var failing = false
    }

    private class Note {
        val writing = Mutex()
        val branches = LinkedHashMap<String, Branch>()
        val reads = mutableListOf<Read>()
        /** Goes up with every batch that is added or dropped, and numbers the batches. */
        var revision = 0L
        /** Runs while a branch is failing. */
        var retry: Job? = null
    }

    private val lock = Any()
    /** Guarded by [lock], as is everything in a [Note] but its mutex. */
    private val notes = HashMap<Long, Note>()
    private val failing = MutableStateFlow<Set<Long>>(emptySet())

    /** Notes with strokes that could not be saved so far. */
    val failingNotes: StateFlow<Set<Long>> = failing.asStateFlow()

    /** Returns once [mutations] are on disk; throws [UnsavedStrokesException] while they are not. */
    suspend fun save(noteId: Long, mutations: List<BranchNoteMutation>) {
        if (mutations.isEmpty()) return
        writeAdded(noteId, add(noteId, mutations))
    }

    /** For a caller that is being torn down and cannot wait. */
    fun saveLater(noteId: Long, mutations: List<BranchNoteMutation>) {
        if (mutations.isEmpty()) return
        val branchIds = add(noteId, mutations)
        scope.launch {
            try {
                writeAdded(noteId, branchIds)
            } catch (_: UnsavedStrokesException) {
                // Logged where it failed, and being retried.
            }
        }
    }

    private suspend fun writeAdded(noteId: Long, branchIds: Set<String>) {
        // The batch belongs to this queue now, not to whoever asked: their cancellation must not stop its write.
        withContext(NonCancellable) { writeBranches(noteId, branchIds, skipFailing = true) }
    }

    /**
     * Writes what is left of [noteId], or of one branch of it, now; throws [UnsavedStrokesException] if some
     * of that still is not saved.
     */
    suspend fun retry(noteId: Long, branchId: String? = null) {
        withContext(NonCancellable) { writeBranches(noteId, branchId?.let(::setOf)) }
    }

    fun hasUnsaved(noteId: Long): Boolean = synchronized(lock) { notes[noteId]?.branches?.isNotEmpty() == true }

    /** Changes whenever [pageStamp] may have, other than by a write, which moves the note's write generation on. */
    fun revision(noteId: Long): Long = synchronized(lock) { notes[noteId]?.revision ?: 0L }

    /** What a page still has to get on disk: equal while that is the same. Removed strokes do not tell their page. */
    fun pageStamp(noteId: Long, branchId: String, pageId: Long): String = synchronized(lock) {
        notes[noteId]?.branches?.get(branchId)?.batches.orEmpty().filter { batch ->
            batch.mutations.any { it.type != OpType.ADD || it.stroke == null || it.stroke.pageId <= 0L || it.stroke.pageId == pageId }
        }.joinToString(",") { it.number.toString() }
    }

    /** Runs [block], which may delete a branch, while nothing of [noteId] is being written back to it. */
    suspend fun <T> withoutWriting(noteId: Long, block: suspend () -> T): T =
        synchronized(lock) { noteLocked(noteId) }.writing.withLock { block() }

    /** Start this before reading [branchId] from disk and close it after; its [Read.changes] complete what was read. */
    fun startRead(noteId: Long, branchId: String): Read = synchronized(lock) {
        val note = noteLocked(noteId)
        Read(noteId, branchId, note.branches[branchId]?.batches.orEmpty().flatMap(Batch::mutations)).also(note.reads::add)
    }

    /**
     * Everything not on disk when the read started and everything since, oldest first, saved meanwhile or not.
     * Applied to what was read, it gives the present state: a change that was read already is applied again,
     * which is harmless because all later ones follow it.
     */
    inner class Read internal constructor(
        private val noteId: Long,
        internal val branchId: String,
        changes: List<BranchNoteMutation>,
    ) : Closeable {
        internal val seen = changes.toMutableList()

        fun changes(): List<BranchNoteMutation> = synchronized(lock) { seen.toList() }

        override fun close() {
            synchronized(lock) { notes[noteId]?.reads?.remove(this) }
        }
    }

    fun drop(noteId: Long, branchId: String) {
        synchronized(lock) {
            val note = notes[noteId] ?: return
            note.branches.remove(branchId)
            note.revision++
            note.reads.forEach { if (it.branchId == branchId) it.seen.clear() }
            publishFailingLocked(noteId, note)
        }
    }

    fun drop(noteId: Long) {
        synchronized(lock) {
            val note = notes[noteId] ?: return
            note.branches.clear()
            note.revision++
            note.reads.forEach { it.seen.clear() }
            publishFailingLocked(noteId, note)
        }
    }

    private fun noteLocked(noteId: Long): Note = notes.getOrPut(noteId, ::Note)

    private fun add(noteId: Long, mutations: List<BranchNoteMutation>): Set<String> = synchronized(lock) {
        val note = noteLocked(noteId)
        val byBranch = mutations.groupBy(BranchNoteMutation::branchId)
        byBranch.forEach { (branchId, batch) ->
            note.branches.getOrPut(branchId, ::Branch).batches.addLast(Batch(++note.revision, batch))
            note.reads.forEach { if (it.branchId == branchId) it.seen += batch }
        }
        byBranch.keys
    }

    /** [only]: the branches to write and to report on; null for all. */
    private suspend fun writeBranches(noteId: Long, only: Set<String>?, skipFailing: Boolean = false) {
        val note = synchronized(lock) { notes[noteId] } ?: return
        val self = currentCoroutineContext()[Job]
        note.writing.withLock {
            var failure: Throwable? = null
            val branchIds = synchronized(lock) {
                note.branches.filter { (id, branch) -> (only == null || id in only) && !(skipFailing && branch.failing) }.keys.toList()
            }
            branchIds.forEach { branchId ->
                try {
                    writeBranch(noteId, note, branchId)
                } catch (error: Throwable) {
                    Log.e(TAG, "Strokes not saved noteId=$noteId branchId=$branchId", error)
                    synchronized(lock) { note.branches[branchId]?.failing = true }
                    failure?.let { if (it !== error) it.addSuppressed(error) } ?: run { failure = error }
                }
            }
            val notSaved = synchronized(lock) {
                publishFailingLocked(noteId, note)
                if (note.branches.values.any(Branch::failing)) {
                    if (note.retry == null) note.retry = scope.launch { retryUntilSaved(noteId, note) }
                } else {
                    // It is asleep, or waits for this mutex: it writes nothing that could be cut off. The next
                    // failure starts over with a short delay.
                    note.retry?.takeIf { it !== self }?.cancel()
                    note.retry = null
                }
                note.branches.any { (id, branch) -> branch.failing && (only == null || id in only) }
            }
            if (notSaved) throw UnsavedStrokesException(failure)
        }
    }

    private suspend fun writeBranch(noteId: Long, note: Note, branchId: String) {
        while (true) {
            val batch = synchronized(lock) { note.branches[branchId]?.batches?.firstOrNull() } ?: return
            if (batch.attempted && !branchExists(noteId, branchId)) {
                Log.w(TAG, "Dropping unsaved strokes of a deleted branch noteId=$noteId branchId=$branchId")
                drop(noteId, branchId)
                return
            }
            batch.attempted = true
            write(noteId, batch.mutations)
            synchronized(lock) {
                // A drop may have emptied the queue meanwhile.
                val batches = note.branches[branchId]?.batches
                if (batches?.firstOrNull() === batch) {
                    batches.removeFirst()
                    if (batches.isEmpty()) note.branches.remove(branchId)
                }
            }
        }
    }

    private fun publishFailingLocked(noteId: Long, note: Note) {
        if (note.branches.values.any(Branch::failing)) failing.update { it + noteId } else failing.update { it - noteId }
    }

    /** Ends once [writeBranches] found nothing failing and let go of this job. */
    private suspend fun retryUntilSaved(noteId: Long, note: Note) {
        val self = currentCoroutineContext()[Job]
        var wait = firstRetryMillis
        while (true) {
            delay(wait)
            try {
                writeBranches(noteId, only = null)
            } catch (_: UnsavedStrokesException) {
                // Logged where it failed.
            }
            if (synchronized(lock) { note.retry !== self }) return
            wait = (wait * 2).coerceAtMost(lastRetryMillis)
        }
    }

    private companion object {
        const val TAG = "UnsavedStrokes"
    }
}

/** The page with [unsaved], see [UnsavedStrokes.Read.changes], applied: as it will read once they are saved. */
internal fun DocumentPageSnapshot.withUnsaved(unsaved: List<BranchNoteMutation>): DocumentPageSnapshot {
    if (unsaved.isEmpty()) return this
    val merged = strokes.withUnsaved(unsaved) {
        if (it.pageId > 0L && pageId > 0L) it.pageId == pageId else it.pageIndex == pageIndex
    }
    return if (merged === strokes) this else copy(strokes = merged)
}

/** [belongs] tells whether an added stroke is part of this list; one that is not leaves it. */
internal fun List<Stroke>.withUnsaved(
    unsaved: List<BranchNoteMutation>,
    belongs: (Stroke) -> Boolean = { true },
): List<Stroke> {
    if (unsaved.isEmpty()) return this
    val strokes = associateByTo(LinkedHashMap(), Stroke::id)
    unsaved.forEach { mutation ->
        when (mutation.type) {
            // A stroke without points is never saved.
            OpType.ADD -> mutation.stroke?.takeIf { it.points.isNotEmpty() }
                ?.let { if (belongs(it)) strokes[it.id] = it else strokes.remove(it.id) }
            OpType.REMOVE_MANY -> mutation.targetIds.forEach(strokes::remove)
            OpType.CLEAR -> strokes.clear()
        }
    }
    val merged = strokes.values.toList()
    return if (merged.size == size && indices.all { merged[it] === this[it] }) this else merged
}

/** A whole branch: strokes of a page deleted while they were unsaved are not part of it any more. */
internal fun List<Stroke>.withUnsaved(unsaved: List<BranchNoteMutation>, pages: List<PageContentData>): List<Stroke> {
    val pageIds = pages.mapTo(hashSetOf(), PageContentData::pageId)
    return withUnsaved(unsaved) { it.pageId <= 0L || it.pageId in pageIds }
}
