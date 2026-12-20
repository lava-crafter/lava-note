// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.state

import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.model.ObjectRecord

/** What this replica remembers about one peer device. */
data class PeerState(
    /** The peer's instance ID when its index was last received. */
    val instanceId: Long,
    /** The peer's index ID that [sequence] refers to. */
    val indexId: Long,
    /** The highest sequence of the peer's index received so far. */
    val sequence: Long,
)

/**
 * The engine's persistent state: this replica's identity and index, and for each peer device its
 * progress, its index as last announced, and the common ancestor of every object shared with it.
 *
 * Every method is one atomic step: a crash between two calls must leave a state the engine can
 * resume from. Implementations need not be thread-safe: the session and the
 * [com.lavacrafter.notes.sync.engine.SyncIndex] use the store from one thread at a time.
 */
interface SyncStateStore {
    /** Random, regenerated whenever the local data may have gone back in time (restore, reinstall). */
    val instanceId: Long

    /** Identifies the numbering of [localSequence]; changes whenever the index is rebuilt. */
    val indexId: Long

    /** The sequence of the newest local index entry, 0 when the index is empty. */
    val localSequence: Long

    fun localRecord(key: ObjectKey): ObjectRecord?

    /** Local entries with a sequence above [sequence], in increasing sequence order. */
    fun localRecordsAfter(sequence: Long): List<ObjectRecord>

    /** Stores [record] as the local entry of its key. Its sequence must be [localSequence] + 1. */
    fun putLocalRecord(record: ObjectRecord)

    fun peer(deviceId: String): PeerState?

    fun peerRecord(deviceId: String, key: ObjectKey): ObjectRecord?

    fun peerRecords(deviceId: String): List<ObjectRecord>

    /**
     * Starts a new peer index: forgets the peer's entries and sets its state, at sequence 0.
     * With [keepAncestors] false also forgets the common ancestors shared with it.
     */
    fun resetPeer(deviceId: String, state: PeerState, keepAncestors: Boolean)

    /** Adds entries of the peer's index (in sequence order) and advances its sequence. */
    fun putPeerRecords(deviceId: String, records: List<ObjectRecord>)

    /** The common ancestor of [key] with the peer: the content both last agreed on, if known. */
    fun ancestor(deviceId: String, key: ObjectKey): Ancestor?

    fun putAncestor(deviceId: String, key: ObjectKey, ancestor: Ancestor)
}

/** A common ancestor: [content] is null for a deleted object, and then [hash] is null too. */
class Ancestor(val hash: ContentHash?, val content: ByteArray?) {
    init {
        require((hash == null) == (content == null)) { "an ancestor has both hash and content, or neither" }
    }
}
