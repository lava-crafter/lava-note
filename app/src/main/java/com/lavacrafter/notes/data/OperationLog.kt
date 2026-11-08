package com.lavacrafter.notes.data

import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.Channels
import java.util.concurrent.ConcurrentHashMap

/**
 * Append-only log of length-prefixed records: `[int32 big-endian size][size bytes]...`, no checksum.
 * Shared by the legacy `operation.bin` and the page-store `strokes.ops` shards (#141 PR2: A1, A6).
 *
 * **Where the valid prefix ends.** Walking the records from the start:
 *  - fewer than 4 bytes left, or a size of 1..[MAX_RECORD_BYTES] whose payload runs past EOF: torn tail;
 *  - a size <= 0: torn tail when every byte from there to EOF is zero (a power cut can leave a
 *    zero-filled extension), corruption otherwise;
 *  - a size > [MAX_RECORD_BYTES]: a complete record is still read, because writers before PR2 had no
 *    limit; one running past EOF is corruption, since the current writer never produces it;
 *  - a complete record that does not decode: torn tail when no later record decodes, corruption
 *    otherwise.
 * Without a checksum a torn tail and damage at the end of the file look alike; PR9 adds a CRC.
 *
 * **Reading** never changes the file and throws [IOException] on corruption.
 *
 * **Appending** truncates the torn tail, writes the batch and fsyncs once, so the truncation and the
 * batch become durable together, before the caller publishes anything that refers to them. Every
 * record is checked against [MAX_RECORD_BYTES] (the reader's limit) before it is written; a failed
 * append truncates back to where it started. A corrupt log is not repaired here: the batch goes to
 * EOF as before PR2, and reads keep failing until PR3's isolation handles the file.
 *
 * Finding the tail costs a pass over the record headers. It runs on the first append to a file in
 * this instance; after that the instance remembers the length and mtime it left the file with and
 * scans again only if either changed (another writer, a restore, a failed write). The instance is
 * per store, so a new repository - a new process in the storage tests - starts with nothing verified.
 */
