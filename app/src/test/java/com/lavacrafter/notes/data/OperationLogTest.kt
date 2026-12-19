// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What [OperationLog] does around its frames: dropped tails, fsyncs, rejected writes, its memory of
 * what it verified. [OperationLogFrameTest] has the rules of the frames themselves. Torn tails here
 * are bytes appended after the frames ([appendRaw]).
 */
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

    private fun newLog(syncDirectory: (File) -> Unit = ::fsyncDirectory) = OperationLog(
        name = "test",
        encode = { op: NoteOperation -> ProtoBuf.encodeToByteArray(NoteOperation.serializer(), op) },
        decode = { bytes -> ProtoBuf.decodeFromByteArray(NoteOperation.serializer(), bytes) },
        syncDirectory = syncDirectory,
    )

    private fun op(vararg ids: Int) = NoteOperation(OpType.REMOVE_MANY, targetIds = ids.toList())
    private fun ids(log: OperationLog<NoteOperation>) = log.read(file).records.map { it.targetIds }

    private fun appendRaw(bytes: ByteArray) = FileOutputStream(file, true).use { it.write(bytes) }
    private fun rawRecord(size: Int, payload: ByteArray) =
        java.io.ByteArrayOutputStream().also { DataOutputStream(it).apply { writeInt(size); write(payload) } }.toByteArray()

    private fun encoded(vararg ops: NoteOperation): ByteArray =
        java.io.ByteArrayOutputStream().also { buffer ->
            ops.forEach { buffer.write(rawRecord(ProtoBuf.encodeToByteArray(NoteOperation.serializer(), it).size, ProtoBuf.encodeToByteArray(NoteOperation.serializer(), it))) }
        }.toByteArray()


    /** A remembered valid end must not let an append skip the check after the file was damaged. */
    @Test
    fun appendIsRefusedAfterTheLogWasDamagedBehindTheCache() {
        val log = newLog()
        log.append(file, listOf(op(1)))
        log.read(file)
        // A later append by another writer, then damage to the first one's frame.
        newLog().append(file, listOf(op(2)))
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(OperationLog.FRAME_HEADER_BYTES.toLong())
            val byte = raf.read()
            raf.seek(OperationLog.FRAME_HEADER_BYTES.toLong())
            raf.write(byte xor 0x10)
        }
        val before = file.readBytes()

        assertThrows(CorruptOperationLogException::class.java) { log.append(file, listOf(op(3))) }
        assertArrayEquals(before, file.readBytes())
    }

    @Test
    fun droppedTailGoesToTheDirectoryTheCallerNames() {
        newLog().append(file, listOf(op(1)))
        val good = file.length()
        val torn = encoded(op(2)).let { it.copyOf(it.size - 1) }
        appendRaw(torn)
        val elsewhere = File(dir, "quarantine-entry").apply { mkdirs() }

        newLog().append(file, listOf(op(3))) { elsewhere }
        assertEquals(listOf(listOf(1), listOf(3)), ids(newLog()))
        assertArrayEquals(torn, File(elsewhere, "ops.bin.dropped-$good").readBytes())
        assertEquals(emptyList<File>(), droppedCopies())
    }

    /** A torn tail could be damage; what an append drops is kept aside. */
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

    private fun droppedCopies() = dir.listFiles()!!.filter { it.name.contains(".dropped-") }

    /** Finding 2: when the copy of the dropped tail cannot be written, the log must stay as it was. */
    @Test
    fun failedCopyOfTheDroppedTailLeavesTheLogUntouched() {
        newLog().append(file, listOf(op(1)))
        appendRaw(encoded(op(2)).let { it.copyOf(it.size - 1) })
        val before = file.readBytes()
        dir.setWritable(false)
        try {
            assumeFalse("directory is still writable (running as root?)", File(dir, "probe").let { runCatching { it.createNewFile() }.getOrDefault(false) })
            assertThrows(IOException::class.java) { newLog().append(file, listOf(op(3))) }
        } finally {
            dir.setWritable(true)
        }
        assertArrayEquals(before, file.readBytes())
        assertEquals(emptyList<File>(), droppedCopies())
    }

    /** Finding 3: the copy's directory entry is made durable before the log is cut. */
    @Test
    fun directoryOfTheCopyIsSyncedBeforeTheTailIsCut() {
        newLog().append(file, listOf(op(1)))
        appendRaw(encoded(op(2)).let { it.copyOf(it.size - 1) })
        val tornLength = file.length()
        val synced = mutableListOf<Pair<File, Long>>()
        newLog(syncDirectory = { synced += it to file.length(); check(droppedCopies().size == 1) }).append(file, listOf(op(3)))
        assertEquals(listOf(dir.absoluteFile to tornLength), synced)
        assertEquals(listOf(listOf(1), listOf(3)), ids(newLog()))
    }

    @Test
    fun failedDirectorySyncLeavesTheLogUntouchedAndNoCopy() {
        newLog().append(file, listOf(op(1)))
        appendRaw(encoded(op(2)).let { it.copyOf(it.size - 1) })
        val before = file.readBytes()

        assertThrows(IOException::class.java) {
            newLog(syncDirectory = { throw IOException("injected directory fsync failure") }).append(file, listOf(op(3)))
        }
        assertArrayEquals(before, file.readBytes())
        assertEquals(emptyList<File>(), droppedCopies())

        newLog().append(file, listOf(op(3)))
        assertEquals(listOf(listOf(1), listOf(3)), ids(newLog()))
        assertEquals(1, droppedCopies().size)
    }

    /** Finding 4: a tail larger than the copy buffer is streamed, and a leading run of zeros does not hide data after it. */
    @Test
    fun largeDroppedTailIsCopiedInFull() {
        newLog().append(file, listOf(op(1)))
        val good = file.length()
        val payload = ByteArray(300 * 1024).also { java.util.Arrays.fill(it, 200 * 1024, it.size, 0x5a) }
        val torn = rawRecord(OperationLog.MAX_RECORD_BYTES, payload)
        appendRaw(torn)

        newLog().append(file, listOf(op(2)))
        assertEquals(listOf(listOf(1), listOf(2)), ids(newLog()))
        assertArrayEquals(torn, File(dir, "ops.bin.dropped-$good").readBytes())
    }

    /** The torn-tail rules read a zero size as an unwritten header, so the writer never produces one. */
    @Test
    fun emptyRecordIsRejectedAndLeavesTheLogUnchanged() {
        newLog().append(file, listOf(op(1)))
        val before = file.readBytes()
        val empty = OperationLog(name = "empty", encode = { _: NoteOperation -> ByteArray(0) }, decode = { bytes -> ProtoBuf.decodeFromByteArray(NoteOperation.serializer(), bytes) })
        assertThrows(IOException::class.java) { empty.append(file, listOf(op(2))) }
        assertArrayEquals(before, file.readBytes())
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

    /** Newer writers add a nonce field to page records and transactions; an older reader must skip it. */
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

    @Test
    fun appendToANewLogSyncsItsDirectoryAndTheDirectoriesItCreated() {
        val nested = File(File(File(dir, "a"), "b"), "ops.bin")
        val synced = mutableListOf<File>()
        val log = newLog(syncDirectory = { synced += it })

        log.append(nested, listOf(op(1)))

        val a = File(dir, "a").absoluteFile
        assertEquals(listOf(File(a, "b"), a, dir.absoluteFile), synced)
        synced.clear()
        log.append(nested, listOf(op(2)))
        assertEquals("a log with records already has a durable entry", emptyList<File>(), synced)
    }

    @Test
    fun appendToALogAResetLeftEmptySyncsItsDirectory() {
        val synced = mutableListOf<File>()
        val log = newLog(syncDirectory = { synced += it })
        log.reset(file, sync = false)

        log.append(file, listOf(op(1)))

        assertEquals(listOf(dir.absoluteFile), synced)
    }

    /** An append killed before its fsync can leave a new log holding only a torn header. */
    @Test
    fun appendOverATornFirstRecordSyncsItsDirectory() {
        appendRaw(byteArrayOf(0, 0))
        val synced = mutableListOf<File>()

        newLog(syncDirectory = { synced += it }).append(file, listOf(op(1)))

        assertTrue("synced $synced", dir.absoluteFile in synced)
        assertEquals(listOf(listOf(1)), ids(newLog()))
    }

    @Test
    fun aFailedDirectorySyncLeavesTheNewLogEmpty() {
        assertThrows(IOException::class.java) {
            newLog(syncDirectory = { throw IOException("injected directory fsync failure") }).append(file, listOf(op(1)))
        }
        assertEquals("the batch was not acknowledged", 0L, file.length())
        newLog().append(file, listOf(op(2)))
        assertEquals(listOf(listOf(2)), ids(newLog()))
    }
}
