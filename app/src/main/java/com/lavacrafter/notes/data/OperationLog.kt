// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.os.Build
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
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
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * Append-only log of length-prefixed records: `[int32 big-endian size][size bytes]...`, no checksum.
 * Shared by the legacy `operation.bin` and the page-store `strokes.ops` shards.
 *
 * **Where the valid prefix ends.** Every append is fsynced before it is acknowledged, so a power
 * cut can only damage the last, unacknowledged append. What that damage looks like: a prefix of
 * the batch (process death), or a file size that reached the disk while some of the batch's
 * sectors did not, in any order (writeback is not ordered within a file); those read back as
 * zeros. Walking
 * the records from the start, the first record that is not usable ends the valid prefix:
 *  - fewer than 4 bytes left, or a size of 1..[MAX_RECORD_BYTES] whose payload runs past EOF: torn tail;
 *  - a size > [MAX_RECORD_BYTES]: a complete record is still read, because older writers had no
 *    limit; one running past EOF is corruption, since the current writer never produces it;
 *  - a size <= 0, or a complete record that does not decode: torn tail when the bytes from there to
 *    EOF contain an unwritten-looking sector piece (see [looksUnwritten]), corruption otherwise. A record
 *    that fails to decode with no zeroed sector after it was written whole and is damaged or from a
 *    newer format; dropping it would destroy data, so it is reported.
 * Without a checksum a torn tail and damage that happens to look like one cannot be told apart;
 * Until records carry a checksum, the bytes an append drops are first copied aside, durably, and the log
 * is not touched unless that copy succeeded (see [append]).
 *
 * **Reading** never changes the file and throws [IOException] on corruption.
 *
 * **Appending** truncates the torn tail, writes the batch and fsyncs once, so the truncation and the
 * batch become durable together, before the caller publishes anything that refers to them. An append
 * to a log with no record yet also fsyncs its directory (and any directory it had to create): the log
 * may have just been created, and its directory entry must not be lost once the batch is acknowledged. Every
 * record is checked against [MAX_RECORD_BYTES] (the reader's limit) and must not be empty (a zero
 * size marks an unwritten header) before it is written. A failure before the torn tail is cut leaves
 * the file as it was; a failure after it truncates back to where the batch started. A corrupt log
 * is refused with [CorruptOperationLogException] before anything is written: a record placed
 * after the corrupt one could never be read back, so accepting it would acknowledge a write that is
 * already lost. The caller repairs the shard from its other copy instead.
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
    /** Makes a new directory entry durable; replaceable so tests can fail it. */
    private val syncDirectory: (File) -> Unit = ::fsyncDirectory,
) {
    companion object {
        const val MAX_RECORD_BYTES = 2 * 1024 * 1024

        /** Smallest unit a power cut can leave unwritten. */
        const val SECTOR_BYTES = 512

        /**
         * Shortest run of zeros, short of a whole sector, taken as an unwritten sector. A valid log
         * has no longer run at a record start (a header has at most 3 leading zeros) or at EOF (a
         * record ends in a nonzero varint byte, the sign/exponent byte of a nonzero float, or a
         * fixed64 nonce), and encodeDefaults is off, so zero-valued fields are not written.
         */
        const val MIN_ZERO_PIECE_BYTES = 8
        private const val HEADER_BYTES = 4
        private const val COPY_BUFFER_BYTES = 64 * 1024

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
     * APPEND with one fsync, two more when a dropped tail had to be copied aside first (the copy and
     * its directory), and one more per directory entry an append to a log with no record yet makes durable
     * (the log's, and one per directory created for it). [droppedTailDirectory] gives the directory
     * for that copy, created only when there is one; by default it is the log's own directory.
     */
    fun append(file: File, records: List<T>, droppedTailDirectory: (() -> File)? = null): Long {
        if (records.isEmpty()) return 0L
        val createdDirectories = createDirectories(file.absoluteFile.parentFile)
        StorageWriteProbe.emit { StorageWriteEvent(StorageWriteKind.APPEND, StorageWritePhase.BEFORE, file) }
        var written = 0L
        var fsyncs = 1
        RandomAccessFile(file, "rw").use { raf ->
            val length = raf.length()
            val start = appendOffset(file, length)
            // Until the tail is cut, a failure must leave the file as it was: the tail may be the
            // only copy of damaged data when its copy failed (see [preserveDroppedTail]).
            var changed = false
            try {
                if (length > start) fsyncs += preserveDroppedTail(file, raf, start, length, droppedTailDirectory)
                changed = true
                if (length > start) raf.setLength(start)
                raf.seek(start)
                val output = DataOutputStream(BufferedOutputStream(Channels.newOutputStream(raf.channel)))
                records.forEach { record ->
                    val bytes = encode(record)
                    if (bytes.size > MAX_RECORD_BYTES) {
                        throw IOException("$name record of ${bytes.size} bytes exceeds $MAX_RECORD_BYTES: ${file.path}")
                    }
                    if (bytes.isEmpty()) throw IOException("$name record encodes to zero bytes: ${file.path}")
                    output.writeInt(bytes.size)
                    output.write(bytes)
                    written += HEADER_BYTES + bytes.size
                }
                output.flush()
                // Unlike a snapshot install, nothing else makes these bytes durable: a failed
                // fsync means the batch was not acknowledged.
                raf.fd.sync()
                // A log with no record yet may be one just created (here, by [reset], or by an append
                // killed before its fsync, which left only a torn header); ext4 and f2fs persist a new
                // entry with the file's fsync in practice, POSIX does not promise it. The caller's
                // commit may be the only thing that refers to these records.
                if (start == 0L) fsyncs += syncNewEntries(file, createdDirectories)
            } catch (failure: Throwable) {
                forget(file)
                if (changed) {
                    try {
                        raf.setLength(start)
                    } catch (rollback: IOException) {
                        failure.addSuppressed(rollback)
                    }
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

    /** Creates [directory] and its missing parents; returns those it created, outermost first. */
    private fun createDirectories(directory: File?): List<File> {
        if (directory == null) return emptyList()
        val missing = generateSequence(directory) { it.parentFile }.takeWhile { !it.exists() }.toList().asReversed()
        directory.mkdirs()
        return missing.filter(File::isDirectory)
    }

    /** fsyncs the directory holding [file] and the parent of each of [created]; returns how many. */
    private fun syncNewEntries(file: File, created: List<File>): Int {
        val directories = listOfNotNull(file.absoluteFile.parentFile) + created.asReversed().mapNotNull(File::getParentFile)
        directories.distinct().forEach(syncDirectory)
        return directories.distinct().size
    }

    /** Where the next record goes: the remembered valid end when the file is unchanged, else after a pass. */
    private fun appendOffset(file: File, length: Long): Long {
        val known = synchronized(verified) { verified[file.absolutePath] }
        if (known != null && known.length == length && known.lastModified == file.lastModified()) return known.validEnd
        // A corrupt log throws here, before the caller's batch touches the file.
        val end = walk(file, length) { }
        if (end < length) Log.w(TAG, "$name: dropping torn tail of ${length - end} bytes at offset=$end ${file.path}")
        return end
    }

    /**
     * Valid end of the first [length] bytes of [file], passing each readable record to [onRecord].
     * Throws [CorruptOperationLogException] where the rules in the class comment say corruption.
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
     * an unwritten header), the last ends at EOF; these two count only with at least
     * [MIN_ZERO_PIECE_BYTES] bytes, so the leading zeros of a header that straddles a boundary, or
     * the last bytes of a record, are not taken for a lost sector. Encoded records never contain an
     * aligned sector of zeros, and a size of zero is never written, so this does not match a record
     * that is whole.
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
                if (count >= MIN_ZERO_PIECE_BYTES && (0 until count).all { buffer[it] == 0.toByte() }) return true
                start = end
            }
            false
        }

    /**
     * Copies [start, length) to `<log>.dropped-<start>` (in the quarantine entry the caller names)
     * before the append truncates it, unless it is
     * all zeros. A torn tail is never acknowledged data, but without a checksum damage can look like
     * one; the copy keeps that case recoverable. The copy is streamed, fsynced, and its
     * directory entry fsynced before this returns, so a power cut after the truncation cannot leave
     * the cut bytes nowhere. On failure the partial copy is deleted and the exception propagates;
     * [append] then leaves the log untouched. Returns the fsyncs it made.
     */
    private fun preserveDroppedTail(
        file: File,
        raf: RandomAccessFile,
        start: Long,
        length: Long,
        directory: (() -> File)?,
    ): Int {
        val buffer = ByteArray(minOf(length - start, COPY_BUFFER_BYTES.toLong()).toInt())
        if (rangeIsZero(raf, start, length, buffer)) return 0
        val parent = directory?.invoke()?.absoluteFile ?: file.absoluteFile.parentFile
        val target = generateSequence(0) { it + 1 }
            .map { index -> File(parent, "${file.name}.dropped-$start" + if (index == 0) "" else "-$index") }
            .first { !it.exists() }
        try {
            FileOutputStream(target).use { output ->
                raf.seek(start)
                var remaining = length - start
                while (remaining > 0) {
                    val count = minOf(remaining, buffer.size.toLong()).toInt()
                    raf.readFully(buffer, 0, count)
                    output.write(buffer, 0, count)
                    remaining -= count
                }
                output.fd.sync()
            }
            syncDirectory(parent)
        } catch (failure: Throwable) {
            if (target.exists() && !target.delete()) {
                failure.addSuppressed(IOException("could not delete partial ${target.path}"))
            }
            throw failure
        }
        Log.w(TAG, "$name: kept ${length - start} dropped bytes in ${target.name}")
        return 2
    }

    private fun rangeIsZero(raf: RandomAccessFile, start: Long, length: Long, buffer: ByteArray): Boolean {
        raf.seek(start)
        var remaining = length - start
        while (remaining > 0) {
            val count = minOf(remaining, buffer.size.toLong()).toInt()
            raf.readFully(buffer, 0, count)
            for (index in 0 until count) if (buffer[index] != 0.toByte()) return false
            remaining -= count
        }
        return true
    }

    private fun remember(file: File, state: Verified) {
        synchronized(verified) { verified[file.absolutePath] = state }
    }

    private fun forget(file: File) {
        synchronized(verified) { verified.remove(file.absolutePath) }
    }

    private fun corruption(file: File, offset: Long, reason: String, cause: Throwable? = null): IOException =
        CorruptOperationLogException(file, "Corrupt $name log at offset=$offset ($reason): ${file.path}", cause)
}

/**
 * Makes the snapshots renamed into [directory] durable. Needed before emptying a log whose records
 * they hold: AtomicFile fsyncs the file but not its directory, so a power cut could keep the
 * truncation and lose the rename, leaving the old snapshot and no records.
 */
internal fun syncInstalledSnapshots(directory: File) {
    StorageWriteProbe.bracket(StorageWriteKind.DIRECTORY_SYNC, directory, fsyncs = 1) { fsyncDirectory(directory) }
}

/**
 * fsyncs [directory] so an entry created in it survives a power cut. fsync on a newly created file
 * does not promise that by POSIX (ext4 and f2fs happen to persist it in practice).
 */
internal fun fsyncDirectory(directory: File) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
    } else {
        val fd = try {
            Os.open(directory.path, OsConstants.O_RDONLY, 0)
        } catch (e: ErrnoException) {
            throw IOException("open ${directory.path}", e)
        }
        try {
            Os.fsync(fd)
        } catch (e: ErrnoException) {
            throw IOException("fsync ${directory.path}", e)
        } finally {
            try {
                Os.close(fd)
            } catch (_: ErrnoException) {
            }
        }
    }
}
