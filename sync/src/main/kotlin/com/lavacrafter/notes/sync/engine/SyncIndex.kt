// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.engine

import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.model.ObjectRecord
import com.lavacrafter.notes.sync.model.VersionVector
import com.lavacrafter.notes.sync.state.SyncStateStore

/**
 * This replica's index of object versions. The app reports each local change here after writing
 * it; every change, local or received, becomes a new entry with the next sequence number.
 *
 * Not thread-safe: use it from the thread that runs the session, or while no session runs (see
 * [SyncSession.recordLocalChange] and [StreamSyncRunner.notifyLocalChange]).
 */
class SyncIndex(
    private val state: SyncStateStore,
    private val deviceId: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    /** Records that [key] now has [content] (null: deleted). Does nothing if the content is unchanged. */
    fun recordLocalChange(key: ObjectKey, content: ByteArray?) {
        recordLocalHash(key, content?.let(ContentHash::of), content?.size?.toLong() ?: 0L)
    }

    /** [recordLocalChange] by hash and size, for content the caller has already hashed. */
    fun recordLocalHash(key: ObjectKey, hash: ContentHash?, size: Long) {
        val current = state.localRecord(key)
        if (current == null && hash == null) return
        if (current != null && current.hash == hash) return
        val version = (current?.version ?: VersionVector.EMPTY).increment(state.instanceId)
        put(key, version, hash, size, clock(), deviceId)
    }

    /**
     * Brings the index up to date with everything the repository holds: [current] maps every
     * existing object to its hash and size. Objects the index knows but [current] lacks are
     * recorded as deleted. One [SyncStateStore.transaction].
     */
    fun scan(current: Map<ObjectKey, Pair<ContentHash, Long>>): Unit = state.transaction {
        for ((key, value) in current.entries.sortedBy { it.key }) recordLocalHash(key, value.first, value.second)
        val known = state.localRecordsAfter(0).filter { !it.deleted && it.key !in current }
        for (record in known) recordLocalHash(record.key, null, 0)
    }

    internal fun put(key: ObjectKey, version: VersionVector, hash: ContentHash?, size: Long, atMillis: Long, by: String) {
        state.putLocalRecord(
            ObjectRecord(
                key = key,
                version = version,
                hash = hash,
                size = if (hash == null) 0 else size,
                sequence = state.localSequence + 1,
                modifiedAtMillis = atMillis,
                modifiedBy = by,
            ),
        )
    }

    internal fun now(): Long = clock()
}
