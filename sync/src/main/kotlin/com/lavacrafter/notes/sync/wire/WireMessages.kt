// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalSerializationApi::class)

package com.lavacrafter.notes.sync.wire

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoIntegerType
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.protobuf.ProtoOneOf
import kotlinx.serialization.protobuf.ProtoType

// The sync wire messages. docs/sync-protocol.proto is generated from these classes and a test keeps
// the two in step; docs/sync-protocol.md describes the rules. Every field has a default so that a
// field the sender leaves out reads as its proto3 default, and unknown fields are skipped.

/** The current protocol version. Both sides must send the same one. */
const val SYNC_PROTOCOL_VERSION = 1

/** The most bytes one [AssetRequest] may ask for. */
const val MAX_ASSET_CHUNK_BYTES = 1 shl 20

/** One message on the stream. Exactly one body is set. */
@Serializable
@SerialName("Frame")
data class WireFrame(@ProtoOneOf val body: FrameBody)

@Serializable
sealed interface FrameBody

@Serializable
@SerialName("HelloBody")
data class HelloBody(@ProtoNumber(1) val hello: Hello) : FrameBody

@Serializable
@SerialName("IndexRequestBody")
data class IndexRequestBody(@ProtoNumber(2) @SerialName("index_request") val indexRequest: IndexRequest) : FrameBody

@Serializable
@SerialName("IndexUpdateBody")
data class IndexUpdateBody(@ProtoNumber(3) @SerialName("index_update") val indexUpdate: IndexUpdate) : FrameBody

@Serializable
@SerialName("RequestBody")
data class RequestBody(@ProtoNumber(4) val request: Request) : FrameBody

@Serializable
@SerialName("DataBody")
data class DataBody(@ProtoNumber(5) val data: Data) : FrameBody

@Serializable
@SerialName("DoneBody")
data class DoneBody(@ProtoNumber(6) val done: Done) : FrameBody

@Serializable
@SerialName("CloseBody")
data class CloseBody(@ProtoNumber(7) val close: Close) : FrameBody

@Serializable
@SerialName("AssetRequestBody")
data class AssetRequestBody(@ProtoNumber(8) @SerialName("asset_request") val assetRequest: AssetRequest) : FrameBody

@Serializable
@SerialName("AssetDataBody")
data class AssetDataBody(@ProtoNumber(9) @SerialName("asset_data") val assetData: AssetData) : FrameBody

/** The first message each side sends. */
@Serializable
@SerialName("Hello")
data class Hello(
    @ProtoNumber(1) @SerialName("protocol_version") val protocolVersion: Int = 0,
    @ProtoNumber(2) @SerialName("device_id") val deviceId: String = "",
    @ProtoNumber(3) @ProtoType(ProtoIntegerType.FIXED) @SerialName("instance_id") val instanceId: Long = 0,
    @ProtoNumber(4) @ProtoType(ProtoIntegerType.FIXED) @SerialName("index_id") val indexId: Long = 0,
)

/**
 * Asks the peer for its index: the index ID the sender last saw from the peer and the highest
 * sequence it holds of it. The peer sends only later entries if the index ID is still its own,
 * and its whole index otherwise.
 */
@Serializable
@SerialName("IndexRequest")
data class IndexRequest(
    @ProtoNumber(1) @ProtoType(ProtoIntegerType.FIXED) @SerialName("index_id") val indexId: Long = 0,
    @ProtoNumber(2) @SerialName("after_sequence") val afterSequence: Long = 0,
)

/** A batch of index entries in increasing sequence order. [reset] starts a whole-index resend. */
@Serializable
@SerialName("IndexUpdate")
data class IndexUpdate(
    @ProtoNumber(1) @ProtoType(ProtoIntegerType.FIXED) @SerialName("index_id") val indexId: Long = 0,
    @ProtoNumber(2) val reset: Boolean = false,
    @ProtoNumber(3) val records: List<WireRecord> = emptyList(),
)

@Serializable
@SerialName("Counter")
data class WireCounter(
    @ProtoNumber(1) @ProtoType(ProtoIntegerType.FIXED) val instance: Long = 0,
    @ProtoNumber(2) val value: Long = 0,
)

/** One index entry. An empty [hash] marks a deleted object. */
@Serializable
@SerialName("Record")
class WireRecord(
    @ProtoNumber(1) val type: String = "",
    @ProtoNumber(2) val id: String = "",
    @ProtoNumber(3) val version: List<WireCounter> = emptyList(),
    @ProtoNumber(4) val hash: ByteArray = ByteArray(0),
    @ProtoNumber(5) val size: Long = 0,
    @ProtoNumber(6) val sequence: Long = 0,
    @ProtoNumber(7) @SerialName("modified_at_millis") val modifiedAtMillis: Long = 0,
    @ProtoNumber(8) @SerialName("modified_by") val modifiedBy: String = "",
) {
    override fun equals(other: Any?): Boolean =
        other is WireRecord && type == other.type && id == other.id && version == other.version &&
            hash.contentEquals(other.hash) && size == other.size && sequence == other.sequence &&
            modifiedAtMillis == other.modifiedAtMillis && modifiedBy == other.modifiedBy

    override fun hashCode(): Int = listOf(type, id, version, hash.contentHashCode(), sequence).hashCode()
}

