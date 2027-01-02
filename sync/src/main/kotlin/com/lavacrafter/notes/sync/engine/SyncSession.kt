// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.engine

import com.lavacrafter.notes.sync.asset.AssetRef
import com.lavacrafter.notes.sync.asset.AssetTransfers
import com.lavacrafter.notes.sync.merge.TieBreak
import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.model.ObjectRecord
import com.lavacrafter.notes.sync.model.Ordering
import com.lavacrafter.notes.sync.state.Ancestor
import com.lavacrafter.notes.sync.state.PeerState
import com.lavacrafter.notes.sync.state.SyncStateStore
import com.lavacrafter.notes.sync.wire.AssetData
import com.lavacrafter.notes.sync.wire.AssetDataBody
import com.lavacrafter.notes.sync.wire.AssetRequest
import com.lavacrafter.notes.sync.wire.AssetRequestBody
import com.lavacrafter.notes.sync.wire.Close
import com.lavacrafter.notes.sync.wire.CloseBody
import com.lavacrafter.notes.sync.wire.CloseCode
import com.lavacrafter.notes.sync.wire.Data
import com.lavacrafter.notes.sync.wire.DataBody
import com.lavacrafter.notes.sync.wire.Done
import com.lavacrafter.notes.sync.wire.DoneBody
import com.lavacrafter.notes.sync.wire.FrameBody
import com.lavacrafter.notes.sync.wire.FrameCodec
import com.lavacrafter.notes.sync.wire.Hello
import com.lavacrafter.notes.sync.wire.HelloBody
import com.lavacrafter.notes.sync.wire.IndexRequest
import com.lavacrafter.notes.sync.wire.IndexRequestBody
import com.lavacrafter.notes.sync.wire.IndexUpdate
import com.lavacrafter.notes.sync.wire.IndexUpdateBody
import com.lavacrafter.notes.sync.wire.MAX_ASSET_CHUNK_BYTES
import com.lavacrafter.notes.sync.wire.Request
import com.lavacrafter.notes.sync.wire.RequestBody
import com.lavacrafter.notes.sync.wire.SYNC_PROTOCOL_VERSION
import com.lavacrafter.notes.sync.wire.SyncProtocolException
import com.lavacrafter.notes.sync.wire.WireFrame
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.util.TreeSet

/** Limits of one session. The defaults keep every frame well under [FrameCodec.MAX_FRAME_BYTES]. */
data class SyncConfig(
    val maxRequestsInFlight: Int = 8,
    /**
     * Requests stop while the objects already requested add up to this many bytes, so that replies
     * held in memory stay bounded; one object of any size up to [maxObjectBytes] is always let through.
     */
    val maxBytesInFlight: Long = 16L shl 20,
    val chunkBytes: Int = 1 shl 20,
    /**
     * Objects larger than this are neither fetched nor served nor merged; they stay out of sync. Moving
     * one takes about three times its size in memory.
     */
    val maxObjectBytes: Long = 64L shl 20,
    val maxRecordsPerUpdate: Int = 256,
    val maxUpdateBytes: Int = 1 shl 20,
    /** Files are fetched in parts of this size, so many at a time: that much of one is in memory. */
    val assetChunkBytes: Int = 256 shl 10,
    val assetChunksInFlight: Int = 8,
) {
    init {
        require(maxRequestsInFlight > 0)
        require(maxBytesInFlight > 0)
        require(chunkBytes in 1..FrameCodec.MAX_FRAME_BYTES / 2)
        require(maxRecordsPerUpdate > 0)
        require(maxUpdateBytes in 1..FrameCodec.MAX_FRAME_BYTES / 2)
        require(assetChunkBytes in 1..MAX_ASSET_CHUNK_BYTES)
        require(assetChunksInFlight > 0)
    }
}

/** Counts of what one session did. */
data class SyncStats(
    var recordsSent: Int = 0,
    var recordsReceived: Int = 0,
    var resetsSent: Int = 0,
    var resetsReceived: Int = 0,
    var objectsFetched: Int = 0,
    var objectsServed: Int = 0,
    var merges: Int = 0,
)

