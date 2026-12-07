// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.util.AtomicFile
import android.util.Log
import com.lavacrafter.notes.references.ObjectIdentity
import com.lavacrafter.notes.references.ObjectKinds
import com.lavacrafter.notes.references.TargetLifecycle
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf

@Serializable
internal data class LocalActiveBranchSnapshot(
    val version: Int = 1,
    /** Note UUID to branch ID. */
    val branchIds: Map<String, String> = emptyMap(),
)

/**
 * The branch each note is on, on this device: one small [file] for all notes, kept out of backups
 * and note copies. A note without an entry uses the `activeBranchId` in its `branches.bin`.
 *
 * Losing an entry only changes which branch a note opens on, so a file that cannot be read counts as
 * empty. A failed write is logged and deletes the file, whose old entries would override the newer
 * registries after a restart; the values still hold until the process ends. One instance per [file],
 * because it keeps the entries in memory. Does file I/O on the calling thread.
 */
@OptIn(ExperimentalSerializationApi::class)
class LocalActiveBranches(
    private val file: File,
    /** The UUID of the note with a local ID; null when there is no such note. */
    private val noteUuid: suspend (Long) -> String?,
) : TargetLifecycle {
    private val snapshots = RecoverableCompressedSnapshotStore(ProtoBuf)
    private val uuids = ConcurrentHashMap<Long, String>()

    /** Guards [entries] and [unsaved], and orders the file's writes. */
    private val lock = Any()
    private var entries: Map<String, String>? = null
    private var unsaved = false

    suspend fun get(noteId: Long): String? {
        val uuid = uuidOf(noteId) ?: return null
        return synchronized(lock) { loaded()[uuid] }
    }

    /** Writes nothing when [branchId] is already recorded. */
    suspend fun set(noteId: Long, branchId: String) {
        val uuid = uuidOf(noteId) ?: return
        synchronized(lock) { if (loaded()[uuid] != branchId || unsaved) save(loaded() + (uuid to branchId)) }
    }

    /** Drops a permanently deleted note's entry: a backup restored later can bring the same UUID back. */
    override suspend fun invalidate(target: ObjectIdentity) = invalidateAll(listOf(target))

    /** At most one write, however many [targets]. */
    override suspend fun invalidateAll(targets: List<ObjectIdentity>) {
        val removed = targets.filter { it.kind == ObjectKinds.NOTE }.mapTo(HashSet()) { it.id }
        if (removed.isEmpty()) return
        uuids.values.removeAll(removed)
        synchronized(lock) { if (loaded().keys.any { it in removed }) save(loaded() - removed) }
    }

    /** A note's UUID never changes, so each is looked up once. */
    private suspend fun uuidOf(noteId: Long): String? =
        uuids[noteId] ?: noteUuid(noteId)?.also { uuids[noteId] = it }

    private fun loaded(): Map<String, String> = entries ?: read().also { entries = it }

    private fun read(): Map<String, String> = try {
        val result = snapshots.read(file, LocalActiveBranchSnapshot.serializer(), LocalActiveBranchSnapshot::version, setOf(1))
        when (result) {
            is SnapshotReadResult.Present -> result.value.branchIds
            SnapshotReadResult.Missing -> emptyMap()
            else -> emptyMap<String, String>().also { Log.w(TAG, "Ignoring unreadable ${file.name}: $result") }
        }
    } catch (failure: IOException) {
        Log.w(TAG, "Cannot read ${file.name}", failure)
        emptyMap()
    }

    private fun save(updated: Map<String, String>) {
        entries = updated
        unsaved = true
        try {
            snapshots.write(file, LocalActiveBranchSnapshot.serializer(), LocalActiveBranchSnapshot(branchIds = updated))
            unsaved = false
        } catch (failure: IOException) {
            Log.w(TAG, "Cannot write ${file.name}", failure)
            AtomicFile(file).delete()
        }
    }

    companion object {
        private const val TAG = "LocalActiveBranches"
        const val FILE_NAME = "active_branches.bin"
    }
}
