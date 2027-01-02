// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.state

import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.model.ObjectRecord
import com.lavacrafter.notes.sync.model.VersionVector
import java.util.TreeMap

/**
 * A [SyncStateStore] in memory. Ancestor content is stored once per hash and shared between peers;
 * content no ancestor refers to any more is dropped. A [transaction] that throws restores a copy
 * of the state taken when it began, so each one costs time in proportion to the state's size.
 */
class InMemorySyncStateStore(
    override val instanceId: Long,
    override val indexId: Long,
) : SyncStateStore {

    private val local = HashMap<ObjectKey, ObjectRecord>()
    private val localBySequence = TreeMap<Long, ObjectKey>()
    private val peers = HashMap<String, PeerData>()
    private val contents = HashMap<ContentHash, ByteArray>()

    private class PeerData(var state: PeerState) {
        val records = HashMap<ObjectKey, ObjectRecord>()
        val ancestors = HashMap<ObjectKey, Pair<ContentHash?, VersionVector>>()

        fun copy() = PeerData(state).also {
            it.records.putAll(records)
            it.ancestors.putAll(ancestors)
        }
    }

    override var localSequence: Long = 0
        private set

    private var transactionDepth = 0

    override fun localRecord(key: ObjectKey): ObjectRecord? = local[key]

    override fun localRecordsAfter(sequence: Long): List<ObjectRecord> =
        localBySequence.tailMap(sequence, false).values.map { local.getValue(it) }

    override fun putLocalRecord(record: ObjectRecord) {
        require(record.sequence == localSequence + 1) { "expected sequence ${localSequence + 1}, got ${record.sequence}" }
        local.put(record.key, record)?.let { localBySequence.remove(it.sequence) }
        localBySequence[record.sequence] = record.key
        localSequence = record.sequence
    }

    override fun peerIds(): Set<String> = peers.keys.toSet()

    override fun peer(deviceId: String): PeerState? = peers[deviceId]?.state

    override fun peerRecord(deviceId: String, key: ObjectKey): ObjectRecord? = peers[deviceId]?.records?.get(key)

    override fun peerRecords(deviceId: String): List<ObjectRecord> = peers[deviceId]?.records?.values?.toList().orEmpty()

    override fun resetPeer(deviceId: String, state: PeerState, keepAncestors: Boolean) {
        val old = peers[deviceId]
        val data = PeerData(state.copy(sequence = 0))
        if (keepAncestors && old != null) data.ancestors.putAll(old.ancestors)
        peers[deviceId] = data
        if (!keepAncestors) dropUnreferencedContent()
    }

    override fun putPeerRecords(deviceId: String, records: List<ObjectRecord>) {
        val data = peers[deviceId] ?: error("unknown peer $deviceId")
        var sequence = data.state.sequence
        for (record in records) {
            require(record.sequence > sequence) { "peer records must come in increasing sequence order" }
            sequence = record.sequence
        }
        for (record in records) data.records[record.key] = record
        data.state = data.state.copy(sequence = sequence)
    }

    override fun ancestor(deviceId: String, key: ObjectKey): Ancestor? {
        val (hash, version) = peers[deviceId]?.ancestors?.get(key) ?: return null
        return Ancestor(hash, hash?.let { contents.getValue(it).copyOf() }, version)
    }

    override fun removeAncestor(deviceId: String, key: ObjectKey) {
        peers[deviceId]?.ancestors?.remove(key)
        dropUnreferencedContent()
    }

    override fun putAncestor(deviceId: String, key: ObjectKey, ancestor: Ancestor) {
        val data = peers[deviceId] ?: error("unknown peer $deviceId")
        if (ancestor.hash != null) contents.getOrPut(ancestor.hash) { ancestor.content!!.copyOf() }
        data.ancestors[key] = ancestor.hash to ancestor.version
        dropUnreferencedContent()
    }

    override fun forgetPeer(deviceId: String) {
        peers.remove(deviceId)
        dropUnreferencedContent()
    }

    override fun <T> transaction(block: () -> T): T {
        if (transactionDepth > 0) return block()
        // Records and contents are never changed in place, so shallow copies are enough.
        val savedLocal = HashMap(local)
        val savedBySequence = TreeMap(localBySequence)
        val savedPeers = peers.mapValuesTo(HashMap()) { it.value.copy() }
        val savedContents = HashMap(contents)
        val savedSequence = localSequence
        transactionDepth = 1
        try {
            return block()
        } catch (e: Throwable) {
            local.clear()
            local.putAll(savedLocal)
            localBySequence.clear()
            localBySequence.putAll(savedBySequence)
            peers.clear()
            peers.putAll(savedPeers)
            contents.clear()
            contents.putAll(savedContents)
            localSequence = savedSequence
            throw e
        } finally {
            transactionDepth = 0
        }
    }

    /** Number of distinct ancestor contents held; for tests. */
    val storedAncestorContents: Int get() = contents.size

    private fun dropUnreferencedContent() {
        val referenced = peers.values.flatMapTo(HashSet()) { it.ancestors.values.mapNotNull { (hash) -> hash } }
        contents.keys.retainAll(referenced)
    }
}
