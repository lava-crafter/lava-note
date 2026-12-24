// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.sync

import android.util.Log
import com.lavacrafter.notes.connect.SyncObjectType
import com.lavacrafter.notes.sync.engine.MergeOutcome
import com.lavacrafter.notes.sync.engine.MergeRequest
import com.lavacrafter.notes.sync.engine.WriteResult
import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.task.TaskLibraryCodec
import com.lavacrafter.notes.sync.task.TaskLibraryConflict
import com.lavacrafter.notes.sync.task.TaskLibraryFormatException
import com.lavacrafter.notes.sync.task.TaskLibraryObject
import com.lavacrafter.notes.sync.task.mergeTaskLibraries
import com.lavacrafter.notes.tasks.domain.TaskDefaults
import com.lavacrafter.notes.tasks.domain.TaskRepository
import com.lavacrafter.notes.tasks.domain.TaskSnapshot
import com.lavacrafter.notes.tasks.domain.TaskStore
import kotlinx.coroutines.runBlocking

/**
 * The task library as the one object of its type. It always exists, so a deletion from another device is never
 * applied. Whatever does not pass the app's own rules is left for a later session.
 *
 * [onConflicts] gets the texts that lost in a merge, once its result is in place. A session that ends right
 * after can merge the same versions again and report them again. [onGlobalBoardReplaced] gets the old and the new ID
 * when a write gave the board of all tasks another one, for what this device keeps about it elsewhere.
 */
class TaskLibrarySyncType(
    private val store: TaskStore,
    private val onGlobalBoardReplaced: (from: String, to: String) -> Unit = { _, _ -> },
    private val onConflicts: (List<TaskLibraryConflict>) -> Unit = {},
) : SyncObjectType {
    override val type: String = TaskLibraryObject.TYPE

    /** The conflicts of the last merge, until [write] gets its result. */
    private var pending: Pair<ContentHash, List<TaskLibraryConflict>>? = null

    override fun inventory(): Map<ObjectKey, Pair<ContentHash, Long>> {
        val content = content(runBlocking { store.snapshot() })
        return mapOf(TaskLibraryObject.KEY to (ContentHash.of(content) to content.size.toLong()))
    }

    override fun supports(key: ObjectKey): Boolean = key == TaskLibraryObject.KEY

    override fun read(key: ObjectKey, hash: ContentHash): ByteArray? =
        if (supports(key)) content(runBlocking { store.snapshot() }).takeIf(hash::matches) else null

    override fun write(key: ObjectKey, expected: ContentHash?, content: ByteArray?): WriteResult {
        if (!supports(key) || content == null) return WriteResult.DEFERRED
        val library = decode(content) ?: return WriteResult.DEFERRED
        var globalBoard: Pair<String, String>? = null
        val result = runBlocking {
            store.transaction { before ->
                if (expected == null || !expected.matches(content(before))) return@transaction before to WriteResult.STALE
                val after = checked(library, before, content) ?: return@transaction before to WriteResult.DEFERRED
                globalBoard = before.roles.globalBoardId to after.roles.globalBoardId
                after to WriteResult.WRITTEN
            }
        }
        globalBoard?.let { (from, to) -> if (result == WriteResult.WRITTEN && from != to) onGlobalBoardReplaced(from, to) }
        val merged = pending
        pending = null
        if (result == WriteResult.WRITTEN && merged != null && merged.first.matches(content)) report(merged.second)
        return result
    }

    override fun merge(request: MergeRequest): MergeOutcome {
        pending = null
        val local = request.local.content?.let(::valid)
        val remote = request.remote.content?.let(::valid)
        if (local == null || remote == null) return MergeOutcome.Deferred
        val ancestor = request.ancestor
        // Devices that never met have at least what every installation starts with in common.
        val base = if (ancestor == null) TaskDefaults.snapshot().toSyncObject() else valid(ancestor) ?: return MergeOutcome.Deferred
        val result = try {
            mergeTaskLibraries(base, local, remote, request.preferLocal)
        } catch (e: IllegalArgumentException) {
            // A failure here would end the session, and with it the sync of everything else.
            refused(e)
            return MergeOutcome.Deferred
        } catch (e: NoSuchElementException) {
            refused(e)
            return MergeOutcome.Deferred
        }
        val content = TaskLibraryCodec.encode(result.library)
        // write() checks again, with what this device has then.
        if (checked(result.library, TaskDefaults.snapshot(), content) == null) return MergeOutcome.Deferred
        // The engine does not write what is there already.
        if (content.contentEquals(request.local.content)) report(result.conflicts) else pending = ContentHash.of(content) to result.conflicts
        return MergeOutcome.Merged(content)
    }

    private fun report(conflicts: List<TaskLibraryConflict>) {
        if (conflicts.isNotEmpty()) onConflicts(conflicts)
    }

    private fun content(snapshot: TaskSnapshot): ByteArray = TaskLibraryCodec.encode(snapshot.toSyncObject())

    private fun decode(content: ByteArray): TaskLibraryObject? = try {
        TaskLibraryCodec.decode(content)
    } catch (e: TaskLibraryFormatException) {
        Log.w(TAG, "task library not taken: ${e.message}")
        null
    }

    /** The merge expects libraries without contradictions, and what comes from another device can have some. */
    private fun valid(content: ByteArray): TaskLibraryObject? =
        decode(content)?.takeIf { checked(it, TaskDefaults.snapshot(), content) != null }

    /**
     * [library] as this app stores it, or null if the app would not accept it or would encode it differently:
     * then the next scan would take it for a change made here and send it back.
     */
    private fun checked(library: TaskLibraryObject, current: TaskSnapshot, content: ByteArray): TaskSnapshot? = try {
        library.toSnapshot(current).also { snapshot ->
            TaskRepository.validate(snapshot)
            require(content(snapshot).contentEquals(content)) { "stored differently" }
        }
    } catch (e: IllegalArgumentException) {
        refused(e)
    } catch (e: NoSuchElementException) {
        refused(e)
    }

    private fun refused(e: Exception): TaskSnapshot? {
        Log.w(TAG, "task library refused: ${e.message}")
        return null
    }

    private companion object {
        const val TAG = "TaskLibrarySync"
    }
}