/** Asks for the content of [type]/[id] with the given [hash]. */
@Serializable
@SerialName("Request")
class Request(
    @ProtoNumber(1) @SerialName("request_id") val requestId: Long = 0,
    @ProtoNumber(2) val type: String = "",
    @ProtoNumber(3) val id: String = "",
    @ProtoNumber(4) val hash: ByteArray = ByteArray(0),
) {
    override fun equals(other: Any?): Boolean =
        other is Request && requestId == other.requestId && type == other.type && id == other.id &&
            hash.contentEquals(other.hash)

    override fun hashCode(): Int = listOf(requestId, type, id, hash.contentHashCode()).hashCode()
}

/**
 * One chunk of a reply to a [Request]. Chunks of one reply come in order; the reply is complete
 * when [offset] plus the chunk length reaches [totalSize]. [unavailable] means the sender no longer
 * holds that content (it changed); no chunks follow.
 */
@Serializable
@SerialName("Data")
class Data(
    @ProtoNumber(1) @SerialName("request_id") val requestId: Long = 0,
    @ProtoNumber(2) val unavailable: Boolean = false,
    @ProtoNumber(3) @SerialName("total_size") val totalSize: Long = 0,
    @ProtoNumber(4) val offset: Long = 0,
    @ProtoNumber(5) val chunk: ByteArray = ByteArray(0),
) {
    override fun equals(other: Any?): Boolean =
        other is Data && requestId == other.requestId && unavailable == other.unavailable &&
            totalSize == other.totalSize && offset == other.offset && chunk.contentEquals(other.chunk)

    override fun hashCode(): Int = listOf(requestId, unavailable, totalSize, offset, chunk.contentHashCode()).hashCode()
}

/**
 * Asks for up to [length] bytes, from [offset], of the file at [path] in note [note]. [hash] is the SHA-256 of
 * the whole file, or empty when the sender does not know it.
 */
@Serializable
@SerialName("AssetRequest")
class AssetRequest(
    @ProtoNumber(1) @SerialName("request_id") val requestId: Long = 0,
    @ProtoNumber(2) val note: String = "",
    @ProtoNumber(3) val path: String = "",
    @ProtoNumber(4) val hash: ByteArray = ByteArray(0),
    @ProtoNumber(5) val offset: Long = 0,
    @ProtoNumber(6) val length: Int = 0,
) {
    override fun equals(other: Any?): Boolean =
        other is AssetRequest && requestId == other.requestId && note == other.note && path == other.path &&
            hash.contentEquals(other.hash) && offset == other.offset && length == other.length

    override fun hashCode(): Int = listOf(requestId, note, path, hash.contentHashCode(), offset, length).hashCode()
}

/**
 * The one reply to an [AssetRequest]. [hash] and [totalSize] are those of the whole file; [chunk] is what
 * was asked for, shorter only at the end of the file. [unavailable] means the sender does not provide
 * that file, and says nothing about why.
 */
@Serializable
@SerialName("AssetData")
class AssetData(
    @ProtoNumber(1) @SerialName("request_id") val requestId: Long = 0,
    @ProtoNumber(2) val unavailable: Boolean = false,
    @ProtoNumber(3) val hash: ByteArray = ByteArray(0),
    @ProtoNumber(4) @SerialName("total_size") val totalSize: Long = 0,
    @ProtoNumber(5) val offset: Long = 0,
    @ProtoNumber(6) val chunk: ByteArray = ByteArray(0),
) {
    override fun equals(other: Any?): Boolean =
        other is AssetData && requestId == other.requestId && unavailable == other.unavailable && hash.contentEquals(other.hash) &&
            totalSize == other.totalSize && offset == other.offset && chunk.contentEquals(other.chunk)

    override fun hashCode(): Int = listOf(requestId, unavailable, hash.contentHashCode(), totalSize, offset, chunk.contentHashCode()).hashCode()
}

/**
 * The sender has nothing left to do: [localSequence] is the newest entry of its own index it has
 * sent, [peerSequence] the newest entry of the receiver's index it has processed. The session ends
 * when both sides' last [Done] messages agree.
 */
@Serializable
@SerialName("Done")
data class Done(
    @ProtoNumber(1) @SerialName("local_sequence") val localSequence: Long = 0,
    @ProtoNumber(2) @SerialName("peer_sequence") val peerSequence: Long = 0,
)

@Serializable
@SerialName("CloseCode")
enum class CloseCode {
    @ProtoNumber(0) UNSPECIFIED,
    @ProtoNumber(1) UNSUPPORTED_VERSION,
    @ProtoNumber(2) PROTOCOL_ERROR,
    @ProtoNumber(3) WRONG_PEER,
}

/** Ends the session because of an error. The sender closes the stream after it. */
@Serializable
@SerialName("Close")
data class Close(
    @ProtoNumber(1) val code: CloseCode = CloseCode.UNSPECIFIED,
    @ProtoNumber(2) val reason: String = "",
)
