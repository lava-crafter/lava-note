// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.asset

import com.lavacrafter.notes.sync.engine.SyncConfig
import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.wire.AssetData
import com.lavacrafter.notes.sync.wire.AssetRequest
import com.lavacrafter.notes.sync.wire.SyncProtocolException
import java.io.Closeable
import java.io.EOFException
import java.io.FileInputStream
import java.io.IOException

/**
 * The files one session moves: gives the peer what it asks for, and fetches, one after the other, what
 * the notes here lack. A file that cannot be read, written or fetched is left out, and the session goes
 * on without it. For one session, used from its thread.
 */
class AssetTransfers(
    private val store: AssetStore,
    private val partials: PartialAssets,
    private val hashes: AssetHashes,
) : Closeable {
    private class Transfer(val ref: AssetRef, var partial: PartialAsset?) {
        /** What an earlier session left may be damaged; then the file is fetched once more from its start. */
        val resumed = partial != null
        var hash: ContentHash? = partial?.hash ?: ref.nameHash

        /** Unknown, and only one request out, until the first reply. */
        var totalSize = -1L
        var nextOffset = partial?.size ?: 0L
        var asked = false

        val wantsMore: Boolean get() = if (totalSize < 0) !asked else nextOffset < totalSize
    }

    private class Expected(val requestId: Long, val transfer: Transfer, val offset: Long, val length: Int)

    private class Served(val ref: AssetRef, val input: FileInputStream, val hash: ContentHash) {
        val size: Long = input.channel.size()
    }

    private var outdated = true
    private val waiting = ArrayDeque<AssetRef>()
    private var current: Transfer? = null
    private val failed = LinkedHashSet<AssetRef>()

    /** The replies to come, in order. Those of a transfer that is not [current] any more are dropped. */
    private val expected = ArrayDeque<Expected>()
    private var nextRequestId = 1L

    /** The last file the peer asked for stays open: it can be read to its end even if it is deleted meanwhile. */
    private var served: Served? = null

    /** Whether a file was left out because there is not enough space for it. */
    var outOfSpace = false
        private set

    /** What the notes lack and this session did not fetch, as far as it looked. */
    val missing: Set<AssetRef> get() = failed + listOfNotNull(current?.ref) + waiting

    /** Whether there may be more to fetch from this peer. */
    internal val unfinished: Boolean get() = outdated || current != null || waiting.isNotEmpty()
    internal val idle: Boolean get() = !unfinished && expected.isEmpty()

    /** An object was written: the notes may refer to other files now. */
    internal fun contentChanged() {
        outdated = true
    }

    /** Asks for as much as may be in flight. [settled]: no object is waiting, so the notes are as they should be. */
    internal fun requestMore(settled: Boolean, config: SyncConfig, send: (AssetRequest) -> Unit) {
        val transfer = current ?: next(settled)?.also { current = it } ?: return
        while (transfer.wantsMore && expected.size < config.assetChunksInFlight) {
            val request = Expected(nextRequestId++, transfer, transfer.nextOffset, config.assetChunkBytes)
            expected += request
            transfer.asked = true
            transfer.nextOffset += request.length
            val hash = transfer.hash?.toByteArray() ?: ByteArray(0)
            send(AssetRequest(request.requestId, transfer.ref.noteUuid, transfer.ref.path, hash, request.offset, request.length))
        }
    }

    private fun next(settled: Boolean): Transfer? {
        if (waiting.isEmpty() && outdated && settled) {
            outdated = false
            waiting += store.missing().filter { it !in failed }
        }
        val ref = waiting.removeFirstOrNull() ?: return null
        partials.prune()
        return Transfer(ref, partials.find(ref, ref.nameHash))
    }

    internal fun onData(data: AssetData) {
        val request = expected.removeFirstOrNull()
        if (request == null || request.requestId != data.requestId) throw SyncProtocolException("asset data for request ${data.requestId} out of order")
        val transfer = request.transfer
        if (transfer !== current) return
        if (data.unavailable) {
            // Without a hash in its name, the peer's file may be another one than the earlier session began to fetch.
            if (transfer.resumed && transfer.totalSize < 0 && transfer.ref.nameHash == null) current = Transfer(transfer.ref, null)
            else giveUp(transfer)
            return
        }
        val length = (data.totalSize - request.offset).coerceIn(0, request.length.toLong())
        if (data.totalSize < 0 || data.offset != request.offset || data.chunk.size.toLong() != length || data.hash.size != ContentHash.SIZE_BYTES) {
            throw SyncProtocolException("asset data for ${transfer.ref} does not match its request")
        }
        val hash = ContentHash.fromBytes(data.hash)
        if (hash != (transfer.hash ?: hash) || (transfer.totalSize >= 0 && data.totalSize != transfer.totalSize)) {
            throw SyncProtocolException("asset data for ${transfer.ref} is of another file")
        }
        val partial = transfer.partial ?: partials.new(transfer.ref, hash).also { transfer.partial = it }
        if (transfer.totalSize < 0) {
            transfer.hash = hash
            transfer.totalSize = data.totalSize
            if (partial.size > data.totalSize) return startOver(transfer, partial)
            if (!partials.hasRoomFor(data.totalSize - partial.size)) {
                outOfSpace = true
                return giveUp(transfer)
            }
        }
        val verified = try {
            partial.append(data.chunk)
            if (partial.size < data.totalSize) return
            partial.finishAndVerify()
        } catch (_: IOException) {
            // Gives the space back, which may be what was missing.
            if (!partials.hasRoomFor(data.totalSize - partial.size)) outOfSpace = true
            partial.delete()
            return giveUp(transfer)
        }
        if (!verified) return startOver(transfer, partial)
        try {
            store.add(transfer.ref, partial.file, hash)
        } catch (_: IOException) {
            // The complete file stays for the next session.
            return giveUp(transfer)
        }
        partial.delete()
        current = null
    }

    /** What arrived is not the file. If part of it is from an earlier session, that may be why. */
    private fun startOver(transfer: Transfer, partial: PartialAsset) {
        partial.delete()
        if (transfer.resumed) current = Transfer(transfer.ref, null).also { it.hash = transfer.hash } else giveUp(transfer)
    }

    private fun giveUp(transfer: Transfer) {
        transfer.partial?.close()
        failed += transfer.ref
        current = null
    }

    internal fun serve(request: AssetRequest): AssetData {
        val ref = AssetRef(request.note, request.path)
        try {
            val file = served?.takeIf { it.ref == ref } ?: open(ref)
            if (file != null && (request.hash.isEmpty() || request.hash.contentEquals(file.hash.toByteArray()))) {
                val chunk = ByteArray((file.size - request.offset).coerceIn(0, request.length.toLong()).toInt())
                file.input.channel.position(request.offset)
                var read = 0
                while (read < chunk.size) {
                    val count = file.input.read(chunk, read, chunk.size - read)
                    if (count < 0) throw EOFException("${ref.path} became shorter")
                    read += count
                }
                return AssetData(request.requestId, false, file.hash.toByteArray(), file.size, request.offset, chunk)
            }
        } catch (_: IOException) {
            closeServed()
        }
        return AssetData(request.requestId, unavailable = true)
    }

    private fun open(ref: AssetRef): Served? {
        closeServed()
        val (input, hash) = hashes.open(store.file(ref) ?: return null)
        return try {
            Served(ref, input, hash).also { served = it }
        } catch (e: IOException) {
            input.close()
            throw e
        }
    }

    private fun closeServed() {
        try {
            served?.input?.close()
        } catch (_: IOException) {
        }
        served = null
    }

    /** Closes the files. What has arrived stays for the next session. */
    override fun close() {
        closeServed()
        current?.partial?.close()
        partials.prune()
    }
}
