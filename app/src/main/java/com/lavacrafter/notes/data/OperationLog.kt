package com.lavacrafter.notes.data

import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.Channels

/**
 * Append-only log of length-prefixed records: `[int32 big-endian size][size bytes]...`, no checksum.
 * Shared by the legacy `operation.bin` and the page-store `strokes.ops` shards (#141 PR2: A1, A6).
 *
 * **Where the valid prefix ends.** Every append is fsynced before it is acknowledged, so a power
 * cut can only damage the last, unacknowledged append. What that damage looks like: a prefix of
 * the batch (process death), or a file size that reached the disk while some of the batch's
 * sectors did not, in any order (writeback is not ordered within a file); those read back as
 * zeros. Walking
 * the records from the start, the first record that is not usable ends the valid prefix:
 *  - fewer than 4 bytes left, or a size of 1..[MAX_RECORD_BYTES] whose payload runs past EOF: torn tail;
 *  - a size > [MAX_RECORD_BYTES]: a complete record is still read, because writers before PR2 had no
 *    limit; one running past EOF is corruption, since the current writer never produces it;
 *  - a size <= 0, or a complete record that does not decode: torn tail when the bytes from there to
 *    EOF contain an unwritten-looking sector (see [looksUnwritten]), corruption otherwise. A record
 *    that fails to decode with no zeroed sector after it was written whole and is damaged or from a
 *    newer format; dropping it would destroy data, so it is reported, as before PR2.
 * Without a checksum a torn tail and damage that happens to look like one cannot be told apart;
 * PR9 adds a CRC. Until then the bytes an append drops are first copied aside (see [append]).
 *
 * **Reading** never changes the file and throws [IOException] on corruption.
 *
 * **Appending** truncates the torn tail, writes the batch and fsyncs once, so the truncation and the
 * batch become durable together, before the caller publishes anything that refers to them. Every
 * record is checked against [MAX_RECORD_BYTES] (the reader's limit) before it is written; a failed
 * append truncates back to where it started. A corrupt log is not repaired here: the batch goes to
 * EOF as before PR2, and reads keep failing until PR3's isolation handles the file.
 *
 * Finding the tail costs a pass over the log. [read] and [append] remember the length, mtime and
 * valid end they saw or left; an append whose file still matches skips the pass. Anything else
 * (another writer, a restore, a failed write, an evicted entry) rescans. The memory is per instance,
 * and an instance is per store, so a new repository - a new process in the storage tests - starts
 * with nothing verified.
 */
