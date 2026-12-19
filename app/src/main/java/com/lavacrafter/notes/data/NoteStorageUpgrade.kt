// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The storage format marker: present once every branch of every note on the device is in the final
 * format (see `docs/storage-format.md`, One-time upgrade). It holds the format generation as text.
 */
class NoteStorageFormat(private val file: File) {
    constructor(fileStore: NoteContentFileStore) : this(fileStore.storageFormatFile())

    fun isFinal(): Boolean = generation() >= FINAL_GENERATION

    private fun generation(): Int = try {
        if (file.isFile) file.readText().trim().toIntOrNull() ?: 0 else 0
    } catch (failure: IOException) {
        0
    }

    /** Written to a new file, fsynced, renamed over the marker, and its directory fsynced. */
    fun markFinal() {
        val directory = requireNotNull(file.absoluteFile.parentFile)
        directory.mkdirs()
        val staging = File(directory, "${file.name}.new")
        FileOutputStream(staging).use { output ->
            output.write(FINAL_GENERATION.toString().toByteArray(Charsets.US_ASCII))
            output.fd.sync()
        }
        if (!staging.renameTo(file)) throw IOException("Unable to write $file")
        fsyncDirectory(directory)
    }

    /** Before notes of an older format arrive (an older backup): the upgrade must run again. */
    fun clear() {
        // No marker, perhaps not even its directory: nothing to make durable.
        if (!file.exists()) return
        if (!file.delete()) throw IOException("Unable to clear $file")
        file.absoluteFile.parentFile?.let(::fsyncDirectory)
    }

    companion object {
        const val FINAL_GENERATION = 1
    }
}

/** A branch that [NoteStorageUpgrade] could not bring to the final format, and why. */
data class BranchUpgradeFailure(val noteId: Long, val branchId: String, val reason: String)

/**
 * Brings every branch of every note, trashed ones included, to the final storage format
 * ([NoteContentRepository.upgradeBranchToFinalFormat]), then checks them all again: a branch copied
 * from one not yet upgraded is upgraded in the next round. When every branch passes the check
 * the marker ([NoteStorageFormat]) is written; until then the app keeps reading the older formats,
 * as it does without the upgrade, and a branch that failed is tried again by the next [run].
 * A device with the marker skips it all.
 */
class NoteStorageUpgrade(
    private val format: NoteStorageFormat,
    private val noteIds: suspend () -> List<Long>,
    private val branchIds: suspend (noteId: Long) -> List<String>,
    private val upgradeBranch: suspend (noteId: Long, branchId: String) -> List<String>,
    private val checkBranch: suspend (noteId: Long, branchId: String) -> List<String>,
    private val noteExists: (noteId: Long) -> Boolean,
) {
    constructor(
        repository: NoteContentRepository,
        fileStore: NoteContentFileStore,
        noteIds: suspend () -> List<Long>,
        pageGapPx: Float,
    ) : this(
        format = NoteStorageFormat(fileStore),
        noteIds = noteIds,
        branchIds = { noteId -> repository.loadNoteBranches(noteId).map(NoteBranchMeta::branchId) },
        upgradeBranch = { noteId, branchId -> repository.upgradeBranchToFinalFormat(noteId, branchId, pageGapPx) },
        checkBranch = { noteId, branchId -> repository.finalFormatProblems(noteId, branchId, pageGapPx) },
        noteExists = { noteId -> fileStore.noteDir(noteId).isDirectory },
    )

    private val running = Mutex()
    private val failuresFlow = MutableStateFlow<List<BranchUpgradeFailure>>(emptyList())

    /** The branches the last [run] left behind; empty once it passed, or before any run. */
    val failures: StateFlow<List<BranchUpgradeFailure>> = failuresFlow.asStateFlow()

    fun acknowledgeFailures() {
        failuresFlow.value = emptyList()
    }

    /**
     * One run at a time; a second caller waits for the first. [force] runs on a device with the marker
     * too: after notes of an older format were imported, which a run that started before the import
     * may have marked final without seeing. A forced run that leaves a branch behind removes the marker.
     */
    suspend fun run(force: Boolean = false): List<BranchUpgradeFailure> = running.withLock {
        if (!force && format.isFinal()) return@withLock emptyList<BranchUpgradeFailure>().also { failuresFlow.value = it }
        val started = System.nanoTime()
        var failures: Map<Pair<Long, String>, String> = emptyMap()
        var pending: List<Pair<Long, String>> = allBranches()
        var upgraded = 0
        for (round in 1..MAX_ROUNDS) {
            pending.forEach { (noteId, branchId) ->
                attempt(noteId, branchId) { upgradeBranch(noteId, branchId) }
                upgraded++
            }
            // Every branch again, those copied meanwhile too: only this pass decides.
            failures = allBranches().mapNotNull { (noteId, branchId) ->
                attempt(noteId, branchId) { checkBranch(noteId, branchId) }?.let { (noteId to branchId) to it }
            }.toMap()
            if (failures.isEmpty()) break
            pending = failures.keys.toList()
        }
        val result = failures.map { (branch, reason) -> BranchUpgradeFailure(branch.first, branch.second, reason) }
        if (result.isEmpty()) format.markFinal() else format.clear()
        Log.i(
            TAG,
            "Storage upgrade upgraded=$upgraded failed=${result.size} final=${result.isEmpty()} " +
                "ms=${(System.nanoTime() - started) / 1_000_000}",
        )
        result.forEach { Log.w(TAG, "Branch not upgraded noteId=${it.noteId} branchId=${it.branchId}: ${it.reason}") }
        failuresFlow.value = result
        result
    }

    private suspend fun allBranches(): List<Pair<Long, String>> = noteIds().filter(noteExists).flatMap { noteId ->
        try {
            branchIds(noteId).map { noteId to it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // Its branches are unknown: the check below reports the note, and no marker is written.
            listOf(noteId to UNKNOWN_BRANCHES)
        }
    }

    /** Null when [step] finds nothing wrong; otherwise what it found, or why it failed. */
    private suspend fun attempt(noteId: Long, branchId: String, step: suspend () -> List<String>): String? {
        if (branchId == UNKNOWN_BRANCHES) return "branch list unreadable"
        if (!noteExists(noteId)) return null
        return try {
            step().takeIf { it.isNotEmpty() }?.joinToString("; ")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w(TAG, "Upgrade step failed noteId=$noteId branchId=$branchId", failure)
            "${failure.javaClass.simpleName}: ${failure.message}"
        }
    }

    private companion object {
        const val TAG = "NoteStorageUpgrade"
        const val MAX_ROUNDS = 3
        const val UNKNOWN_BRANCHES = "\u0000unknown"
    }
}
