// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.os.Build
import android.util.AtomicFile
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.protobuf.ProtoBuf
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Explicitly represents a persisted snapshot's state; unreadable data is never an empty value. */
internal sealed interface SnapshotReadResult<out T> {
    data object Missing : SnapshotReadResult<Nothing>
    data class Present<T>(val value: T) : SnapshotReadResult<T>
    data class Unreadable(val cause: Throwable) : SnapshotReadResult<Nothing>
    data class UnsupportedVersion(val version: Int) : SnapshotReadResult<Nothing>
}

/**
 * Shared gzip/protobuf snapshot I/O with AtomicFile writes and legacy recovery.
 * A backup is retained until the installed snapshot has been decoded successfully.
 */
@OptIn(ExperimentalSerializationApi::class)
internal class RecoverableCompressedSnapshotStore(private val proto: ProtoBuf) {
    fun <T> read(
        target: File,
        serializer: KSerializer<T>,
        versionOf: ((T) -> Int?)? = null,
        supportedVersions: Set<Int> = emptySet(),
    ): SnapshotReadResult<T> = synchronized(lockFor(target)) {
        readUnlocked(target, serializer, versionOf, supportedVersions)
    }

    private fun <T> readUnlocked(
        target: File,
        serializer: KSerializer<T>,
        versionOf: ((T) -> Int?)?,
        supportedVersions: Set<Int>,
    ): SnapshotReadResult<T> {
        val pendingNew = File("${target.path}.new")
        if (pendingNew.isFile) {
            val pendingResult = decode(pendingNew, serializer, versionOf, supportedVersions)
            if (pendingResult is SnapshotReadResult.Present) {
                restore(target, pendingNew)
                cleanupLegacyRecoveryFiles(target)
                return pendingResult
            }
        }
        val primary = decode(target, serializer, versionOf, supportedVersions)
        if (primary is SnapshotReadResult.Present) {
            cleanupLegacyRecoveryFiles(target)
            return primary
        }
        // Previous releases used .tmp/.bak; AtomicFile uses .new/.bak.
        val recovery = listOf(File("${target.path}.bak"), File("${target.path}.tmp"), File("${target.path}.new"))
            .asSequence()
            .filter { it.isFile }
            .map { file -> file to decode(file, serializer, versionOf, supportedVersions) }
            .firstOrNull { (_, result) -> result is SnapshotReadResult.Present }
        if (recovery != null) {
            val (file, result) = recovery
            restore(target, file)
            return result
        }
        return primary
    }

    fun <T> write(target: File, serializer: KSerializer<T>, value: T) = synchronized(lockFor(target)) {
        writeUnlocked(target, serializer, value)
    }

    private fun <T> writeUnlocked(target: File, serializer: KSerializer<T>, value: T) {
        target.parentFile?.mkdirs() ?: throw IOException("Snapshot file missing parent: $target")
        StorageWriteProbe.emit { StorageWriteEvent(StorageWriteKind.SNAPSHOT, StorageWritePhase.BEFORE, target) }
        val atomicFile = AtomicFile(target)
        var output: FileOutputStream? = null
        try {
            output = atomicFile.startWrite()
            val counter = CountingOutputStream(output)
            val gzip = GZIPOutputStream(counter)
            gzip.write(proto.encodeToByteArray(serializer, value))
            gzip.finish()
            gzip.flush()
            // A failed fsync fails the write; failWrite below leaves the old snapshot in place.
            // (This used to swallow SyncFailedException for Robolectric, whose descriptors are
            // real JVM files and sync fine, so on a device it only hid real I/O errors.)
            output.fd.sync()
            StorageWriteProbe.emit {
                StorageWriteEvent(
                    StorageWriteKind.SNAPSHOT, StorageWritePhase.STAGED, target,
                    bytes = counter.count, staging = stagingFile(target),
                )
            }
            atomicFile.finishWrite(output)
            output = null
            StorageWriteProbe.emit {
                StorageWriteEvent(StorageWriteKind.SNAPSHOT, StorageWritePhase.AFTER, target, counter.count, fsyncs = 1)
            }
        } catch (t: Throwable) {
            output?.let(atomicFile::failWrite)
            throw t
        }
    }

    /** Runs [action] under the lock every read and write of [target] takes (multi-file math source writes). */
    internal fun <T> transaction(target: File, action: () -> T): T = synchronized(lockFor(target), action)

    /**
     * Where AtomicFile holds the new bytes before [AtomicFile.finishWrite]: `<target>.new` from
     * API 30; before that it moves the old file to `<target>.bak` and writes the target itself.
     */
    private fun stagingFile(target: File): File =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) File("${target.path}.new") else target

    private class CountingOutputStream(private val delegate: java.io.OutputStream) : java.io.OutputStream() {
        var count = 0L
            private set

        override fun write(b: Int) { delegate.write(b); count += 1 }
        override fun write(b: ByteArray, off: Int, len: Int) { delegate.write(b, off, len); count += len }
        override fun flush() = delegate.flush()
        override fun close() = delegate.close()
    }

    private fun lockFor(target: File): Any = pathLocks.computeIfAbsent(target.absolutePath) { Any() }

    private companion object {
        // AtomicFile's .new is an active writer while the file is being replaced. All
        // snapshot store instances in the app/test process must coordinate before a reader
        // attempts recovery, otherwise it can steal the writer's .new file.
        val pathLocks = ConcurrentHashMap<String, Any>()
    }

    private fun <T> decode(
        file: File,
        serializer: KSerializer<T>,
        versionOf: ((T) -> Int?)?,
        supportedVersions: Set<Int>,
    ): SnapshotReadResult<T> {
        if (!file.exists()) return SnapshotReadResult.Missing
        return try {
            val value = GZIPInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
                proto.decodeFromByteArray(serializer, input.readBytes())
            }
            val version = versionOf?.invoke(value)
            if (version != null && supportedVersions.isNotEmpty() && version !in supportedVersions) {
                SnapshotReadResult.UnsupportedVersion(version)
            } else {
                SnapshotReadResult.Present(value)
            }
        } catch (t: Throwable) {
            SnapshotReadResult.Unreadable(t)
        }
    }

    private fun restore(target: File, recovered: File) {
        StorageWriteProbe.emit { StorageWriteEvent(StorageWriteKind.RESTORE, StorageWritePhase.BEFORE, target) }
        if (target.exists() && !target.delete()) throw IOException("Unable to replace unreadable snapshot ${target.name}")
        // Target gone, recovered bytes not yet in place: the window a crash here would expose.
        StorageWriteProbe.emit { StorageWriteEvent(StorageWriteKind.RESTORE, StorageWritePhase.STAGED, target) }
        if (!recovered.renameTo(target)) throw IOException("Unable to restore snapshot ${target.name}")
        StorageWriteProbe.emit { StorageWriteEvent(StorageWriteKind.RESTORE, StorageWritePhase.AFTER, target) }
    }

    private fun cleanupLegacyRecoveryFiles(target: File) {
        listOf(File("${target.path}.bak"), File("${target.path}.tmp"), File("${target.path}.new"))
            .filter { it.exists() }
            .forEach { file -> StorageWriteProbe.bracket(StorageWriteKind.DELETE_FILE, file) { file.delete() } }
    }
}
