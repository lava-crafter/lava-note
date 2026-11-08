package com.lavacrafter.notes.data

import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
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

    /** A power cut can persist a batch's headers while its data pages read back as zeros. */
    @Test
    fun zeroedRecordsOfTheLastBatchAreATornTail() {
        val log = newLog()
        log.append(file, listOf(op(1)))
        val good = file.length()
        val second = ProtoBuf.encodeToByteArray(NoteOperation.serializer(), op(2, 3, 4))
        appendRaw(rawRecord(second.size, ByteArray(second.size)))
        appendRaw(ByteArray(64))

        assertEquals(good, log.read(file).validEnd)
        newLog().append(file, listOf(op(5)))
        assertEquals(listOf(listOf(1), listOf(5)), ids(newLog()))
    }

    @Test
    fun undecodableLastRecordIsATornTail() {
        newLog().append(file, listOf(op(1)))
        val garbage = byteArrayOf(0x7f, 0x7f, 0x7f, 0x7f, 0x7f)
        appendRaw(rawRecord(garbage.size, garbage))

        assertEquals(listOf(listOf(1)), ids(newLog()))
        newLog().append(file, listOf(op(2)))
        assertEquals(listOf(listOf(1), listOf(2)), ids(newLog()))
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
