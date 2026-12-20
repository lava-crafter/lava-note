// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalSerializationApi::class)

package com.lavacrafter.notes.sync.wire

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.protobuf.ProtoBuf

/** A frame that cannot be read: too large, cut off, or not a valid [WireFrame]. */
class SyncProtocolException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Frames on the stream: an unsigned varint length, then that many bytes of one encoded
 * [WireFrame]. A frame may not exceed [MAX_FRAME_BYTES].
 */
object FrameCodec {
    const val MAX_FRAME_BYTES = 4 * 1024 * 1024

    private val proto = ProtoBuf

    fun encode(frame: WireFrame): ByteArray {
        val body = proto.encodeToByteArray(WireFrame.serializer(), frame)
        if (body.size > MAX_FRAME_BYTES) throw SyncProtocolException("frame of ${body.size} bytes exceeds $MAX_FRAME_BYTES")
        val out = java.io.ByteArrayOutputStream(body.size + 5)
        writeVarint(out, body.size.toLong())
        out.write(body)
        return out.toByteArray()
    }

    fun decodeBody(body: ByteArray): WireFrame = try {
        proto.decodeFromByteArray(WireFrame.serializer(), body)
    } catch (e: SerializationException) {
        throw SyncProtocolException("malformed frame: ${e.message}", e)
    } catch (e: IllegalArgumentException) {
        throw SyncProtocolException("malformed frame: ${e.message}", e)
    }

    fun write(out: OutputStream, frame: WireFrame) {
        out.write(encode(frame))
    }

    /** Reads the next frame, or returns null if the stream ends cleanly before one starts. */
    fun read(input: InputStream): WireFrame? {
        val length = readVarint(input) ?: return null
        if (length > MAX_FRAME_BYTES) throw SyncProtocolException("frame of $length bytes exceeds $MAX_FRAME_BYTES")
        val body = ByteArray(length.toInt())
        var read = 0
        while (read < body.size) {
            val n = input.read(body, read, body.size - read)
            if (n < 0) throw SyncProtocolException("stream ended inside a frame", EOFException())
            read += n
        }
        return decodeBody(body)
    }

    private fun writeVarint(out: OutputStream, value: Long) {
        var v = value
        while (v and 0x7fL.inv() != 0L) {
            out.write(((v and 0x7f) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    private fun readVarint(input: InputStream): Long? {
        var result = 0L
        var shift = 0
        while (true) {
            val b = input.read()
            if (b < 0) {
                if (shift == 0) return null
                throw SyncProtocolException("stream ended inside a frame length", EOFException())
            }
            if (shift >= 35) throw SyncProtocolException("frame length too long")
            result = result or ((b and 0x7f).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
        }
    }
}
