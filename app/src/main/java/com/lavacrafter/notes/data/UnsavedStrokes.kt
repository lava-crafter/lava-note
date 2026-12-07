// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.util.Log
import com.lavacrafter.notes.manager.Stroke
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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
 * After a failure only the timer and [retry] write; new batches just queue. An attempt can cost
 * a rebuild of the page store, too much for every stroke.
 */
internal class UnsavedStrokes(
    private val scope: CoroutineScope,
    /** Whether the branch is still on disk; what is left for a deleted note or branch is dropped. */
    private val branchExists: (noteId: Long, branchId: String) -> Boolean,
    private val firstRetryMillis: Long = 2_000L,
    private val lastRetryMillis: Long = 30_000L,
    private val write: suspend (noteId: Long, mutations: List<BranchNoteMutation>) -> Unit,
) {
    private class Batch(val mutations: List<BranchNoteMutation>) {
        var attempted = false
    }

    private class Note {
        val writing = Mutex()
        val branches = LinkedHashMap<String, ArrayDeque<Batch>>()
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
        add(noteId, mutations)
        if (noteId in failing.value) {
            startRetrying(noteId, firstRetryMillis)
            throw UnsavedStrokesException()
        }
        retry(noteId)
    }

    /** For a caller that is being torn down and cannot wait. */
    fun saveLater(noteId: Long, mutations: List<BranchNoteMutation>) {
        if (mutations.isEmpty()) return
        add(noteId, mutations)
        startRetrying(noteId, 0L)
    }

    /** Writes what is left of [noteId] now; throws [UnsavedStrokesException] if some of it still is not saved. */
    suspend fun retry(noteId: Long) {
        // The batch belongs to this queue now, not to whoever asked: their cancellation must not stop its write.
        withContext(NonCancellable) {
            try {
                writeAll(noteId)
            } catch (failure: UnsavedStrokesException) {
                startRetrying(noteId, firstRetryMillis)
                throw failure
            }
        }
    }

    fun hasUnsaved(noteId: Long): Boolean = synchronized(lock) { notes[noteId]?.branches?.isNotEmpty() == true }

    /** What is not on disk yet, oldest first. A read takes this before it reads the disk, see [withUnsaved]. */
    fun of(noteId: Long, branchId: String): List<BranchNoteMutation> = synchronized(lock) {
        notes[noteId]?.branches?.get(branchId)?.flatMap(Batch::mutations).orEmpty()
    }

    fun drop(noteId: Long, branchId: String) {
        synchronized(lock) {
            notes[noteId]?.branches?.remove(branchId)
            updateFailingLocked(noteId, failed = false)
        }
    }

    fun drop(noteId: Long) {
        synchronized(lock) {
            notes[noteId]?.branches?.clear()
            updateFailingLocked(noteId, failed = false)
        }
    }

    private fun add(noteId: Long, mutations: List<BranchNoteMutation>) {
        synchronized(lock) {
            val note = notes.getOrPut(noteId, ::Note)
            mutations.groupBy(BranchNoteMutation::branchId).forEach { (branchId, batch) ->
                note.branches.getOrPut(branchId) { ArrayDeque() }.addLast(Batch(batch))
            }
        }
    }

    private suspend fun writeAll(noteId: Long) {
        val note = synchronized(lock) { notes[noteId] } ?: return
        note.writing.withLock {
            var failure: Throwable? = null
            val branchIds = synchronized(lock) { note.branches.keys.toList() }
            branchIds.forEach { branchId ->
                try {
                    writeBranch(noteId, note, branchId)
                } catch (error: Throwable) {
                    Log.e(TAG, "Strokes not saved noteId=$noteId branchId=$branchId", error)
                    failure?.let { if (it !== error) it.addSuppressed(error) } ?: run { failure = error }
                }
            }
            synchronized(lock) { updateFailingLocked(noteId, failed = failure != null) }
            failure?.let { throw UnsavedStrokesException(it) }
        }
    }

    private suspend fun writeBranch(noteId: Long, note: Note, branchId: String) {
        while (true) {
            val batch = synchronized(lock) { note.branches[branchId]?.firstOrNull() } ?: return
            if (batch.attempted && !branchExists(noteId, branchId)) {
                Log.w(TAG, "Dropping unsaved strokes of a deleted branch noteId=$noteId branchId=$branchId")
                drop(noteId, branchId)
                return
            }
            batch.attempted = true
            write(noteId, batch.mutations)
            synchronized(lock) {
                // A drop may have emptied the queue meanwhile.
                val queue = note.branches[branchId]
                if (queue?.firstOrNull() === batch) {
                    queue.removeFirst()
                    if (queue.isEmpty()) note.branches.remove(branchId)
                }
            }
        }
    }

    /** A note stays failing until nothing of it is left; only a failed write makes it failing. */
    private fun updateFailingLocked(noteId: Long, failed: Boolean) {
        if (notes[noteId]?.branches.isNullOrEmpty()) failing.update { it - noteId }
        else if (failed) failing.update { it + noteId }
    }

    private fun startRetrying(noteId: Long, initialDelayMillis: Long) {
        synchronized(lock) {
            val note = notes[noteId] ?: return
            if (note.retry != null) return
            note.retry = scope.launch {
                var wait = initialDelayMillis
                while (true) {
                    delay(wait)
                    try {
                        writeAll(noteId)
                    } catch (_: UnsavedStrokesException) {
                        // Logged where it failed.
                    }
                    // Decided together with a new batch's check for a running retry: one or the other sees it.
                    val done = synchronized(lock) {
                        note.branches.isEmpty().also { if (it) note.retry = null }
                    }
                    if (done) return@launch
                    wait = (wait * 2).coerceIn(firstRetryMillis, lastRetryMillis)
                }
            }
        }
    }

    private companion object {
        const val TAG = "UnsavedStrokes"
    }
}

/**
 * The page with [unsaved] applied, as it will read once they are saved. Take [unsaved] before reading the
 * page: a batch saved in between is then applied twice, which changes nothing, rather than missed.
 */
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
