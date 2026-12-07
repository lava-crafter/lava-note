// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files
import kotlin.experimental.xor
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Checksummed frames: what is a torn tail, what is corruption, and how older logs turn into them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OperationLogFrameTest {
    private val dir: File = Files.createTempDirectory("operation-log-frames").toFile()
    private val file = File(dir, "ops.bin")

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    /** Payloads that start with '!' do not decode. */
    private fun newLog() = OperationLog(
        name = "test",
        encode = { text: String -> text.toByteArray() },
        decode = { bytes -> String(bytes).also { require(!it.startsWith("!")) } },
    )

    private fun read(committed: OperationLog.CommittedEnds? = null) = newLog().read(file, committed).records

    private fun ends(vararg ends: Pair<Long, Long>) = OperationLog.CommittedEnds(mapOf(*ends))

    /** Appends each batch as its own process would; returns what the last one left. */
    private fun write(vararg batches: List<String>): OperationLog.Appended = batches.map { newLog().append(file, it) }.last()

    private fun assertCorrupt(message: String, committed: OperationLog.CommittedEnds? = null) {
        val before = file.readBytes()
        assertThrows(message, CorruptOperationLogException::class.java) { newLog().read(file, committed) }
        assertThrows(message, CorruptOperationLogException::class.java) { newLog().append(file, listOf("x"), committed) }
        assertArrayEquals(message, before, file.readBytes())
    }

    private fun dropped() = dir.listFiles()!!.filter { ".dropped-" in it.name }

    @Test
    fun recordsComeBackInOrder() {
        val end = write(listOf("a", "bb"), listOf("ccc"))
        assertEquals(listOf("a", "bb", "ccc"), read())
        assertEquals(file.length(), end.end)
        assertEquals(6L + 3 * OperationLog.FRAME_HEADER_BYTES, file.length())
        assertNotEquals(0L, end.run)
        // Readers that predate frames take the first four bytes as a size and refuse a negative one.
        assertTrue(ByteBuffer.wrap(file.readBytes()).getInt() < 0)
    }

    @Test
    fun aLastBatchCutAnywhereIsATornTail() {
        write(listOf("a", "bb"))
        val good = file.length().toInt()
        write(listOf("ccc", "dddd"))
        val full = file.readBytes()
        val firstOfBatch = good + OperationLog.FRAME_HEADER_BYTES + 3
        for (length in good until full.size) {
            file.writeBytes(full.copyOf(length))
            assertEquals("length=$length", if (length < firstOfBatch) listOf("a", "bb") else listOf("a", "bb", "ccc"), read())
            newLog().append(file, listOf("e"))
            assertEquals("length=$length", "e", read().last())
        }
    }

    @Test
    fun anyDamagedByteBeforeTheLastBatchIsCorruption() {
        write(listOf("a", "bb"))
        val good = file.length().toInt()
        write(listOf("ccc"))
        val full = file.readBytes()
        for (index in 0 until good) {
            listOf<Byte>(1, -128, full[index]).forEach { flip ->
                if (flip != 0.toByte()) {
                    file.writeBytes(full.copyOf().also { it[index] = it[index] xor flip })
                    assertCorrupt("byte $index xor $flip")
                }
            }
        }
        assertEquals(emptyList<File>(), dropped())
    }

    @Test
    fun aDamagedLastBatchIsDroppedButKeptAside() {
        write(listOf("a"))
        val good = file.length().toInt()
        write(listOf("bb", "ccc"))
        val damaged = file.readBytes().also { it[good + OperationLog.FRAME_HEADER_BYTES] = 'x'.code.toByte() }
        file.writeBytes(damaged)

        assertEquals("a whole frame of the same batch proves nothing", listOf("a"), read())
        newLog().append(file, listOf("d"))
        assertEquals(listOf("a", "d"), read())
        assertArrayEquals(damaged.copyOfRange(good, damaged.size), dropped().single().readBytes())
    }

    @Test
    fun aLostFirstSectorIsCorruptionOnceALaterBatchFollows() {
        val big = "b".repeat(2000)
        write(listOf(big, big))
        val first = file.readBytes()
        java.util.Arrays.fill(first, 0, OperationLog.SECTOR_BYTES, 0)
        write(listOf("c"))
        RandomAccessFile(file, "rw").use { it.write(ByteArray(OperationLog.SECTOR_BYTES)) }
        assertCorrupt("later batch")

        // The only batch: never acknowledged, as far as anyone can tell.
        file.writeBytes(first)
        assertEquals(emptyList<String>(), read())
        newLog().append(file, listOf("d"))
        assertEquals(listOf("d"), read())
    }

    /** The search reads the file in blocks; a frame header may lie across two of them. */
    @Test
    fun aLaterBatchIsFoundAtEveryPlaceAroundABlockBoundary() {
        for (padding in 65_500..65_545) {
            file.delete()
            write(listOf("a"), listOf("b".repeat(padding)), listOf("c"))
            RandomAccessFile(file, "rw").use { it.seek(OperationLog.FRAME_HEADER_BYTES + 1L + 4); it.write(0x7f) }
            assertCorrupt("padding=$padding")
        }
    }

    @Test
    fun aWholeFrameThatDoesNotDecodeIsCorruptionEvenAtTheEnd() {
        write(listOf("a"), listOf("!"))
        assertCorrupt("undecodable")
    }

    @Test
    fun framesOfAnotherRunOrAnotherPlaceAreNotRecords() {
        write(listOf("aa"))
        val one = file.readBytes()
        file.delete()
        write(listOf("aa"), listOf("bb"))
        val two = file.readBytes()
        // The second frame of another run, at its right place.
        file.writeBytes(one + two.copyOfRange(one.size, two.size))
        assertEquals(listOf("aa"), read())
        // This run's first frame again, at the second's place.
        file.writeBytes(one + one)
        assertEquals(listOf("aa"), read())
    }

    @Test
    fun committedEndDecidesForALogWhoseOwnerKnowsIt() {
        val first = write(listOf("aa", "bb"))
        write(listOf("cc"))
        val full = file.readBytes()
        val committed = ends(first.run to first.end)

        // After it: nothing but leftovers, even with a whole later batch; and no copy is needed.
        file.writeBytes(full.copyOf().also { it[first.end.toInt()] = 0 })
        newLog().append(file, listOf("dd"))
        file.writeBytes(full.copyOf().also { it[first.end.toInt()] = 0 } + file.readBytes().drop(full.size))
        dropped().forEach(File::delete)
        assertEquals(listOf("aa", "bb"), read(committed))
        newLog().append(file, listOf("ee"), committed)
        assertEquals(listOf("aa", "bb", "ee"), read(committed))
        assertEquals(emptyList<File>(), dropped())

        // Before it: damage, at any byte or cut short.
        for (index in 0 until first.end.toInt()) {
            file.writeBytes(full.copyOf().also { it[index] = it[index] xor 0x10 })
            assertCorrupt("byte $index", committed)
        }
        for (length in 1 until first.end.toInt()) {
            file.writeBytes(full.copyOf(length))
            assertCorrupt("length $length", committed)
        }
        file.writeBytes(ByteArray(full.size))
        assertCorrupt("all zeros", committed)

        // The end of an earlier run says nothing about this one.
        file.writeBytes(full.copyOf(first.end.toInt() - 1))
        assertEquals(listOf("aa"), read(ends(first.run + 1 to first.end)))
        // An emptied log has nothing to be missing from.
        file.writeBytes(ByteArray(0))
        assertEquals(emptyList<String>(), read(committed))
    }

    @Test
    fun aLogOfTheOlderFormatKeepsItUntilItIsEmptied() {
        fun old(text: String) = ByteArrayOutputStream().also { DataOutputStream(it).apply { writeInt(text.length); writeBytes(text) } }.toByteArray()
        file.writeBytes(old("a"))
        val log = newLog()
        assertEquals(0L, log.append(file, listOf("bb")).run)
        assertArrayEquals(old("a") + old("bb"), file.readBytes())
        assertEquals(listOf("a", "bb"), read())

        log.reset(file, sync = false)
        assertEquals(0L, file.length())
        assertNotEquals(0L, log.append(file, listOf("c")).run)
        assertEquals(listOf("c"), read())
    }

    @Test
    fun eachTimeALogIsStartedItGetsAnotherRun() {
        val log = newLog()
        val first = log.append(file, listOf("a")).run
        assertEquals(first, log.append(file, listOf("b")).run)
        log.reset(file, sync = false)
        assertNotEquals(first, log.append(file, listOf("a")).run)
    }

    /** A killed process may have left its last batch unsynced: it must be on disk before another follows it. */
    @Test
    fun onlyTheFirstAppendOfAProcessSyncsWhatItFound() {
        write(listOf("a"))
        val fsyncs = mutableListOf<Int>()
        StorageWriteProbe.observer = StorageWriteObserver { if (it.phase == StorageWritePhase.AFTER) fsyncs += it.fsyncs }
        try {
            val log = newLog()
            log.read(file)
            log.append(file, listOf("b"))
            log.read(file)
            log.append(file, listOf("c"))
        } finally {
            StorageWriteProbe.observer = null
        }
        assertEquals(listOf(2, 1), fsyncs)
    }

    @Test
    fun keepDroppedTailCopiesATornTailBeforeAReset() {
        write(listOf("a"))
        val good = file.length().toInt()
        write(listOf("bb"))
        val torn = file.readBytes().let { it.copyOfRange(0, it.size - 1) }
        file.writeBytes(torn)
        newLog().keepDroppedTail(file)
        assertArrayEquals(torn, file.readBytes())
        assertArrayEquals(torn.copyOfRange(good, torn.size), dropped().single().readBytes())
    }
}