internal class OperationLog<T>(
    private val name: String,
    private val encode: (T) -> ByteArray,
    private val decode: (ByteArray) -> T,
) {
    companion object {
        const val MAX_RECORD_BYTES = 2 * 1024 * 1024
        private const val HEADER_BYTES = 4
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

    private data class Verified(val length: Long, val lastModified: Long)

    private val verified = ConcurrentHashMap<String, Verified>()

    /** Every readable record of an existing [file]. */
    fun read(file: File): Contents<T> {
        val length = file.length()
        val records = ArrayList<T>()
        var offset = 0L
        DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
            while (length - offset >= HEADER_BYTES) {
                val size = input.readInt()
                when (val step = classifyHeader(file, offset, size, length)) {
                    Step.Tail -> return Contents(records, offset, length)
                    is Step.Corrupt -> throw corruption(file, offset, step.reason)
                    Step.Complete -> Unit
                }
                val payload = ByteArray(size)
                input.readFully(payload)
                val record = try {
                    decode(payload)
                } catch (failure: Exception) {
                    val recordEnd = offset + HEADER_BYTES + size
                    if (!onlyTailFollows(file, recordEnd, length)) {
                        throw corruption(file, offset, "record of $size bytes does not decode", failure)
                    }
                    return Contents(records, offset, length)
                }
                records += record
                offset += HEADER_BYTES + size
            }
        }
        return Contents(records, offset, length)
    }

    /**
     * Appends [records] durably. Returns the bytes written; reported to [StorageWriteProbe] as one
     * APPEND with one fsync.
     */
    fun append(file: File, records: List<T>): Long {
        if (records.isEmpty()) return 0L
        file.parentFile?.mkdirs()
        StorageWriteProbe.emit { StorageWriteEvent(StorageWriteKind.APPEND, StorageWritePhase.BEFORE, file) }
        val key = file.absolutePath
        var written = 0L
        RandomAccessFile(file, "rw").use { raf ->
            val start = appendOffset(file, raf)
            try {
                if (raf.length() > start) raf.setLength(start)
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
                sync(raf.fd)
            } catch (failure: Throwable) {
                verified.remove(key)
                try {
                    raf.setLength(start)
                } catch (rollback: IOException) {
                    failure.addSuppressed(rollback)
                }
                throw failure
            }
        }
        verified[key] = Verified(file.length(), file.lastModified())
        StorageWriteProbe.emit {
            StorageWriteEvent(StorageWriteKind.APPEND, StorageWritePhase.AFTER, file, bytes = written, fsyncs = 1)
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
            FileOutputStream(file, false).use { output -> if (sync) sync(output.fd) }
        }
        verified[file.absolutePath] = Verified(0L, file.lastModified())
    }

    /** Where the next record goes: the file's end when this instance left it so, else after a scan. */
    private fun appendOffset(file: File, raf: RandomAccessFile): Long {
        val length = raf.length()
        val known = verified[file.absolutePath]
        if (known != null && known.length == length && known.lastModified == file.lastModified()) return length
        val end = scanForAppend(file, raf, length)
        if (end < length) {
            Log.w(TAG, "$name: dropping torn tail of ${length - end} bytes at offset=$end ${file.path}")
        }
        return end
    }

    /** Valid end of the log, reading only headers plus the last record(s) that must decode. */
    private fun scanForAppend(file: File, raf: RandomAccessFile, length: Long): Long {
        val starts = ArrayList<Long>()
        var offset = 0L
        while (length - offset >= HEADER_BYTES) {
            val size = readHeader(raf, offset)
            when (val step = classifyHeader(file, offset, size, length)) {
                Step.Tail -> break
                is Step.Corrupt -> {
                    Log.w(TAG, "$name: corrupt log, appending at EOF: ${step.reason} offset=$offset ${file.path}")
                    return length
                }
                Step.Complete -> {
                    starts += offset
                    offset += HEADER_BYTES + size
                }
            }
        }
        for (index in starts.indices.reversed()) {
            val start = starts[index]
            val size = readHeader(raf, start)
            if (decodes(raf, start, size)) return start + HEADER_BYTES + size
        }
        return 0L
    }

    private sealed interface Step {
        data object Complete : Step
        data object Tail : Step
        data class Corrupt(val reason: String) : Step
    }

    private fun classifyHeader(file: File, offset: Long, size: Int, length: Long): Step {
        val payloadEnd = offset + HEADER_BYTES + size.toLong()
        return when {
            size in 1..MAX_RECORD_BYTES -> if (payloadEnd <= length) Step.Complete else Step.Tail
            size > MAX_RECORD_BYTES ->
                if (payloadEnd <= length) Step.Complete
                else Step.Corrupt("size=$size exceeds $MAX_RECORD_BYTES and runs past EOF")
            zeroFrom(file, offset, length) -> Step.Tail
            else -> Step.Corrupt("size=$size followed by non-zero bytes")
        }
    }

    /** True when nothing from [from] on decodes or is corrupt, i.e. it is all part of a torn tail. */
    private fun onlyTailFollows(file: File, from: Long, length: Long): Boolean =
        RandomAccessFile(file, "r").use { raf ->
            var offset = from
            while (length - offset >= HEADER_BYTES) {
                val size = readHeader(raf, offset)
                when (classifyHeader(file, offset, size, length)) {
                    Step.Tail -> return true
                    is Step.Corrupt -> return false
                    Step.Complete -> if (decodes(raf, offset, size)) return false
                }
                offset += HEADER_BYTES + size
            }
            true
        }

    private fun decodes(raf: RandomAccessFile, start: Long, size: Int): Boolean {
        val payload = ByteArray(size)
        raf.seek(start + HEADER_BYTES)
        raf.readFully(payload)
        return try {
            decode(payload)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun readHeader(raf: RandomAccessFile, offset: Long): Int {
        val header = ByteArray(HEADER_BYTES)
        raf.seek(offset)
        raf.readFully(header)
        return ((header[0].toInt() and 0xff) shl 24) or ((header[1].toInt() and 0xff) shl 16) or
            ((header[2].toInt() and 0xff) shl 8) or (header[3].toInt() and 0xff)
    }

    private fun zeroFrom(file: File, offset: Long, length: Long): Boolean =
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(offset)
            val buffer = ByteArray(8192)
            var remaining = length - offset
            while (remaining > 0) {
                val read = raf.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (read <= 0) break
                for (index in 0 until read) if (buffer[index] != 0.toByte()) return false
                remaining -= read
            }
            true
        }

    private fun corruption(file: File, offset: Long, reason: String, cause: Throwable? = null) =
        IOException("Corrupt $name log at offset=$offset ($reason): ${file.path}", cause)

    /** Unlike the snapshot store, a failed fsync is not swallowed: the batch was not acknowledged. */
    private fun sync(fd: FileDescriptor) = fd.sync()
}
