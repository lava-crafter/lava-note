// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.wire

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class FrameCodecTest {

    private val samples = listOf(
        HelloBody(Hello(1, "device", -2L, Long.MAX_VALUE)),
        IndexRequestBody(IndexRequest(7, 42)),
        IndexUpdateBody(
            IndexUpdate(
                indexId = 3,
                reset = true,
                records = listOf(
                    WireRecord("page", "p1", listOf(WireCounter(-5, 2), WireCounter(9, 1)), ByteArray(32) { it.toByte() }, 10, 4, 1234, "device"),
                    WireRecord("page", "p2", listOf(WireCounter(1, 1)), ByteArray(0), 0, 5, 1235, "other"),
                ),
            ),
        ),
        RequestBody(Request(1, "page", "p1", ByteArray(32) { 1 })),
        DataBody(Data(1, false, 3, 0, byteArrayOf(1, 2, 3))),
        DataBody(Data(2, unavailable = true)),
        DoneBody(Done(5, 6)),
        CloseBody(Close(CloseCode.WRONG_PEER, "no")),
        AssetRequestBody(AssetRequest(3, "note", "pdf/a.pdf", ByteArray(32) { 2 }, 1L shl 33, 1 shl 18)),
        AssetDataBody(AssetData(3, false, ByteArray(32) { 2 }, 1L shl 34, 1L shl 33, byteArrayOf(4, 5))),
        AssetDataBody(AssetData(4, unavailable = true)),
    ).map(::WireFrame)

    @Test
    fun everyFrameTypeSurvivesAStream() {
        val out = ByteArrayOutputStream()
        samples.forEach { FrameCodec.write(out, it) }
        val input = ByteArrayInputStream(out.toByteArray())

        val read = generateSequence { FrameCodec.read(input) }.toList()

        assertEquals(samples, read)
    }

    @Test
    fun defaultFieldsAreLeftOut() {
        // A Done with both sequences 0 is just the oneof tag and an empty message.
        assertArrayEquals(byteArrayOf(2, 0x32, 0), FrameCodec.encode(WireFrame(DoneBody(Done()))))
    }

    @Test
    fun unknownFieldsAreSkipped() {
        // Done { local_sequence = 5, field 15 (varint) = 1, peer_sequence = 6 }, as a newer peer may send.
        val done = byteArrayOf(0x08, 5, 0x78, 1, 0x10, 6)
        val frame = byteArrayOf(0x32, done.size.toByte()) + done
        assertEquals(WireFrame(DoneBody(Done(5, 6))), FrameCodec.decodeBody(frame))
    }

    @Test
    fun unknownFrameTypeIsRejected() {
        // Field 10 of Frame (an empty message): a frame type from a newer protocol version.
        assertThrows(SyncProtocolException::class.java) { FrameCodec.decodeBody(byteArrayOf(0x52, 0)) }
    }

    @Test
    fun cleanEndOfStreamReadsAsNull() {
        assertNull(FrameCodec.read(ByteArrayInputStream(ByteArray(0))))
    }

    @Test
    fun truncatedFramesAreRejected() {
        val bytes = FrameCodec.encode(samples[2])
        assertThrows(SyncProtocolException::class.java) { FrameCodec.read(ByteArrayInputStream(bytes.copyOf(bytes.size - 1))) }
        assertThrows(SyncProtocolException::class.java) { FrameCodec.read(ByteArrayInputStream(byteArrayOf(0x80.toByte()))) }
    }

    @Test
    fun oversizedFramesAreRejectedBeforeReading() {
        val length = FrameCodec.MAX_FRAME_BYTES + 1
        val header = byteArrayOf((length and 0x7f or 0x80).toByte(), (length shr 7 and 0x7f or 0x80).toByte(), (length shr 14 and 0x7f or 0x80).toByte(), (length shr 21).toByte())
        assertThrows(SyncProtocolException::class.java) { FrameCodec.read(ByteArrayInputStream(header)) }
        assertThrows(SyncProtocolException::class.java) {
            FrameCodec.encode(WireFrame(DataBody(Data(1, false, 0, 0, ByteArray(FrameCodec.MAX_FRAME_BYTES)))))
        }
    }

    @Test
    fun garbageIsRejected() {
        assertThrows(SyncProtocolException::class.java) { FrameCodec.decodeBody(byteArrayOf(0x0a, 0x05, 1)) }
    }
}
