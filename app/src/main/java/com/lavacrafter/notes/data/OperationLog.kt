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
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.zip.CRC32
import kotlin.random.Random

/**
 * Append-only log of records. Shared by the legacy `operation.bin`, the page-store `strokes.ops`
 * shards and `commit.log`.
 *
 * **Frames.** Each record is one frame, all integers big-endian:
 *
 * ```text
 * int32 magic         FRAME_MAGIC; negative, so readers that predate frames refuse the log
 * int32 size          of the payload, 1..MAX_RECORD_BYTES
 * int32 batch offset  from the first frame of the append that wrote it to this frame
 * int64 run           random and nonzero, chosen when the log is started empty; the same in every frame
 * int32 payload CRC32
 * int32 header CRC32  of the fields above and the frame's position in the file (int64)
 * payload
 * ```
 *
 * The position and the run keep leftover bytes of another place or of an earlier run from being
 * taken for a frame. There is no file header: its loss would hide that the log has frames at all.
 * A log that starts with anything but a frame was started by an older version; it keeps the format
 * below, for new records too, until it is emptied.
 *
 * **Where the valid prefix ends.** Every append is fsynced before it is acknowledged, so a power cut
 * can only damage the last, unacknowledged append. The first frame that is not whole ends the valid
 * prefix. It is a torn tail, which the next append removes, or corruption of acknowledged records:
 *  - When the caller knows what was acknowledged ([CommittedEnds], for page logs), anything missing
 *    before that end is corruption and everything after it is a torn tail.
 *  - Otherwise it is corruption if a whole frame of a later append follows: the next append starts
 *    only once the one before it is on disk. For this to hold across processes, the first
 *    append of an instance fsyncs what a killed process may have left unsynced ([syncBeforeFirstAppend]).
 *    Damage within the last acknowledged append is taken for a torn tail; see [append] for the copy kept.
 *  - A whole frame whose payload does not decode was written that way, by a newer version perhaps:
 *    corruption.
 *
 * **The older format**: `[int32 size][size bytes]...`, no checksum. Power-cut damage looks like a
 * prefix of the batch (process death), or a file size that reached the disk while some of the batch's
 * sectors did not, in any order (writeback is not ordered within a file); those read back as
 * zeros. The first record that is not usable ends the valid prefix:
 *  - fewer than 4 bytes left, or a size of 1..[MAX_RECORD_BYTES] whose payload runs past EOF: torn tail;
 *  - a size > [MAX_RECORD_BYTES]: a complete record is still read, because older writers had no
 *    limit; one running past EOF is corruption, since no later writer produces it;
 *  - a size <= 0, or a complete record that does not decode: torn tail when the bytes from there to
 *    EOF contain an unwritten-looking sector piece (see [looksUnwritten]), corruption otherwise. A record
 *    that fails to decode with no zeroed sector after it was written whole and is damaged or from a
 *    newer format; dropping it would destroy data, so it is reported.
 *  - if not even the first record is usable but there is a whole frame further on, it is a log of
 *    frames whose start is damaged.
 *
 * **Reading** never changes the file and throws [IOException] on corruption.
 *
 * **Appending** truncates the torn tail, writes the batch and fsyncs, so the truncation and the
 * batch become durable together, before the caller publishes anything that refers to them. A tail that
 * could be damage after all is first copied aside, durably, and the log is not touched unless that
 * copy succeeded. An append to a log with no record yet also fsyncs its directory (and any directory it
 * had to create): the log may have just been created, and its directory entry must not be lost once
 * the batch is acknowledged. Every record is checked against [MAX_RECORD_BYTES] (the reader's limit)
 * and must not be empty before it is written. A failure before the torn tail is cut leaves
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
    /** Not needed where every read and append passes [CommittedEnds]. */
    private val syncBeforeFirstAppend: Boolean = true,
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

        /** The last byte is the frame format's version. */
        const val FRAME_MAGIC = -0x34b3b0ff // 0xCB4C4F01
        const val FRAME_HEADER_BYTES = 28
        private const val COPY_BUFFER_BYTES = 64 * 1024

        /** Logs whose valid end is remembered; older entries only cost a rescan. */
        private const val VERIFIED_LIMIT = 256
        private const val TAG = "OperationLog"
        private val MAGIC_BYTES: ByteArray = ByteBuffer.allocate(HEADER_BYTES).putInt(FRAME_MAGIC).array()
    }

    /** Reads and writes frames, one at a time; a log has thousands, so it reuses its objects. */
    private class FrameCodec {
        /** Holds a frame header; the position its CRC also covers takes the CRC's place to compute it. */
        val bytes = ByteArray(FRAME_HEADER_BYTES - Int.SIZE_BYTES + Long.SIZE_BYTES)
        private val fields = ByteBuffer.wrap(bytes)
        private val crc = CRC32()

        /** Null when [bytes] is not a frame header written at [position]; overwrites [bytes]. */
        fun parseHeader(position: Long): Frame? {
            if (fields.getInt(0) != FRAME_MAGIC) return null
            val size = fields.getInt(4)
            val batchStart = position - fields.getInt(8)
            val run = fields.getLong(12)
            val payloadCrc = fields.getInt(20)
            if (fields.getInt(24) != headerCrc(position)) return null
            if (size !in 1..MAX_RECORD_BYTES || run == 0L || batchStart !in 0..position) return null
            return Frame(position, size, batchStart, run, payloadCrc)
        }

        fun putHeader(position: Long, payload: ByteArray, batchStart: Long, run: Long) {
            fields.putInt(0, FRAME_MAGIC).putInt(4, payload.size).putInt(8, Math.toIntExact(position - batchStart))
                .putLong(12, run).putInt(20, payloadCrc(payload))
            fields.putInt(24, headerCrc(position))
        }

        fun payloadCrc(payload: ByteArray): Int {
            crc.reset()
            crc.update(payload, 0, payload.size)
            return crc.value.toInt()
        }

        private fun headerCrc(position: Long): Int {
            fields.putLong(24, position)
            crc.reset()
            crc.update(bytes, 0, bytes.size)
            return crc.value.toInt()
        }
    }

    /** For each run of a log, where its last acknowledged append ended. */
    class CommittedEnds(private val byRun: Map<Long, Long>) {
        val isEmpty: Boolean get() = byRun.isEmpty()

        /** Zero for a run with nothing acknowledged. */
        fun endOf(run: Long): Long = byRun[run] ?: 0L
    }

    /** What an append left: the [bytes] it wrote, and where the log ends. [run] is zero for a log without frames. */
    class Appended(val bytes: Long, val run: Long, val end: Long)

    class Contents<T>(
        val records: List<T>,
        /** Offset where the last readable record ends. */
        val validEnd: Long,
        val length: Long,
        /** Zero for an empty log or one without frames. */
        val run: Long,
    ) {
        /** Bytes after the readable records: a torn tail that the next append removes. */
        val tornBytes: Long get() = length - validEnd
    }

    /** [run] is zero for an empty log or one without frames; [synced]: an append of this instance fsynced it. */
    private data class Verified(val length: Long, val lastModified: Long, val validEnd: Long, val run: Long, val synced: Boolean)

    private class Walked(val validEnd: Long, val run: Long)

    private class Frame(val position: Long, val size: Int, val batchStart: Long, val run: Long, val payloadCrc: Int) {
        val end: Long get() = position + FRAME_HEADER_BYTES + size
    }

    private val verified = object : LinkedHashMap<String, Verified>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Verified>?) = size > VERIFIED_LIMIT
    }

    /** Every readable record of an existing [file]. */
    fun read(file: File, committed: CommittedEnds? = null): Contents<T> {
        val length = file.length()
        val lastModified = file.lastModified()
        val records = ArrayList<T>()
        val walked = walk(file, length, committed) { records += it }
        rememberWalk(file, length, lastModified, walked)
        return Contents(records, walked.validEnd, length, walked.run)
    }

    /**
     * Appends [records] durably. Reported to [StorageWriteProbe] as one
     * APPEND with one fsync, one more for the first append of this instance to a log with frames (see
     * [syncBeforeFirstAppend]), two more when a dropped tail had to be copied aside first (the copy and
     * its directory), and one more per directory entry an append to a log with no record yet makes durable
     * (the log's, and one per directory created for it). [droppedTailDirectory] gives the directory
     * for that copy, created only when there is one; by default it is the log's own directory.
     */
    fun append(
        file: File,
        records: List<T>,
        committed: CommittedEnds? = null,
        droppedTailDirectory: (() -> File)? = null,
    ): Appended {
        require(records.isNotEmpty())
        val createdDirectories = createDirectories(file.absoluteFile.parentFile)
        StorageWriteProbe.emit { StorageWriteEvent(StorageWriteKind.APPEND, StorageWritePhase.BEFORE, file) }
        var written = 0L
        var fsyncs = 1
        val run: Long
        RandomAccessFile(file, "rw").use { raf ->
            val length = raf.length()
            val state = verifiedState(file, length, committed)
            val start = state.validEnd
            run = if (start == 0L) newRun() else state.run
            // Until the tail is cut, a failure must leave the file as it was: the tail may be the
            // only copy of damaged data when its copy failed (see [preserveDroppedTail]).
            var changed = false
            try {
                if (syncBeforeFirstAppend && state.run != 0L && !state.synced) {
                    raf.fd.sync()
                    fsyncs += 1
                }
                if (length > start) {
                    Log.w(TAG, "$name: dropping torn tail of ${length - start} bytes at offset=$start ${file.path}")
                    // Nothing after the committed end was ever acknowledged.
                    val provablyTorn = committed != null && state.run != 0L
                    if (!provablyTorn) fsyncs += preserveDroppedTail(file, raf, start, length, droppedTailDirectory)
                }
                changed = true
                if (length > start) raf.setLength(start)
                raf.seek(start)
                val frames = FrameCodec()
                val output = DataOutputStream(BufferedOutputStream(Channels.newOutputStream(raf.channel)))
                records.forEach { record ->
                    val bytes = encode(record)
                    if (bytes.size > MAX_RECORD_BYTES) {
                        throw IOException("$name record of ${bytes.size} bytes exceeds $MAX_RECORD_BYTES: ${file.path}")
                    }
                    if (bytes.isEmpty()) throw IOException("$name record encodes to zero bytes: ${file.path}")
                    if (run != 0L) {
                        frames.putHeader(start + written, bytes, start, run)
                        output.write(frames.bytes, 0, FRAME_HEADER_BYTES)
                        written += FRAME_HEADER_BYTES
                    } else {
                        output.writeInt(bytes.size)
                        written += HEADER_BYTES
                    }
                    output.write(bytes)
                    written += bytes.size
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
        remember(file, Verified(end, file.lastModified(), end, run, synced = true))
        StorageWriteProbe.emit {
            StorageWriteEvent(StorageWriteKind.APPEND, StorageWritePhase.AFTER, file, bytes = written, fsyncs = fsyncs)
        }
        return Appended(written, run, end)
    }

    /**
     * Copies aside what a [reset] about to follow would drop without any reader having seen it, as
     * [append] does. A corrupt log is left to the caller, who met the corruption when reading it.
     */
    fun keepDroppedTail(file: File, directory: (() -> File)? = null) {
        if (!file.isFile) return
        RandomAccessFile(file, "r").use { raf ->
            val length = raf.length()
            val start = try {
                verifiedState(file, length, committed = null).validEnd
            } catch (_: CorruptOperationLogException) {
                return
            }
            if (length > start) preserveDroppedTail(file, raf, start, length, directory)
        }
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
        remember(file, Verified(0L, file.lastModified(), 0L, run = 0L, synced = sync))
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

    /** The log as remembered when the file is unchanged, else after a pass; a corrupt log throws. */
    private fun verifiedState(file: File, length: Long, committed: CommittedEnds?): Verified {
        val lastModified = file.lastModified()
        val known = synchronized(verified) { verified[file.absolutePath] }
        if (known != null && known.length == length && known.lastModified == lastModified &&
            (committed == null || committed.endOf(known.run) <= known.validEnd) &&
            // A file put in this one's place within the clock's resolution: frames of a wrong run would be lost.
            (known.validEnd == 0L || runOfFirstFrame(file) == known.run)
        ) {
            return known
        }
        return rememberWalk(file, length, lastModified, walk(file, length, committed) { })
    }

    /**
     * Valid end of the first [length] bytes of [file], passing each readable record to [onRecord].
     * Throws [CorruptOperationLogException] where the rules in the class comment say corruption.
     */
    private fun walk(file: File, length: Long, committed: CommittedEnds?, onRecord: (T) -> Unit): Walked {
        if (length == 0L) return Walked(0L, 0L)
        val start = DataInputStream(FileInputStream(file)).use { if (length >= HEADER_BYTES) it.readInt() else 0 }
        if (start == FRAME_MAGIC) return walkFrames(file, length, committed, onRecord)
        var records = 0
        // Only asked when the first record is unusable, so no record has been passed on yet.
        fun startsDamaged() = records == 0 && findFrame(file, 0L, length) { true } != null
        val end = try {
            walkUnframed(file, length) { records += 1; onRecord(it) }
        } catch (corrupt: CorruptOperationLogException) {
            if (startsDamaged()) return walkFrames(file, length, committed, onRecord)
            throw corrupt
        }
        if (startsDamaged()) return walkFrames(file, length, committed, onRecord)
        if (records == 0 && committed != null && !committed.isEmpty) {
            throw corruption(file, 0L, "acknowledged records are unreadable")
        }
        return Walked(end, 0L)
    }

    private fun walkFrames(file: File, length: Long, committed: CommittedEnds?, onRecord: (T) -> Unit): Walked {
        var offset = 0L
        var run = 0L
        // Of a first frame whose header is whole but whose payload is not.
        var firstRun = 0L
        DataInputStream(BufferedInputStream(FileInputStream(file), 64 * 1024)).use { input ->
            val frames = FrameCodec()
            while (length - offset >= FRAME_HEADER_BYTES) {
                input.readFully(frames.bytes, 0, FRAME_HEADER_BYTES)
                val frame = frames.parseHeader(offset) ?: break
                if (run != 0L && frame.run != run) break
                if (run == 0L) firstRun = frame.run
                if (frame.end > length) break
                val payload = ByteArray(frame.size)
                input.readFully(payload)
                if (frames.payloadCrc(payload) != frame.payloadCrc) break
                val record = try {
                    decode(payload)
                } catch (failure: Exception) {
                    throw corruption(file, offset, "record of ${frame.size} bytes does not decode", failure)
                }
                onRecord(record)
                run = frame.run
                offset = frame.end
            }
        }
        if (committed != null) {
            val knownRun = sequenceOf({ run }, { firstRun }, { findFrame(file, 0L, length) { true }?.run ?: 0L })
                .map { it() }.firstOrNull { it != 0L } ?: 0L
            // With no run to go by, the log may be any of those the commits name.
            val damaged = if (knownRun != 0L) committed.endOf(knownRun) > offset else !committed.isEmpty
            if (damaged) throw corruption(file, offset, "acknowledged records are missing from here")
        } else if (offset < length && findFrame(file, offset + 1, length) { it.batchStart > offset && (run == 0L || it.run == run) } != null) {
            throw corruption(file, offset, "damaged frame before a later append")
        }
        return Walked(offset, run)
    }

    /** The first whole frame at or after [from] that [accept] takes; looks at every position. */
    private fun findFrame(file: File, from: Long, length: Long, accept: (Frame) -> Boolean): Frame? =
        RandomAccessFile(file, "r").use { raf ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            val frames = FrameCodec()
            var start = from
            while (length - start >= FRAME_HEADER_BYTES) {
                val count = minOf(length - start, buffer.size.toLong()).toInt()
                raf.seek(start)
                raf.readFully(buffer, 0, count)
                for (index in 0..count - HEADER_BYTES) {
                    if (buffer[index] != MAGIC_BYTES[0] || (1 until HEADER_BYTES).any { buffer[index + it] != MAGIC_BYTES[it] }) continue
                    val position = start + index
                    if (length - position < FRAME_HEADER_BYTES) break
                    raf.seek(position)
                    raf.readFully(frames.bytes, 0, FRAME_HEADER_BYTES)
                    val frame = frames.parseHeader(position)?.takeIf { it.end <= length && accept(it) } ?: continue
                    val payload = ByteArray(frame.size)
                    raf.readFully(payload)
                    if (frames.payloadCrc(payload) == frame.payloadCrc) return frame
                }
                // A magic number may straddle the two reads.
                start += count - (HEADER_BYTES - 1)
            }
            null
        }

    /**
     * What [salvage] found. [damaged]: bytes that are not a whole record lie between records, so
     * records acknowledged before later ones are lost. [tornTail]: the log ends in bytes that are not
     * a whole record, as an interrupted append leaves them.
     */
    class Salvaged<T>(val records: List<T>, val damaged: Boolean, val tornTail: Boolean = false)

    /**
     * Every whole record of [file] in file order, also those after damage, for recovery when the
     * rules of [read] would stop early or the commits that vouch for records are lost. It does not
     * know what was acknowledged, so it also returns what an interrupted append left. A log of the
     * older format gives the records before its first unusable one.
     */
    fun salvage(file: File): Salvaged<T> {
        val length = if (file.isFile) file.length() else 0L
        if (length == 0L) return Salvaged(emptyList(), damaged = false)
        if (!startsWithFrame(file) && findFrame(file, 0L, length) { true } == null) {
            val records = ArrayList<T>()
            return try {
                Salvaged(records, damaged = false, tornTail = walkUnframed(file, length) { records += it } < length)
            } catch (_: IOException) {
                Salvaged(records, damaged = true)
            }
        }
        val records = ArrayList<T>()
        var damaged = false
        var tornTail = false
        RandomAccessFile(file, "r").use { raf ->
            val frames = FrameCodec()
            var offset = 0L
            while (length - offset >= FRAME_HEADER_BYTES) {
                raf.seek(offset)
                raf.readFully(frames.bytes, 0, FRAME_HEADER_BYTES)
                var frame = frames.parseHeader(offset)?.takeIf { it.end <= length }
                var payload = frame?.let { ByteArray(it.size).also(raf::readFully) }
                if (frame == null || payload == null || frames.payloadCrc(payload) != frame.payloadCrc) {
                    frame = findFrame(file, offset + 1, length) { true }
                    if (frame == null) {
                        tornTail = true
                        break
                    }
                    damaged = true
                    raf.seek(frame.position + FRAME_HEADER_BYTES)
                    payload = ByteArray(frame.size).also(raf::readFully)
                }
                try {
                    records += decode(payload)
                } catch (_: Exception) {
                    damaged = true
                }
                offset = frame.end
            }
            if (offset < length) tornTail = true
        }
        return Salvaged(records, damaged, tornTail)
    }

    /** False for an empty log and for one of the older format. */
    fun startsWithFrame(file: File): Boolean = runOfFirstFrame(file) != 0L

    /** Zero when the log does not start with a frame. */
    private fun runOfFirstFrame(file: File): Long = RandomAccessFile(file, "r").use { raf ->
        if (raf.length() < FRAME_HEADER_BYTES) return 0L
        val frames = FrameCodec()
        raf.readFully(frames.bytes, 0, FRAME_HEADER_BYTES)
        frames.parseHeader(0L)?.run ?: 0L
    }

    private fun newRun(): Long {
        while (true) Random.nextLong().takeIf { it != 0L }?.let { return it }
    }

    private fun walkUnframed(file: File, length: Long, onRecord: (T) -> Unit): Long {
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
     * all zeros. A torn tail is never acknowledged data, but damage to the last append can look like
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

    private fun rememberWalk(file: File, length: Long, lastModified: Long, walked: Walked): Verified {
        val known = synchronized(verified) { verified[file.absolutePath] }
        val synced = known != null && known.synced && known.length == length && known.lastModified == lastModified
        return Verified(length, lastModified, walked.validEnd, walked.run, synced).also { remember(file, it) }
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