/**
 * One sync session with one peer over one ordered, reliable byte stream, as a state machine: feed
 * it every frame the peer sends, send every frame it returns, in order. It never touches the stream and
 * is not thread-safe; [StreamSyncRunner] drives it over a real stream.
 *
 * The session announces this replica's index, takes the peer's, fetches newer versions by hash and
 * writes them through the [ObjectRepository]. Concurrent versions are merged by the side whose
 * device ID is smaller; the other side receives the result as an ordinary newer version. Both sides
 * then record the agreed content as the common ancestor for the next merge. The session ends when
 * both sides have nothing left to do and say so with matching [Done] frames.
 *
 * With [assets], once the objects are settled, it also fetches the files the notes refer to and lack.
 * Objects that change meanwhile go on being settled. Without, it has no files and wants none.
 *
 * The session, its [SyncIndex] and its [SyncStateStore] are used from one thread at a time. A local
 * change made while the session runs is recorded on that thread too, with [recordLocalChange] (or in
 * the index followed by [localChanged]); recording it from another thread could lose it.
 *
 * Each call that returns frames ([start], [receive], [recordLocalChange], [localChanged]) stores
 * its state changes in [SyncStateStore.transaction]s that all commit before it returns the frames,
 * so what the frames tell the peer (sequences, versions) is stored first. Handling the peer's frame
 * is one transaction, and settling each object (writing it and recording it in the index) is one
 * more. Do not call these inside an outer transaction, or the frames could reach the peer before
 * the state they describe is stored.
 *
 * Writing an object and recording it in the index are two steps, for the app and for the session. If
 * the process dies between them, or the call throws (an error of the repository or the state store),
 * the index no longer describes the one object being written, and it can stay out of sync until it
 * changes again. Bring the index up to date (for example with [SyncIndex.scan]) after the process
 * starts and after a call threw, before the next session.
 */
