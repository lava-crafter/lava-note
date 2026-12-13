// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.backup

import java.io.FilterInputStream
import java.io.InputStream
import java.util.zip.ZipException

/**
 * Passes an archive through and keeps its last bytes, so that after [java.util.zip.ZipInputStream]
 * has read every entry, [requireCompleteArchive] can tell a complete archive from a cut one.
 * `ZipInputStream` alone cannot: at the end of the data it returns no further entry whether it
 * reached the central directory or the file simply stopped between two entries.
 */
internal class ZipEndCheckingInputStream(input: InputStream) : FilterInputStream(input) {
    private val tail = ByteArray(TAIL_CAPACITY)
    private var position = 0L

    override fun read(): Int {
        val value = super.read()
        if (value >= 0) record(byteArrayOf(value.toByte()), 0, 1)
        return value
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = super.read(buffer, offset, length)
        if (count > 0) record(buffer, offset, count)
        return count
    }

    /** Read through, so skipped bytes are recorded too. */
    override fun skip(n: Long): Long {
        val buffer = ByteArray(minOf(n, 8192L).toInt().coerceAtLeast(1))
        var skipped = 0L
        while (skipped < n) {
            val count = read(buffer, 0, minOf(buffer.size.toLong(), n - skipped).toInt())
            if (count < 0) break
            skipped += count
        }
        return skipped
    }

    override fun markSupported(): Boolean = false

    private fun record(buffer: ByteArray, offset: Int, count: Int) {
        var from = offset
        var remaining = count
        if (remaining > tail.size) {
            from += remaining - tail.size
            remaining = tail.size
        }
        var at = ((position + (count - remaining)) % tail.size).toInt()
        while (remaining > 0) {
            val chunk = minOf(remaining, tail.size - at)
            System.arraycopy(buffer, from, tail, at, chunk)
            from += chunk
            remaining -= chunk
            at = (at + chunk) % tail.size
        }
        position += count
    }

    /**
     * Reads the rest of the input, then requires that it ends with an end-of-central-directory
     * record (ZIP64 when the archive needs it) whose central directory ends right before it and
     * lists exactly [localEntries] entries, the number `ZipInputStream` read. Throws [ZipException]
     * otherwise.
     */
    fun requireCompleteArchive(localEntries: Int) {
        val buffer = ByteArray(8192)
        while (read(buffer, 0, buffer.size) >= 0) Unit
        val bytes = tailBytes()
        val tailStart = position - bytes.size
        val end = (bytes.size - END_RECORD_SIZE downTo 0).firstOrNull { at ->
            u32(bytes, at) == END_SIGNATURE && at + END_RECORD_SIZE + u16(bytes, at + 20) == bytes.size
        } ?: incomplete("no end of central directory")
        var entries = u16(bytes, end + 10).toLong()
        var directorySize = u32(bytes, end + 12)
        var directoryOffset = u32(bytes, end + 16)
        var directoryEnd = tailStart + end
        if (entries == 0xFFFFL || directorySize == 0xFFFFFFFFL || directoryOffset == 0xFFFFFFFFL) {
            val locator = end - ZIP64_LOCATOR_SIZE
            if (locator < 0 || u32(bytes, locator) != ZIP64_LOCATOR_SIGNATURE) incomplete("no ZIP64 end locator")
            val recordStart = u64(bytes, locator + 8)
            val record = recordStart - tailStart
            if (record < 0 || record + ZIP64_RECORD_SIZE > locator || u32(bytes, record.toInt()) != ZIP64_END_SIGNATURE) {
                incomplete("no ZIP64 end of central directory")
            }
            entries = u64(bytes, record.toInt() + 32)
            directorySize = u64(bytes, record.toInt() + 40)
            directoryOffset = u64(bytes, record.toInt() + 48)
            directoryEnd = recordStart
        }
        if (directoryOffset + directorySize != directoryEnd) incomplete("central directory is not where its end record says")
        if (entries != localEntries.toLong()) incomplete("central directory lists $entries entries, the archive has $localEntries")
    }

    private fun tailBytes(): ByteArray {
        val size = minOf(position, tail.size.toLong()).toInt()
        val start = ((position - size) % tail.size).toInt()
        return ByteArray(size) { tail[(start + it) % tail.size] }
    }

    private fun incomplete(reason: String): Nothing =
        throw ZipException("Backup archive is incomplete or damaged: $reason")

    private companion object {
        const val END_SIGNATURE = 0x06054b50L
        const val ZIP64_LOCATOR_SIGNATURE = 0x07064b50L
        const val ZIP64_END_SIGNATURE = 0x06064b50L
        const val END_RECORD_SIZE = 22
        const val ZIP64_LOCATOR_SIZE = 20
        const val ZIP64_RECORD_SIZE = 56

        /** The end record with the longest comment, preceded by a ZIP64 locator and record. */
        const val TAIL_CAPACITY = END_RECORD_SIZE + 0xFFFF + ZIP64_LOCATOR_SIZE + ZIP64_RECORD_SIZE

        fun u16(bytes: ByteArray, at: Int): Int =
            (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)

        fun u32(bytes: ByteArray, at: Int): Long =
            u16(bytes, at).toLong() or (u16(bytes, at + 2).toLong() shl 16)

        fun u64(bytes: ByteArray, at: Int): Long =
            u32(bytes, at) or (u32(bytes, at + 4) shl 32)
    }
}
