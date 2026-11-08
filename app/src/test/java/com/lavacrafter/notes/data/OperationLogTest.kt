package com.lavacrafter.notes.data

import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoIntegerType
import kotlinx.serialization.protobuf.ProtoType
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The tail/corruption rules of [OperationLog] (#141 PR2). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class OperationLogTest {
    private val dir: File = Files.createTempDirectory("operation-log").toFile()
    private val file = File(dir, "ops.bin")

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun newLog() = OperationLog(
        name = "test",
        encode = { op: NoteOperation -> ProtoBuf.encodeToByteArray(NoteOperation.serializer(), op) },
        decode = { bytes -> ProtoBuf.decodeFromByteArray(NoteOperation.serializer(), bytes) },
    )

    private fun op(vararg ids: Int) = NoteOperation(OpType.REMOVE_MANY, targetIds = ids.toList())
    private fun ids(log: OperationLog<NoteOperation>) = log.read(file).records.map { it.targetIds }

    private fun appendRaw(bytes: ByteArray) = FileOutputStream(file, true).use { it.write(bytes) }
    private fun rawRecord(size: Int, payload: ByteArray) =
        java.io.ByteArrayOutputStream().also { DataOutputStream(it).apply { writeInt(size); write(payload) } }.toByteArray()

    @Test
    fun zeroFilledExtensionIsATornTail() {
        val log = newLog()
        log.append(file, listOf(op(1), op(2)))
        val good = file.length()
        appendRaw(ByteArray(300))

        val contents = log.read(file)
        assertEquals(listOf(listOf(1), listOf(2)), contents.records.map { it.targetIds })
        assertEquals(good, contents.validEnd)

        newLog().append(file, listOf(op(3)))
        assertEquals(listOf(listOf(1), listOf(2), listOf(3)), ids(newLog()))
    }

    private fun encoded(vararg ops: NoteOperation): ByteArray =
        java.io.ByteArrayOutputStream().also { buffer ->
            ops.forEach { buffer.write(rawRecord(ProtoBuf.encodeToByteArray(NoteOperation.serializer(), it).size, ProtoBuf.encodeToByteArray(NoteOperation.serializer(), it))) }
        }.toByteArray()

    private fun bigOp(first: Int) = op(*IntArray(400) { first + it })

    /** A power cut can persist a batch's header while the sectors holding its payload read back as zeros. */
    @Test
    fun zeroedRecordsOfTheLastBatchAreATornTail() {
        val log = newLog()
        log.append(file, listOf(op(1)))
        val good = file.length()
        val second = ProtoBuf.encodeToByteArray(NoteOperation.serializer(), bigOp(2))
        check(second.size > 2 * OperationLog.SECTOR_BYTES)
        appendRaw(rawRecord(second.size, ByteArray(second.size)))

        assertEquals(good, log.read(file).validEnd)
        newLog().append(file, listOf(op(5)))
        assertEquals(listOf(listOf(1), listOf(5)), ids(newLog()))
    }

    /**
     * Writeback is not ordered within a file: the sector holding the batch's first header can be
     * lost while later sectors of the batch arrive (review finding 1).
     */
    @Test
    fun lostFirstSectorOfTheLastBatchIsATornTailEvenWithLaterDataOnDisk() {
        newLog().append(file, listOf(op(1)))
        val good = file.length()
        val batch = encoded(bigOp(1000), bigOp(2000), bigOp(3000))
        val firstSectorEnd = ((good / OperationLog.SECTOR_BYTES) + 1) * OperationLog.SECTOR_BYTES
        java.util.Arrays.fill(batch, 0, (firstSectorEnd - good).toInt(), 0)
        appendRaw(batch)

        val contents = newLog().read(file)
        assertEquals(listOf(listOf(1)), contents.records.map { it.targetIds })
        assertEquals(good, contents.validEnd)
        newLog().append(file, listOf(op(9)))
        assertEquals(listOf(listOf(1), listOf(9)), ids(newLog()))
    }

    /** Same, with a lost sector in the middle of the batch and its later records intact. */
    @Test
    fun lostMiddleSectorMakesTheRestATornTailEvenThoughLaterRecordsDecode() {
        newLog().append(file, listOf(op(1)))
        val good = file.length()
        val batch = encoded(bigOp(1000), bigOp(2000), op(3), op(4))
        val sector = OperationLog.SECTOR_BYTES
        val lostStart = ((good / sector) + 2) * sector
        java.util.Arrays.fill(batch, (lostStart - good).toInt(), (lostStart - good).toInt() + sector, 0)
        appendRaw(batch)

        val read = newLog().read(file).records.map { it.targetIds.first() }
        assertEquals("records before the lost sector stay; the rest of the batch is torn", 1, read.first())
        assertTrue(3 !in read && 4 !in read)
    }

    /**
     * A whole record that does not decode and has no zeroed sector after it was not torn: it is
     * damage or a newer format. It must be reported, and an append must not truncate it away
     * (review finding 2).
     */
    @Test
    fun undecodableLastRecordWithoutAZeroedSectorIsCorruptionAndSurvivesAppends() {
        newLog().append(file, listOf(op(1)))
        val garbage = byteArrayOf(0x7f, 0x7f, 0x7f, 0x7f, 0x7f)
        appendRaw(rawRecord(garbage.size, garbage))
        val before = file.readBytes()

        assertThrows(IOException::class.java) { newLog().read(file) }
        newLog().append(file, listOf(op(2)))
        assertArrayEquals(before, file.readBytes().copyOf(before.size))
        assertEquals(0, dir.listFiles()!!.count { it.name.contains(".dropped-") })
    }

    @Test
    fun undecodableOnlyRecordIsNotWipedByAnAppend() {
        val garbage = byteArrayOf(0x7f, 0x7f, 0x7f, 0x7f, 0x7f)
        appendRaw(rawRecord(garbage.size, garbage))
        val before = file.readBytes()

        newLog().append(file, listOf(op(2)))
        assertArrayEquals(before, file.readBytes().copyOf(before.size))
    }

    /** Without a checksum a torn tail could be damage; what an append drops is kept aside. */
    @Test
    fun droppedTailWithDataIsKeptAsideBeforeTheTruncation() {
        newLog().append(file, listOf(op(1)))
        val good = file.length()
        val torn = encoded(op(2)).let { it.copyOf(it.size - 1) }
        appendRaw(torn)

        newLog().append(file, listOf(op(3)))
        assertEquals(listOf(listOf(1), listOf(3)), ids(newLog()))
        val kept = File(dir, "ops.bin.dropped-$good")
        assertArrayEquals(torn, kept.readBytes())
    }

    @Test
    fun droppedTailOfZerosIsNotKept() {
        newLog().append(file, listOf(op(1)))
        appendRaw(ByteArray(300))
        newLog().append(file, listOf(op(2)))
        assertEquals(listOf("ops.bin"), dir.list()!!.toList())
    }

    /** read() already walked the log; the first append after it must not walk it again (finding 6). */
    @Test
    fun appendAfterReadDoesNotWalkTheLogAgain() {
        newLog().append(file, listOf(op(1), op(2), op(3)))
        var decodes = 0
        val counting = OperationLog(
            name = "counting",
            encode = { op: NoteOperation -> ProtoBuf.encodeToByteArray(NoteOperation.serializer(), op) },
            decode = { bytes -> decodes++; ProtoBuf.decodeFromByteArray(NoteOperation.serializer(), bytes) },
        )
        counting.read(file)
        assertEquals(3, decodes)
        counting.append(file, listOf(op(4)))
        assertEquals(3, decodes)
    }

    @Test
    fun undecodableRecordFollowedByAGoodOneIsCorruption() {
        newLog().append(file, listOf(op(1)))
        val garbage = byteArrayOf(0x7f, 0x7f, 0x7f, 0x7f, 0x7f)
        appendRaw(rawRecord(garbage.size, garbage))
        appendRaw(rawRecord(ProtoBuf.encodeToByteArray(NoteOperation.serializer(), op(2)).size, ProtoBuf.encodeToByteArray(NoteOperation.serializer(), op(2))))

        assertThrows(IOException::class.java) { newLog().read(file) }
    }

    @Test
    fun nonPositiveSizeFollowedByDataIsCorruption() {
        newLog().append(file, listOf(op(1)))
        appendRaw(rawRecord(0, byteArrayOf(1, 2, 3)))
        assertThrows(IOException::class.java) { newLog().read(file) }
    }

    @Test
    fun oversizeHeaderRunningPastEofIsCorruptionNotATail() {
        newLog().append(file, listOf(op(1)))
        appendRaw(rawRecord(OperationLog.MAX_RECORD_BYTES + 1, byteArrayOf(1, 2, 3)))
        assertThrows(IOException::class.java) { newLog().read(file) }
    }

    /** Writers before PR2 had no size limit; a complete oversize record must stay readable. */
    @Test
    fun completeOversizeRecordFromAnOlderWriterIsRead() {
        val big = op(*IntArray(700_000) { it + 1 })
        val bytes = ProtoBuf.encodeToByteArray(NoteOperation.serializer(), big)
        check(bytes.size > OperationLog.MAX_RECORD_BYTES)
        appendRaw(rawRecord(bytes.size, bytes))

        assertEquals(listOf(700_000), newLog().read(file).records.map { it.targetIds.size })
    }

    @Test
    fun oversizeWriteIsRejectedAndLeavesTheLogUnchanged() {
        val log = newLog()
        log.append(file, listOf(op(1)))
        val before = file.readBytes()

        assertThrows(IOException::class.java) {
            log.append(file, listOf(op(2), op(*IntArray(700_000) { it + 1 })))
        }
        assertArrayEquals(before, file.readBytes())
        log.append(file, listOf(op(3)))
        assertEquals(listOf(listOf(1), listOf(3)), ids(log))
    }

    @Test
    fun failedEncodeRollsBackTheWholeBatch() {
        var calls = 0
        val failing = OperationLog(
            name = "failing",
            encode = { op: NoteOperation ->
                if (++calls == 2) throw IllegalStateException("encode failed")
                ProtoBuf.encodeToByteArray(NoteOperation.serializer(), op)
            },
            decode = { bytes -> ProtoBuf.decodeFromByteArray(NoteOperation.serializer(), bytes) },
        )
        newLog().append(file, listOf(op(1)))
        val before = file.readBytes()
        assertThrows(IllegalStateException::class.java) { failing.append(file, listOf(op(2), op(3))) }
        assertArrayEquals(before, file.readBytes())
    }

    /** The same instance must not trust its remembered end after someone else changed the file. */
    @Test
    fun appendRescansAfterTheFileChangedUnderneath() {
        val log = newLog()
        log.append(file, listOf(op(1), op(2)))
        RandomAccessFile(file, "rw").use { it.setLength(it.length() - 2) }

        log.append(file, listOf(op(3)))
        assertEquals(listOf(listOf(1), listOf(3)), ids(log))
    }

    @Serializable
    private data class RecordBeforeNonce(val version: Int = 1, val transactionSequence: Long)

    @Serializable
    private data class RecordWithNonce(
        val version: Int = 1,
        val transactionSequence: Long,
        @ProtoType(ProtoIntegerType.FIXED) val transactionNonce: Long = 0L,
    )

    /** PR2 adds a nonce field to page records and transactions; an older reader must skip it. */
    @Test
    fun aReaderWithoutTheNonceFieldSkipsIt() {
        val bytes = ProtoBuf.encodeToByteArray(RecordWithNonce.serializer(), RecordWithNonce(transactionSequence = 7, transactionNonce = -3L))
        assertEquals(RecordBeforeNonce(transactionSequence = 7), ProtoBuf.decodeFromByteArray(RecordBeforeNonce.serializer(), bytes))
        val old = ProtoBuf.encodeToByteArray(RecordBeforeNonce.serializer(), RecordBeforeNonce(transactionSequence = 7))
        assertEquals(0L, ProtoBuf.decodeFromByteArray(RecordWithNonce.serializer(), old).transactionNonce)
    }

    @Test
    fun resetEmptiesTheLogAndLaterAppendsStartAtZero() {
        val log = newLog()
        log.append(file, listOf(op(1)))
        log.reset(file, sync = true)
        assertEquals(0L, file.length())
        log.append(file, listOf(op(2)))
        assertEquals(listOf(listOf(2)), ids(log))
    }
}
