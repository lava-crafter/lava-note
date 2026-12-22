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

    /**
     * [recordLocalChange] by hash and size, for content the caller has already hashed. [atMillis] is
     * when the change was made, which decides between two devices' versions: pass it when the change
     * is recorded later than that.
     */
    fun recordLocalHash(key: ObjectKey, hash: ContentHash?, size: Long, atMillis: Long = clock()) {
        val current = state.localRecord(key)
        if (current == null && hash == null) return
        if (current != null && current.hash == hash) return
        val version = (current?.version ?: VersionVector.EMPTY).increment(state.instanceId)
        put(key, version, hash, size, atMillis, deviceId)
    }

    /**
     * Brings the index up to date with the part of the repository that [covers] accepts: [current]
     * maps every object existing there to its hash and size. Objects of that part which the index
     * knows but [current] lacks are recorded as deleted, and the peers then delete them too: leave
     * out of [covers] whatever was not looked at or could not be read. Entries outside it stay as
     * they are. A change found here counts as made at the time [changedAt] has for it, or else now. One
     * [SyncStateStore.transaction].
     */
    fun scan(
        current: Map<ObjectKey, Pair<ContentHash, Long>>,
        changedAt: Map<ObjectKey, Long>,
        covers: (ObjectKey) -> Boolean,
    ): Unit = state.transaction {
        current.keys.firstOrNull { !covers(it) }?.let { throw IllegalArgumentException("$it is outside the scan") }
        for ((key, value) in current.entries.sortedBy { it.key }) recordLocalHash(key, value.first, value.second, changedAt[key] ?: clock())
        val known = state.localRecordsAfter(0).filter { !it.deleted && it.key !in current && covers(it.key) }
        for (record in known) recordLocalHash(record.key, null, 0, changedAt[record.key] ?: clock())
    }

    fun scan(current: Map<ObjectKey, Pair<ContentHash, Long>>, covers: (ObjectKey) -> Boolean) = scan(current, emptyMap(), covers)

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
