// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class ZipEndCheckingInputStreamTest {
    @Test
    fun aCompleteArchivePasses() {
        assertEquals(4, readThrough(archive(files = 3)))
    }

    @Test
    fun anArchiveWithACommentPasses() {
        assertEquals(4, readThrough(archive(files = 3, comment = "c".repeat(70))))
    }

    @Test
    fun anEmptyArchivePasses() {
        assertEquals(0, readThrough(archive(files = 0, withManifest = false)))
    }

    /** Cut where the next entry would start, ZipInputStream itself reports a normal end. */
    @Test
    fun anArchiveCutBetweenEntriesFails() {
        val bytes = archive(files = 3)
        val boundaries = localHeaderOffsets(bytes).drop(1) + centralDirectoryOffset(bytes)
        assertEquals(4, boundaries.size)
        boundaries.forEach { cut -> assertIncomplete(bytes.copyOf(cut), "cut at $cut") }
    }

    @Test
    fun anArchiveCutInItsCentralDirectoryOrEndRecordFails() {
        val bytes = archive(files = 3)
        val directory = centralDirectoryOffset(bytes)
        listOf(directory + 1, (directory + bytes.size) / 2, bytes.size - 22, bytes.size - 1).forEach { cut ->
            assertIncomplete(bytes.copyOf(cut), "cut at $cut")
        }
    }

    @Test
    fun anEndRecordCountingOtherEntriesFails() {
        val bytes = archive(files = 3)
        val end = bytes.size - 22
        // Entries on this disk and in total, both one fewer.
        bytes[end + 8] = (bytes[end + 8] - 1).toByte()
        bytes[end + 10] = (bytes[end + 10] - 1).toByte()
        assertIncomplete(bytes, "count")
    }

    @Test
    fun bytesAfterTheEndRecordFail() {
        assertIncomplete(archive(files = 2) + ByteArray(10), "trailing bytes")
    }

    /** Past 65,535 entries ZipOutputStream writes a ZIP64 end record; the count comes from there. */
    @Test
    fun aZip64ArchivePasses() {
        val entries = 70_000
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            repeat(entries) { index ->
                // Stored and empty, so the archive stays small.
                zip.putNextEntry(ZipEntry("notes/1/f$index").apply {
                    method = ZipEntry.STORED
                    size = 0
                    compressedSize = 0
                    crc = CRC32().value
                })
                zip.closeEntry()
            }
        }
        val bytes = output.toByteArray()
        assertEquals(0xFFFF, u16(bytes, bytes.size - 22 + 10))
        assertEquals(entries, readThrough(bytes))
        assertIncomplete(bytes.copyOf(bytes.size - 30), "ZIP64 cut")
    }

    private fun readThrough(bytes: ByteArray): Int {
        val checked = ZipEndCheckingInputStream(ByteArrayInputStream(bytes))
        var entries = 0
        ZipInputStream(BufferedInputStream(checked)).use { zip ->
            while (zip.nextEntry != null) {
                zip.readBytes()
                entries += 1
            }
            checked.requireCompleteArchive(entries)
        }
        return entries
    }

    private fun assertIncomplete(bytes: ByteArray, case: String) {
        try {
            readThrough(bytes)
            fail("$case: an incomplete archive passed")
        } catch (expected: ZipException) {
            assertTrue("$case: ${expected.message}", expected.message.orEmpty().isNotEmpty())
        } catch (expected: java.io.EOFException) {
            // Cut inside an entry: ZipInputStream notices it itself.
        }
    }

    private fun archive(files: Int, comment: String? = null, withManifest: Boolean = true): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            if (withManifest) {
                zip.putNextEntry(ZipEntry("manifest.pb"))
                zip.write(ByteArray(40) { it.toByte() })
                zip.closeEntry()
            }
            repeat(files) { index ->
                zip.putNextEntry(ZipEntry("notes/$index/branches.bin"))
                zip.write(ByteArray(300 + index) { (it * 7 + index).toByte() })
                zip.closeEntry()
            }
            comment?.let(zip::setComment)
        }
        return output.toByteArray()
    }

    private fun localHeaderOffsets(bytes: ByteArray): List<Int> {
        // Every local header is listed in the central directory with its offset.
        val offsets = mutableListOf<Int>()
        var at = centralDirectoryOffset(bytes)
        while (u32(bytes, at) == 0x02014b50L) {
            offsets += u32(bytes, at + 42).toInt()
            at += 46 + u16(bytes, at + 28) + u16(bytes, at + 30) + u16(bytes, at + 32)
        }
        return offsets.sorted()
    }

    private fun centralDirectoryOffset(bytes: ByteArray): Int {
        val end = (bytes.size - 22 downTo 0).first { u32(bytes, it) == 0x06054b50L }
        return u32(bytes, end + 16).toInt()
    }

    private fun u16(bytes: ByteArray, at: Int): Int = (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)
    private fun u32(bytes: ByteArray, at: Int): Long = u16(bytes, at).toLong() or (u16(bytes, at + 2).toLong() shl 16)
}