internal class OperationLog<T>(
    private val name: String,
    private val encode: (T) -> ByteArray,
    private val decode: (ByteArray) -> T,
) {
    companion object {
        const val MAX_RECORD_BYTES = 2 * 1024 * 1024

        /** Smallest unit a power cut can leave unwritten. */
        const val SECTOR_BYTES = 512
        private const val HEADER_BYTES = 4

        /** Logs whose valid end is remembered; older entries only cost a rescan. */
        private const val VERIFIED_LIMIT = 256
        private const val TAG = "OperationLog"
    }

    class Contents<T>(
        val records: List<T>,
        /** Offset where the last readable record ends. */
        val validEnd: Long,
        val length: Long,
    ) {
        /** Bytes after the readable records: a torn tail that the next append removes. */
        val tornBytes: Long get() = length - validEnd
    }

    private data class Verified(val length: Long, val lastModified: Long, val validEnd: Long)

    private class CorruptLogException(message: String, cause: Throwable?) : IOException(message, cause)

    private val verified = object : LinkedHashMap<String, Verified>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Verified>?) = size > VERIFIED_LIMIT
    }

    /** Every readable record of an existing [file]. */
    fun read(file: File): Contents<T> {
        val length = file.length()
        val lastModified = file.lastModified()
        val records = ArrayList<T>()
        val validEnd = walk(file, length) { records += it }
        remember(file, Verified(length, lastModified, validEnd))
        return Contents(records, validEnd, length)
    }

    /**
     * Appends [records] durably. Returns the bytes written; reported to [StorageWriteProbe] as one
     * APPEND with one fsync, two when a dropped tail had to be copied aside first.
     */
    fun append(file: File, records: List<T>): Long {
        if (records.isEmpty()) return 0L
        file.parentFile?.mkdirs()
        StorageWriteProbe.emit { StorageWriteEvent(StorageWriteKind.APPEND, StorageWritePhase.BEFORE, file) }
        var written = 0L
        var fsyncs = 1
        RandomAccessFile(file, "rw").use { raf ->
            val length = raf.length()
            val start = appendOffset(file, length)
            try {
                if (length > start) {
                    if (preserveDroppedTail(file, raf, start, length)) fsyncs++
                    raf.setLength(start)
                }
                raf.seek(start)
                val output = DataOutputStream(BufferedOutputStream(Channels.newOutputStream(raf.channel)))
                records.forEach { record ->
                    val bytes = encode(record)
                    if (bytes.size > MAX_RECORD_BYTES) {
                        throw IOException("$name record of ${bytes.size} bytes exceeds $MAX_RECORD_BYTES: ${file.path}")
                    }
                    output.writeInt(bytes.size)
                    output.write(bytes)
                    written += HEADER_BYTES + bytes.size
                }
                output.flush()
                // Unlike a snapshot install, nothing else makes these bytes durable: a failed
                // fsync means the batch was not acknowledged.
                raf.fd.sync()
            } catch (failure: Throwable) {
                forget(file)
                try {
                    raf.setLength(start)
                } catch (rollback: IOException) {
                    failure.addSuppressed(rollback)
                }
                throw failure
            }
        }
        val end = file.length()
        remember(file, Verified(end, file.lastModified(), end))
        StorageWriteProbe.emit {
            StorageWriteEvent(StorageWriteKind.APPEND, StorageWritePhase.AFTER, file, bytes = written, fsyncs = fsyncs)
        }
        return written
    }

    /**
     * Replaces [file] with an empty log. [sync] decides whether the truncation is fsynced on its own;
     * otherwise the next append's fsync makes it durable.
     */
    fun reset(file: File, sync: Boolean) {
        file.parentFile?.mkdirs()
        StorageWriteProbe.bracket(StorageWriteKind.TRUNCATE, file, fsyncs = if (sync) 1 else 0) {
            FileOutputStream(file, false).use { output -> if (sync) output.fd.sync() }
        }
        remember(file, Verified(0L, file.lastModified(), 0L))
    }

    /** Where the next record goes: the remembered valid end when the file is unchanged, else after a pass. */
    private fun appendOffset(file: File, length: Long): Long {
        val known = synchronized(verified) { verified[file.absolutePath] }
        if (known != null && known.length == length && known.lastModified == file.lastModified()) return known.validEnd
        val end = try {
            walk(file, length) { }
        } catch (corrupt: CorruptLogException) {
            Log.w(TAG, "$name: corrupt log, appending at EOF: ${corrupt.message}")
            return length
        }
        if (end < length) Log.w(TAG, "$name: dropping torn tail of ${length - end} bytes at offset=$end ${file.path}")
        return end
    }

    /**
     * Valid end of the first [length] bytes of [file], passing each readable record to [onRecord].
     * Throws [CorruptLogException] where the rules in the class comment say corruption.
     */
    private fun walk(file: File, length: Long, onRecord: (T) -> Unit): Long {
        var offset = 0L
        DataInputStream(BufferedInputStream(FileInputStream(file), 64 * 1024)).use { input ->
            while (length - offset >= HEADER_BYTES) {
                val size = input.readInt()
                if (size <= 0) return tornOrCorrupt(file, offset, length, "size=$size")
                val end = offset + HEADER_BYTES + size.toLong()
                if (end > length) {
                    if (size <= MAX_RECORD_BYTES) return offset
                    throw corruption(file, offset, "size=$size exceeds $MAX_RECORD_BYTES and runs past EOF")
                }
                val payload = ByteArray(size)
                input.readFully(payload)
                val record = try {
                    decode(payload)
                } catch (failure: Exception) {
                    return tornOrCorrupt(file, offset, length, "record of $size bytes does not decode", failure)
                }
                onRecord(record)
                offset = end
            }
        }
        return offset
    }

    private fun tornOrCorrupt(file: File, offset: Long, length: Long, reason: String, cause: Throwable? = null): Long =
        if (looksUnwritten(file, offset, length)) offset else throw corruption(file, offset, reason, cause)

    /**
     * True when [from, length) of [file], cut at sector boundaries, has a piece that is all zeros:
     * a sector that never reached the disk. The first piece starts at [from] (a zero size there is
     * an unwritten header), the last ends at EOF. Encoded records never contain an aligned sector of
     * zeros, and a size of zero is never written, so this does not match a record that is whole.
     */
    private fun looksUnwritten(file: File, from: Long, length: Long): Boolean =
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(from)
            val buffer = ByteArray(SECTOR_BYTES)
            var start = from
            while (start < length) {
                val end = minOf((start / SECTOR_BYTES + 1) * SECTOR_BYTES, length)
                val count = (end - start).toInt()
                raf.readFully(buffer, 0, count)
                if ((0 until count).all { buffer[it] == 0.toByte() }) return true
                start = end
            }
            false
        }

    /**
     * Copies [start, length) to `<log>.dropped-<start>` and fsyncs it before the append truncates it,
     * unless it is all zeros. A torn tail is never acknowledged data, but without a checksum damage
     * can look like one (PR9); the copy keeps that case recoverable. Returns whether it wrote one.
     */
    private fun preserveDroppedTail(file: File, raf: RandomAccessFile, start: Long, length: Long): Boolean {
        val bytes = ByteArray((length - start).toInt())
        raf.seek(start)
        raf.readFully(bytes)
        if (bytes.all { it == 0.toByte() }) return false
        val parent = file.absoluteFile.parentFile
        val target = generateSequence(0) { it + 1 }
            .map { index -> File(parent, "${file.name}.dropped-$start" + if (index == 0) "" else "-$index") }
            .first { !it.exists() }
        FileOutputStream(target).use { output ->
            output.write(bytes)
            output.fd.sync()
        }
        Log.w(TAG, "$name: kept ${bytes.size} dropped bytes in ${target.name}")
        return true
    }

    private fun remember(file: File, state: Verified) {
        synchronized(verified) { verified[file.absolutePath] = state }
    }

    private fun forget(file: File) {
        synchronized(verified) { verified.remove(file.absolutePath) }
    }

    private fun corruption(file: File, offset: Long, reason: String, cause: Throwable? = null): IOException =
        CorruptLogException("Corrupt $name log at offset=$offset ($reason): ${file.path}", cause)
}
