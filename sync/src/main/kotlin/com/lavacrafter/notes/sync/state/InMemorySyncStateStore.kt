// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.state

import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.model.ObjectRecord
import java.util.TreeMap

/**
 * A [SyncStateStore] in memory. Ancestor content is stored once per hash and shared between peers;
 * content no ancestor refers to any more is dropped.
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
        val ancestors = HashMap<ObjectKey, ContentHash?>()
    }

    override var localSequence: Long = 0
        private set

    override fun localRecord(key: ObjectKey): ObjectRecord? = local[key]

    override fun localRecordsAfter(sequence: Long): List<ObjectRecord> =
        localBySequence.tailMap(sequence, false).values.map { local.getValue(it) }

    override fun putLocalRecord(record: ObjectRecord) {
        require(record.sequence == localSequence + 1) { "expected sequence ${localSequence + 1}, got ${record.sequence}" }
        local.put(record.key, record)?.let { localBySequence.remove(it.sequence) }
        localBySequence[record.sequence] = record.key
        localSequence = record.sequence
    }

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
            data.records[record.key] = record
        }
        data.state = data.state.copy(sequence = sequence)
    }

    override fun ancestor(deviceId: String, key: ObjectKey): Ancestor? {
        val ancestors = peers[deviceId]?.ancestors ?: return null
        if (!ancestors.containsKey(key)) return null
        val hash = ancestors[key] ?: return Ancestor(null, null)
        return Ancestor(hash, contents.getValue(hash).copyOf())
    }

    override fun putAncestor(deviceId: String, key: ObjectKey, ancestor: Ancestor) {
        val data = peers[deviceId] ?: error("unknown peer $deviceId")
        if (ancestor.hash != null) contents.getOrPut(ancestor.hash) { ancestor.content!!.copyOf() }
        data.ancestors[key] = ancestor.hash
        dropUnreferencedContent()
    }

    /** Number of distinct ancestor contents held; for tests. */
    val storedAncestorContents: Int get() = contents.size

    private fun dropUnreferencedContent() {
        val referenced = peers.values.flatMapTo(HashSet()) { it.ancestors.values.filterNotNull() }
        contents.keys.retainAll(referenced)
    }
}