class SyncSession(
    private val deviceId: String,
    private val state: SyncStateStore,
    private val index: SyncIndex,
    private val repository: ObjectRepository,
    private val config: SyncConfig = SyncConfig(),
    /** The device the transport says is at the other end, if it knows; any other peer is refused. */
    private val expectedPeer: String? = null,
    /** The files, for this session only; [close] closes them. */
    private val assets: AssetTransfers? = null,
) : Closeable {
    enum class Status { NEW, HANDSHAKE, RUNNING, FINISHED, FAILED }

    var status: Status = Status.NEW
        private set

    /** Why the session failed, when [status] is [Status.FAILED]. */
    var failure: String? = null
        private set

    var peerDeviceId: String? = null
        private set

    val stats = SyncStats()

    /** Objects left out of sync in this session: deferred or not supported by the repository, or too large. */
    val deferredKeys: Set<ObjectKey> get() = deferred

    /** Files the notes here refer to and still lack, as far as this session looked. */
    val missingAssets: Set<AssetRef> get() = assets?.missing.orEmpty()

    /** Some of [missingAssets] were not fetched because the disk is too full. */
    val outOfSpace: Boolean get() = assets?.outOfSpace == true

    /**
     * This side has something the peer has not confirmed: local changes after the last index entry
     * the peer acknowledged, or, once finished, requests, keys or files still open. Files the peer did
     * not have do not count. Run another session.
     */
    val hasUnsentChanges: Boolean
        get() {
            if (assets?.unfinished == true) return true
            val confirmed = confirmedSequence ?: return (sentSequence ?: -1) < state.localSequence
            return confirmed < state.localSequence || inFlight.isNotEmpty() || waitingForSlot.isNotEmpty() || dirty.isNotEmpty()
        }

    /** Requests waiting for their reply, and the bytes they will bring. */
    internal val requestsInFlight: Int get() = inFlight.size
    internal val bytesInFlight: Long get() = inFlight.values.sumOf { it.remote.size }

    private enum class Purpose { APPLY, MERGE }

    private class Pending(
        val requestId: Long,
        val key: ObjectKey,
        val remote: ObjectRecord,
        val local: ObjectRecord?,
        val purpose: Purpose,
    ) {
        val buffer = ByteArrayOutputStream()
        var totalSize = -1L
    }

    private lateinit var peer: Hello
    private var out = ArrayList<WireFrame>()

    /** Local index entries up to this sequence have been checked against the peer's. */
    private var localSeen = 0L

    /** Local index entries up to this sequence have been sent; null until the peer asked. */
    private var sentSequence: Long? = null
    private var resetPending = false

    private val dirty = TreeSet<ObjectKey>()
    private val waitingForSlot = TreeSet<ObjectKey>()
    private val inFlight = HashMap<Long, Pending>()
    private val requestedKeys = HashMap<ObjectKey, Long>()
    private var nextRequestId = 1L

    /** The repository's content moved on without a local index entry yet; wait for one. */
    private val staleKeys = HashSet<ObjectKey>()

    /** The peer no longer had the requested content; wait for its next entry for the key. */
    private val unavailableKeys = HashSet<ObjectKey>()
    private val deferred = HashSet<ObjectKey>()

    /** Announced content the peer asked for and did not get; it waits for a new entry for the key. */
    private val unservedKeys = HashSet<ObjectKey>()

    private var lastSentDone: Done? = null
    private var lastReceivedDone: Done? = null
    private val sentDones = HashSet<Done>()

    /** When finished: the newest local sequence the peer confirmed with its mirrored [Done]. */
    private var confirmedSequence: Long? = null

    val isActive: Boolean get() = status == Status.HANDSHAKE || status == Status.RUNNING

    /** Starts the session; returns the frames to send. */
    fun start(): List<WireFrame> = state.transaction {
        check(status == Status.NEW) { "session already started" }
        status = Status.HANDSHAKE
        emit(HelloBody(Hello(SYNC_PROTOCOL_VERSION, deviceId, state.instanceId, state.indexId)))
        drain()
    }

    /** Handles one frame from the peer; returns the frames to send. */
    fun receive(frame: WireFrame): List<WireFrame> {
        if (!isActive) return emptyList()
        try {
            val body = frame.body
            // Files, not state: nothing to store.
            if (status == Status.RUNNING && body is AssetRequestBody) onAssetRequest(body.assetRequest)
            else if (status == Status.RUNNING && body is AssetDataBody) onAssetData(body.assetData)
            else state.transaction { handle(body) }
            if (status == Status.RUNNING) pump()
        } catch (e: SyncProtocolException) {
            fail(CloseCode.PROTOCOL_ERROR, e.message ?: "protocol error")
        }
        return drain()
    }

    /**
     * Records a local change in the [SyncIndex] ([SyncIndex.recordLocalHash]) and, while the session
     * runs, picks it up; returns the frames to send. Works in any state, also after the session ended.
     * [atMillis] is when the change was made. A report can come late: when the repository holds what
     * the index says, something later has replaced the reported change, and it is not recorded.
     */
    fun recordLocalChange(key: ObjectKey, hash: ContentHash?, size: Long, atMillis: Long = index.now()): List<WireFrame> {
        state.transaction {
            val current = state.localRecord(key)
            if (current != null && (current.hash == hash || (size <= config.maxObjectBytes && holds(current)))) {
                // What the session waited for may be there again, without a new entry to say so.
                staleKeys -= key
                dirty += key
                if (unservedKeys.remove(key)) {
                    val version = current.version.increment(state.instanceId)
                    index.put(key, version, current.hash, current.size, current.modifiedAtMillis, current.modifiedBy)
                }
            } else {
                unservedKeys -= key
                index.recordLocalHash(key, hash, size, atMillis)
            }
        }
        return localChanged()
    }

    /** Whether the repository is known to hold the content of [record]; false for a deletion, and when it cannot tell. */
    private fun holds(record: ObjectRecord): Boolean {
        val hash = record.hash ?: return false
        if (record.size > config.maxObjectBytes) return false
        return try {
            repository.read(record.key, hash) != null
        } catch (e: InterruptedException) {
            throw e
        } catch (_: Exception) {
            // The change was reported, so it must not get lost here.
            false
        }
    }

    /** Picks up local changes recorded in the [SyncIndex] since the last call; returns the frames to send. */
    fun localChanged(): List<WireFrame> {
        if (status == Status.RUNNING) pump()
        return drain()
    }

    /** Closes the files of [assets]. */
    override fun close() {
        assets?.close()
    }

    /** The stream broke or ended before the session finished. */
    fun streamClosed(reason: String) {
        if (isActive) {
            status = Status.FAILED
            failure = reason
        }
    }

    private fun drain(): List<WireFrame> = out.also { out = ArrayList() }

    private fun emit(body: FrameBody) {
        out += WireFrame(body)
    }

    private fun fail(code: CloseCode, reason: String) {
        emit(CloseBody(Close(code, reason)))
        status = Status.FAILED
        failure = reason
    }

    private fun handle(body: FrameBody) {
        if (status == Status.HANDSHAKE) {
            when (body) {
                is HelloBody -> onHello(body.hello)
                is CloseBody -> onClose(body.close)
                else -> throw SyncProtocolException("expected Hello, got ${body::class.simpleName}")
            }
            return
        }
        when (body) {
            is HelloBody -> throw SyncProtocolException("second Hello")
            is IndexRequestBody -> onIndexRequest(body.indexRequest)
            is IndexUpdateBody -> onIndexUpdate(body.indexUpdate)
            is RequestBody -> onRequest(body.request)
            is DataBody -> onData(body.data)
            is DoneBody -> onDone(body.done)
            is CloseBody -> onClose(body.close)
            is AssetRequestBody, is AssetDataBody -> error("handled outside the transaction")
        }
    }

    private fun onAssetRequest(request: AssetRequest) {
        val hashSize = request.hash.size
        if (request.length !in 1..MAX_ASSET_CHUNK_BYTES || request.offset < 0 || (hashSize != 0 && hashSize != ContentHash.SIZE_BYTES)) {
            throw SyncProtocolException("invalid asset request")
        }
        emit(AssetDataBody(assets?.serve(request) ?: AssetData(request.requestId, unavailable = true)))
    }

    private fun onAssetData(data: AssetData) {
        if (assets == null) throw SyncProtocolException("asset data for unknown request ${data.requestId}")
        assets.onData(data)
    }

    /**
     * A [Done] that mirrors one this side sent means both sides were idle with the same view of
     * each other's index: the peer ends the session when it sees that pair, and so does this side,
     * even if a local change came in since (it goes in the next session). Each side reaches this
     * point after reading the other's mirrored [Done], so neither waits for a frame that never comes.
     */
    private fun onDone(done: Done) {
        lastReceivedDone = done
        if (Done(done.peerSequence, done.localSequence) in sentDones) {
            status = Status.FINISHED
            confirmedSequence = done.peerSequence
        }
    }

    private fun onClose(close: Close) {
        status = Status.FAILED
        failure = "peer closed the session: ${close.code} ${close.reason}".trim()
    }

    private fun onHello(hello: Hello) {
        if (hello.protocolVersion != SYNC_PROTOCOL_VERSION) {
            fail(CloseCode.UNSUPPORTED_VERSION, "protocol version ${hello.protocolVersion}, this side speaks $SYNC_PROTOCOL_VERSION")
            return
        }
        if (hello.deviceId.isEmpty() || hello.deviceId == deviceId || (expectedPeer != null && hello.deviceId != expectedPeer)) {
            fail(CloseCode.WRONG_PEER, "unexpected peer device '${hello.deviceId}'")
            return
        }
        peer = hello
        peerDeviceId = hello.deviceId
        val known = state.peer(hello.deviceId)
        val fresh = PeerState(hello.instanceId, hello.indexId, 0)
        when {
            // A new instance means the peer's data may have gone back in time: what we agreed on
            // before is no longer a common ancestor.
            known == null || known.instanceId != hello.instanceId -> state.resetPeer(hello.deviceId, fresh, keepAncestors = false)
            known.indexId != hello.indexId -> state.resetPeer(hello.deviceId, fresh, keepAncestors = true)
        }
        emit(IndexRequestBody(IndexRequest(hello.indexId, state.peer(hello.deviceId)!!.sequence)))
        status = Status.RUNNING
        localSeen = state.localSequence
        state.peerRecords(hello.deviceId).mapTo(dirty) { it.key }
    }

    private fun onIndexRequest(request: IndexRequest) {
        if (sentSequence != null) throw SyncProtocolException("second IndexRequest")
        if (request.indexId == state.indexId && request.afterSequence in 0..state.localSequence) {
            sentSequence = request.afterSequence
        } else {
            sentSequence = 0
            resetPending = true
        }
    }

    private fun onIndexUpdate(update: IndexUpdate) {
        if (update.indexId != peer.indexId) throw SyncProtocolException("index update for index ${update.indexId}, peer announced ${peer.indexId}")
        if (update.reset) {
            state.resetPeer(peer.deviceId, PeerState(peer.instanceId, peer.indexId, 0), keepAncestors = true)
            stats.resetsReceived++
        }
        var sequence = state.peer(peer.deviceId)!!.sequence
        val records = update.records.map { it.toModel() }
        for (record in records) {
            if (record.sequence <= sequence) throw SyncProtocolException("index entries out of order at ${record.key}")
            sequence = record.sequence
        }
        state.putPeerRecords(peer.deviceId, records)
        stats.recordsReceived += records.size
        for (record in records) {
            dirty += record.key
            unavailableKeys -= record.key
        }
    }

    private fun onRequest(request: Request) {
        if (request.type.isEmpty() || request.hash.size != ContentHash.SIZE_BYTES) throw SyncProtocolException("invalid request")
        val key = ObjectKey(request.type, request.id)
        val tooLarge = (state.localRecord(key)?.size ?: 0) > config.maxObjectBytes
        val content = if (tooLarge) null else repository.read(key, ContentHash.fromBytes(request.hash))
        if (content == null) {
            if (!tooLarge && state.localRecord(key)?.hash?.toByteArray().contentEquals(request.hash)) unservedKeys += key
            emit(DataBody(Data(requestId = request.requestId, unavailable = true)))
            return
        }
        stats.objectsServed++
        val total = content.size.toLong()
        var offset = 0
        do {
            val end = minOf(content.size, offset + config.chunkBytes)
            emit(DataBody(Data(request.requestId, false, total, offset.toLong(), content.copyOfRange(offset, end))))
            offset = end
        } while (offset < content.size)
    }

    private fun onData(data: Data) {
        val pending = inFlight[data.requestId] ?: throw SyncProtocolException("data for unknown request ${data.requestId}")
        if (data.unavailable) {
            finishRequest(pending)
            // Wait for the peer's next entry for the key, unless it already came while the
            // request was on its way.
            val current = state.peerRecord(peer.deviceId, pending.key)
            if (current != null && current.sameVersionAs(pending.remote)) unavailableKeys += pending.key else dirty += pending.key
            return
        }
        if (pending.totalSize < 0) {
            if (data.totalSize != pending.remote.size || data.totalSize > config.maxObjectBytes) {
                throw SyncProtocolException("reply for ${pending.key} has ${data.totalSize} bytes, index says ${pending.remote.size}")
            }
            pending.totalSize = data.totalSize
        }
        val received = pending.buffer.size().toLong()
        if (data.totalSize != pending.totalSize || data.offset != received || received + data.chunk.size > pending.totalSize) {
            throw SyncProtocolException("reply for ${pending.key} out of order")
        }
        pending.buffer.write(data.chunk)
        if (pending.buffer.size().toLong() == pending.totalSize) {
            finishRequest(pending)
            onContent(pending, pending.buffer.toByteArray())
        }
    }

    private fun finishRequest(pending: Pending) {
        inFlight.remove(pending.requestId)
        requestedKeys.remove(pending.key)
    }

    private fun onContent(pending: Pending, content: ByteArray) {
        if (!pending.remote.hash!!.matches(content)) throw SyncProtocolException("content of ${pending.key} does not match its hash")
        stats.objectsFetched++
        val remote = state.peerRecord(peer.deviceId, pending.key)
        val local = state.localRecord(pending.key)
        val unchanged = remote != null && remote.sameVersionAs(pending.remote) &&
            (local == pending.local || (local != null && pending.local != null && local.sameVersionAs(pending.local)))
        if (!unchanged) {
            dirty += pending.key
            return
        }
        when (pending.purpose) {
            Purpose.APPLY -> applyRemote(pending.key, local, remote!!, content)
            Purpose.MERGE -> mergeRemote(pending.key, local!!, remote!!, content)
        }
    }

    /** Settles every key that needs it, then sends index entries and, when idle, [Done]. */
    private fun pump() {
        while (status == Status.RUNNING) {
            if (state.localSequence > localSeen) {
                for (record in state.localRecordsAfter(localSeen)) {
                    dirty += record.key
                    staleKeys -= record.key
                    unservedKeys -= record.key
                }
                localSeen = state.localSequence
            }
            evaluate(dirty.pollFirst() ?: takeWaiting() ?: break)
        }
        if (status != Status.RUNNING) return
        sendIndexUpdates()
        assets?.requestMore(objectsSettled(), config) { emit(AssetRequestBody(it)) }
        maybeDone()
    }

    /** The first key waiting for a request, once there is room for it. */
    private fun takeWaiting(): ObjectKey? {
        val key = waitingForSlot.firstOrNull() ?: return null
        if (!hasRoomFor(state.peerRecord(peer.deviceId, key)?.size ?: 0)) return null
        waitingForSlot -= key
        return key
    }

    private fun hasRoomFor(bytes: Long): Boolean =
        inFlight.isEmpty() || (inFlight.size < config.maxRequestsInFlight && bytesInFlight + bytes <= config.maxBytesInFlight)

    /**
     * Settles [key]. Whatever this stores for it is one transaction: an error leaves at most this object
     * written without its entry. Most keys need nothing stored, and then there is none.
     */
    private fun evaluate(key: ObjectKey) {
        waitingForSlot -= key
        if (key in requestedKeys || key in deferred || key in staleKeys || key in unavailableKeys) return
        val remote = state.peerRecord(peer.deviceId, key) ?: return
        val local = state.localRecord(key)
        val ordering = local?.version?.compare(remote.version) ?: Ordering.BEFORE
        when (ordering) {
            Ordering.EQUAL -> if (local!!.hash == remote.hash) recordAncestor(local)
            Ordering.AFTER -> Unit
            Ordering.BEFORE -> when {
                local?.hash == remote.hash -> state.transaction {
                    adopt(remote)
                    recordAncestor(remote)
                }
                remote.deleted -> state.transaction { applyRemote(key, local, remote, null) }
                else -> requestContent(key, remote, local, Purpose.APPLY)
            }
            Ordering.CONCURRENT -> when {
                local!!.hash == remote.hash -> state.transaction {
                    val winner = if (preferFirst(local, remote)) local else remote
                    index.put(key, local.version.merge(remote.version), local.hash, local.size, winner.modifiedAtMillis, winner.modifiedBy)
                    recordAncestor(local)
                }
                TieBreak.compareDeviceIds(deviceId, peer.deviceId) > 0 -> Unit // the peer merges
                // Before the peer's content is fetched for a merge that cannot be made.
                local.size > config.maxObjectBytes -> deferred += key
                remote.deleted -> state.transaction { mergeRemote(key, local, remote, null) }
                else -> requestContent(key, remote, local, Purpose.MERGE)
            }
        }
    }

    private fun requestContent(key: ObjectKey, remote: ObjectRecord, local: ObjectRecord?, purpose: Purpose) {
        if (remote.size > config.maxObjectBytes || !repository.supports(key)) {
            deferred += key
            return
        }
        if (!hasRoomFor(remote.size)) {
            waitingForSlot += key
            return
        }
        val id = nextRequestId++
        inFlight[id] = Pending(id, key, remote, local, purpose)
        requestedKeys[key] = id
        emit(RequestBody(Request(id, key.type, key.id, remote.hash!!.toByteArray())))
    }

    private fun applyRemote(key: ObjectKey, local: ObjectRecord?, remote: ObjectRecord, content: ByteArray?) {
        when (repository.write(key, local?.hash, content)) {
            WriteResult.WRITTEN -> adopt(remote, content)
            // The repository may already hold the peer's content: written in an earlier session that
            // ended before its index entry. Then only the entry is missing.
            WriteResult.STALE -> if (content != null && repository.read(key, remote.hash!!) != null) adopt(remote, content) else staleKeys += key
            WriteResult.DEFERRED -> deferred += key
        }
    }

    /**
     * The repository now holds the peer's version, which is [content]. The common ancestor changes in the
     * same transaction: the older one would make a later merge take a change for one already seen.
     */
    private fun adopt(remote: ObjectRecord, content: ByteArray?) {
        adopt(remote)
        state.putAncestor(peer.deviceId, remote.key, Ancestor(remote.hash, content))
        assets?.contentChanged()
    }

    private fun adopt(remote: ObjectRecord) {
        index.put(remote.key, remote.version, remote.hash, remote.size, remote.modifiedAtMillis, remote.modifiedBy)
    }

    private fun mergeRemote(key: ObjectKey, local: ObjectRecord, remote: ObjectRecord, remoteContent: ByteArray?) {
        val localContent = if (local.deleted) null else repository.read(key, local.hash!!)
        if (!local.deleted && localContent == null) {
            staleKeys += key
            return
        }
        val ancestor = state.ancestor(peer.deviceId, key)
        val outcome = repository.merge(
            MergeRequest(
                key = key,
                ancestorKnown = ancestor != null,
                ancestor = ancestor?.content,
                local = MergeSide(localContent, local.modifiedAtMillis, local.modifiedBy),
                remote = MergeSide(remoteContent, remote.modifiedAtMillis, remote.modifiedBy),
                preferLocal = preferFirst(local, remote),
            ),
        )
        val merged = when (outcome) {
            MergeOutcome.Deferred -> {
                deferred += key
                return
            }
            is MergeOutcome.Merged -> outcome.content
        }
        val hash = merged?.let(ContentHash::of)
        val result = if (hash == local.hash) WriteResult.WRITTEN else repository.write(key, local.hash, merged)
        when (result) {
            WriteResult.WRITTEN -> {
                stats.merges++
                assets?.contentChanged()
                val version = local.version.merge(remote.version).increment(state.instanceId)
                index.put(key, version, hash, merged?.size?.toLong() ?: 0L, index.now(), deviceId)
            }
            WriteResult.STALE -> staleKeys += key
            WriteResult.DEFERRED -> deferred += key
        }
    }

    /** Both sides hold the content of [record]: it becomes the common ancestor for the next merge with this peer. */
    private fun recordAncestor(record: ObjectRecord) {
        val key = record.key
        if (state.hasAncestor(peer.deviceId, key, record.hash)) return
        if (record.deleted) {
            state.putAncestor(peer.deviceId, key, Ancestor(null, null))
            return
        }
        if (record.size > config.maxObjectBytes) {
            // An older one would pass for what both agreed on last, and the merge could undo a change.
            state.removeAncestor(peer.deviceId, key)
            return
        }
        // Without it, as after a change here that is not reported yet, the older one is better than none:
        // with none the next merge would bring back whatever either side removed.
        val content = repository.read(key, record.hash!!) ?: return
        state.putAncestor(peer.deviceId, key, Ancestor(record.hash, content))
    }

    private fun sendIndexUpdates() {
        val from = sentSequence ?: return
        val records = state.localRecordsAfter(from)
        if (records.isEmpty() && !resetPending) return
        var start = 0
        do {
            var end = start
            var bytes = 0
            while (end < records.size && end - start < config.maxRecordsPerUpdate) {
                val r = records[end]
                val estimate = 64 + 3 * (r.key.type.length + r.key.id.length + r.modifiedBy.length) + 20 * r.version.entries.size
                if (end > start && bytes + estimate > config.maxUpdateBytes) break
                bytes += estimate
                end++
            }
            val batch = records.subList(start, end)
            emit(IndexUpdateBody(IndexUpdate(state.indexId, resetPending, batch.map { it.toWire() })))
            if (resetPending) stats.resetsSent++
            resetPending = false
            stats.recordsSent += batch.size
            start = end
        } while (start < records.size)
        sentSequence = state.localSequence
    }

    private fun objectsSettled(): Boolean = sentSequence == state.localSequence && !resetPending && inFlight.isEmpty() &&
        waitingForSlot.isEmpty() && dirty.isEmpty()

    private fun maybeDone() {
        if (!objectsSettled() || assets?.idle == false) return
        val done = Done(state.localSequence, state.peer(peer.deviceId)!!.sequence)
        if (done != lastSentDone) {
            emit(DoneBody(done))
            lastSentDone = done
            sentDones += done
        }
        if (lastReceivedDone == Done(done.peerSequence, done.localSequence)) {
            status = Status.FINISHED
            confirmedSequence = done.localSequence
        }
    }

    /**
     * "Newer wins" between two versions, the same on both replicas: the later modification wins,
     * then the greater device ID, then the greater hash (a deletion counts as the smallest).
     */
    private fun preferFirst(first: ObjectRecord, second: ObjectRecord): Boolean {
        if (first.modifiedAtMillis != second.modifiedAtMillis || first.modifiedBy != second.modifiedBy) {
            return TieBreak.firstWins(first.modifiedAtMillis, first.modifiedBy, second.modifiedAtMillis, second.modifiedBy)
        }
        val a = first.hash
        val b = second.hash
        return when {
            a == null -> b == null
            b == null -> true
            else -> a >= b
        }
    }
}
