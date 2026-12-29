// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.state

import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.model.ObjectRecord
import com.lavacrafter.notes.sync.model.VersionVector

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
 * resume from. [transaction] joins several steps into one. Implementations need not be
 * thread-safe: the session and the [com.lavacrafter.notes.sync.engine.SyncIndex] use the store from
 * one thread at a time.
 *
 * The state must never go back in time once a peer may have seen it. A durable implementation
 * therefore makes every step durable before it returns (the session sends a frame only after the
 * step that produced it), and wherever the state could come back older than what a peer saw (a
 * restored backup, a lost or rebuilt database, data copied to another device) it starts over
 * with a new [instanceId] and [indexId] and nothing else. Clearing the local entries while keeping
 * the [instanceId] is never allowed: versions counted again from 1 would repeat versions that peers
 * already hold, for different content.
 */
interface SyncStateStore {
    /** Random, regenerated whenever the local data may have gone back in time (restore, reinstall). */
    val instanceId: Long

    /**
     * Identifies the numbering of [localSequence]; changes whenever the index is rebuilt. A rebuild
     * that keeps [instanceId] must keep every entry's version and only renumber the entries.
     */
    val indexId: Long

    /** The sequence of the newest local index entry, 0 when the index is empty. */
    val localSequence: Long

    fun localRecord(key: ObjectKey): ObjectRecord?

    /** Local entries with a sequence above [sequence], in increasing sequence order. */
    fun localRecordsAfter(sequence: Long): List<ObjectRecord>

    /** Stores [record] as the local entry of its key. Its sequence must be [localSequence] + 1. */
    fun putLocalRecord(record: ObjectRecord)

    /** The device IDs of every peer this store remembers something about. */
    fun peerIds(): Set<String>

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

    /**
     * The common ancestor of [key] with the peer, if known: the content both last agreed on, or the
     * peer's version this side merged since.
     */
    fun ancestor(deviceId: String, key: ObjectKey): Ancestor?

    /**
     * Whether [ancestor] would return an ancestor with [version] and [hash] (null: a deletion). The session asks
     * this for every key both sides agree on, so a durable implementation should answer without
     * reading the content; it may then answer true for content that [ancestor] later finds damaged.
     */
    fun hasAncestor(deviceId: String, key: ObjectKey, hash: ContentHash?, version: VersionVector): Boolean =
        ancestor(deviceId, key)?.let { it.hash == hash && it.version == version } ?: false

    fun putAncestor(deviceId: String, key: ObjectKey, ancestor: Ancestor)

    /** Forgets the common ancestor of [key]: the next merge has none. Does nothing where there is none. */
    fun removeAncestor(deviceId: String, key: ObjectKey)

    /**
     * Forgets the peer: its state, its entries and the common ancestors shared with it, for a
     * device that was removed. The next session with it starts from nothing.
     */
    fun forgetPeer(deviceId: String)

    /**
     * Runs [block] as one atomic step: when it returns, everything it wrote is stored (durably, in
     * a durable implementation); when it throws, nothing it wrote is kept. A call inside another
     * joins the outer one, and its writes are kept or dropped with the outer block; an exception the
     * outer block catches does not undo them.
     */
    fun <T> transaction(block: () -> T): T
}

/**
 * A common ancestor: [content] is null for a deleted object, and then [hash] is null too. [version] is the
 * object's version with that content.
 */
class Ancestor(val hash: ContentHash?, val content: ByteArray?, val version: VersionVector) {
    init {
        require((hash == null) == (content == null)) { "an ancestor has both hash and content, or neither" }
    }
}
