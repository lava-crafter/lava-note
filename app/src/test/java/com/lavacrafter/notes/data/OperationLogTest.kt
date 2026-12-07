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
 * What [OperationLog] does whatever its format, and the tail/corruption rules of logs written before
 * records had checksums ([appendRaw]), which still hold for them. [OperationLogFrameTest] has those
 * of the current format.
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

    @Test
    fun zeroFilledExtensionIsATornTail() {
        val log = newLog()
        appendRaw(encoded(op(1), op(2)))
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
        appendRaw(encoded(op(1)))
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
        appendRaw(encoded(op(1)))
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
        appendRaw(encoded(op(1)))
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
     * The append is refused outright: a record after it could never
     * be read back, so the log is left exactly as it was.
     */
    @Test
    fun undecodableLastRecordWithoutAZeroedSectorIsCorruptionAndSurvivesAppends() {
        appendRaw(encoded(op(1)))
        val garbage = byteArrayOf(0x7f, 0x7f, 0x7f, 0x7f, 0x7f)
        appendRaw(rawRecord(garbage.size, garbage))
        val before = file.readBytes()

        assertThrows(IOException::class.java) { newLog().read(file) }
        val refused = assertThrows(CorruptOperationLogException::class.java) { newLog().append(file, listOf(op(2))) }
        assertEquals(file, refused.file)
        assertArrayEquals(before, file.readBytes())
        assertEquals(0, dir.listFiles()!!.count { it.name.contains(".dropped-") })
    }

    @Test
    fun undecodableOnlyRecordIsNotWipedByAnAppend() {
        val garbage = byteArrayOf(0x7f, 0x7f, 0x7f, 0x7f, 0x7f)
        appendRaw(rawRecord(garbage.size, garbage))
        val before = file.readBytes()

        assertThrows(CorruptOperationLogException::class.java) { newLog().append(file, listOf(op(2))) }
        assertArrayEquals(before, file.readBytes())
    }

    /** A remembered valid end must not let an append skip the check after the file was damaged. */
    @Test
    fun appendIsRefusedAfterTheLogWasDamagedBehindTheCache() {
        val log = newLog()
        appendRaw(encoded(op(1)))
        log.read(file)
        val garbage = byteArrayOf(0x7f, 0x7f, 0x7f, 0x7f, 0x7f)
        appendRaw(rawRecord(garbage.size, garbage))
        appendRaw(encoded(op(2)))
        val before = file.readBytes()

        assertThrows(CorruptOperationLogException::class.java) { log.append(file, listOf(op(3))) }
        assertArrayEquals(before, file.readBytes())
    }

    @Test
    fun droppedTailGoesToTheDirectoryTheCallerNames() {
        appendRaw(encoded(op(1)))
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
        appendRaw(encoded(op(1)))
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
        appendRaw(encoded(op(1)))
        appendRaw(ByteArray(300))
        newLog().append(file, listOf(op(2)))
        assertEquals(listOf("ops.bin"), dir.list()!!.toList())
    }

    /** A decodable record of exactly [size] bytes, header included; [lastId] goes last. */
    private fun paddingRecord(size: Int, lastId: Int = 1): ByteArray =
        (0..600).asSequence().flatMap { count ->
            listOf(1, 200, 20_000, 3_000_000, 400_000_000).asSequence().map { filler ->
                val payload = ProtoBuf.encodeToByteArray(NoteOperation.serializer(), op(*(IntArray(count) { 1 } + filler + lastId)))
                rawRecord(payload.size, payload)
            }
        }.first { it.size == size }

    private fun droppedCopies() = dir.listFiles()!!.filter { it.name.contains(".dropped-") }

    /**
     * Second pre-merge review, finding 1: a size header that straddles a sector boundary has up to 3
     * leading zeros before it. They are not a lost sector, so an undecodable record there followed
     * by good records is corruption, not a torn tail that hides the good records.
     */
    @Test
    fun undecodableRecordWhoseHeaderStraddlesASectorIsCorruptionNotATornTail() {
        val garbage = byteArrayOf(0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0xff.toByte())
        for (offset in 508..511) {
            file.delete()
            droppedCopies().forEach(File::delete)
            appendRaw(paddingRecord(offset))
            appendRaw(rawRecord(garbage.size, garbage))
            appendRaw(encoded(op(7), op(8), op(9)))
            val before = file.readBytes()

            assertThrows("offset=$offset", IOException::class.java) { newLog().read(file) }
            assertThrows("offset=$offset", CorruptOperationLogException::class.java) { newLog().append(file, listOf(op(10))) }
            assertArrayEquals("offset=$offset", before, file.readBytes())
            assertEquals("offset=$offset", emptyList<File>(), droppedCopies())
        }
    }

    /** Same at the other end: a record may end in a zero byte just past a sector boundary. */
    @Test
    fun zeroBytesOfAValidLastRecordJustPastASectorAreNotALostSector() {
        val garbage = byteArrayOf(0x7f, 0x7f, 0x7f, 0x7f, 0x7f)
        appendRaw(encoded(op(1)))
        appendRaw(rawRecord(garbage.size, garbage))
        val sector = OperationLog.SECTOR_BYTES
        val prefix = file.length().toInt()
        val last = paddingRecord(sector - prefix % sector + sector + 1, lastId = 0)
        check(last.last() == 0.toByte())
        appendRaw(last)
        check(file.length() % sector == 1L)

        assertThrows(IOException::class.java) { newLog().read(file) }
    }

    /** Finding 2: when the copy of the dropped tail cannot be written, the log must stay as it was. */
    @Test
    fun failedCopyOfTheDroppedTailLeavesTheLogUntouched() {
        appendRaw(encoded(op(1)))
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
        appendRaw(encoded(op(1)))
        appendRaw(encoded(op(2)).let { it.copyOf(it.size - 1) })
        val tornLength = file.length()
        val synced = mutableListOf<Pair<File, Long>>()
        newLog(syncDirectory = { synced += it to file.length(); check(droppedCopies().size == 1) }).append(file, listOf(op(3)))
        assertEquals(listOf(dir.absoluteFile to tornLength), synced)
        assertEquals(listOf(listOf(1), listOf(3)), ids(newLog()))
    }

    @Test
    fun failedDirectorySyncLeavesTheLogUntouchedAndNoCopy() {
        appendRaw(encoded(op(1)))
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
        appendRaw(encoded(op(1)))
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
    fun undecodableRecordFollowedByAGoodOneIsCorruption() {
        appendRaw(encoded(op(1)))
        val garbage = byteArrayOf(0x7f, 0x7f, 0x7f, 0x7f, 0x7f)
        appendRaw(rawRecord(garbage.size, garbage))
        appendRaw(rawRecord(ProtoBuf.encodeToByteArray(NoteOperation.serializer(), op(2)).size, ProtoBuf.encodeToByteArray(NoteOperation.serializer(), op(2))))

        assertThrows(IOException::class.java) { newLog().read(file) }
    }

    @Test
    fun nonPositiveSizeFollowedByDataIsCorruption() {
        appendRaw(encoded(op(1)))
        appendRaw(rawRecord(0, byteArrayOf(1, 2, 3)))
        assertThrows(IOException::class.java) { newLog().read(file) }
    }

    @Test
    fun oversizeHeaderRunningPastEofIsCorruptionNotATail() {
        appendRaw(encoded(op(1)))
        appendRaw(rawRecord(OperationLog.MAX_RECORD_BYTES + 1, byteArrayOf(1, 2, 3)))
        assertThrows(IOException::class.java) { newLog().read(file) }
    }

    /** Older writers had no size limit; a complete oversize record must stay readable. */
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
