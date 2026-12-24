// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/**
 * A stored file that cannot be read as what it should be: undecodable, an unsupported version,
 * missing although its generation was published, or a log with a corrupt record.
 * [file] lets the repository decide which copy is damaged and what can rebuild it. Other I/O
 * failures (no space, permissions, a failed fsync) stay plain [IOException]s: retrying or
 * rebuilding would not help with those.
 */
internal open class StorageCorruptionException(
    val file: File,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * [file] could not be read, but nothing says its content is damaged: a newer version of the app wrote
 * it, or there was no memory or file descriptor to read it with. A repair would replace it with less,
 * so nothing is repaired because of it, and no repair of other damage goes past it.
 */
internal class UnreadableUndamagedFileException(file: File, message: String, cause: Throwable? = null) :
    StorageCorruptionException(file, message, cause)

/** Thrown before an append writes anything: records after a corrupt one could never be read back. */
internal class CorruptOperationLogException(file: File, message: String, cause: Throwable? = null) :
    StorageCorruptionException(file, message, cause)

/**
 * `notes/<noteId>/quarantine/`: what a repair or reconciliation would otherwise have deleted.
 * Each event gets its own entry directory, `<epochMillis>-<reason>[-n]`, holding the kept files and
 * a `reason.txt` with where they came from. Nothing reads entries back, and nothing deletes them
 * but a repair that failed and makes a newer copy; they exist so that damage that only looks like garbage can still be recovered by hand.
 *
 * Every entry, its files and its directory entries are fsynced before the caller goes on to
 * delete or overwrite the original.
 */
internal class NoteQuarantine(
    private val fileStore: NoteContentFileStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val syncDirectory: (File) -> Unit = ::fsyncDirectory,
) {
    private companion object {
        const val TAG = "NoteQuarantine"
        const val COPY_BUFFER_BYTES = 64 * 1024
    }

    /** Creates a new, empty, durable entry directory. */
    fun newEntry(noteId: Long, reason: String, detail: String): File {
        val root = fileStore.quarantineDir(noteId)
        val rootCreated = !root.isDirectory
        if (rootCreated && !root.mkdirs() && !root.isDirectory) throw IOException("Unable to create ${root.path}")
        if (rootCreated) syncDirectory(root.absoluteFile.parentFile)
        val base = "${clock()}-${reason.sanitize()}"
        val entry = generateSequence(0) { it + 1 }
            .map { index -> File(root, if (index == 0) base else "$base-$index") }
            .first { !it.exists() }
        if (!entry.mkdir()) throw IOException("Unable to create ${entry.path}")
        syncDirectory(root)
        writeBytes(entry, "reason.txt", "$reason\n$detail\n".toByteArray())
        Log.w(TAG, "quarantine noteId=$noteId entry=${entry.name}: $detail")
        return entry
    }

    /** The names of what was ever set aside of the note for [reason]. */
    fun entries(noteId: Long, reason: String): Set<String> {
        val name = Regex("[0-9]+-${Regex.escape(reason.sanitize())}(-[0-9]+)?")
        val root = fileStore.quarantineDir(noteId)
        // Null for a directory that is there means that it cannot be read, not that it is empty.
        val present = root.list() ?: if (root.exists()) throw IOException("Unable to list ${root.path}") else emptyArray()
        return present.filterTo(sortedSetOf(), name::matches)
    }

    /** Streams [source] into [entry] as [name]; a missing source is recorded, not an error. */
    fun copyFile(entry: File, source: File, name: String = source.name) {
        if (!source.isFile) {
            appendNote(entry, "missing: ${source.path}")
            return
        }
        val target = File(entry, name.sanitize())
        FileInputStream(source).use { input ->
            FileOutputStream(target).use { output ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
                output.fd.sync()
            }
        }
        syncDirectory(entry)
    }

    /**
     * Keeps a copy of a content-named [asset] whose bytes are wrong, before an import replaces it.
     * Unlike other entries only an attempt: the import holds the right bytes, so a damaged file that
     * cannot be copied (unreadable, no space) must not stop it. A partial copy is removed.
     */
    fun keepReplacedAsset(noteId: Long, asset: File) {
        var entry: File? = null
        try {
            entry = newEntry(noteId, "asset", "replaced ${asset.path} length=${asset.length()}")
            copyFile(entry, asset)
        } catch (failure: IOException) {
            Log.w(TAG, "cannot keep damaged asset noteId=$noteId ${asset.path}", failure)
            entry?.deleteRecursively()
        }
    }

    fun writeBytes(entry: File, name: String, bytes: ByteArray) {
        FileOutputStream(File(entry, name.sanitize())).use { output ->
            output.write(bytes)
            output.fd.sync()
        }
        syncDirectory(entry)
    }

    private fun appendNote(entry: File, line: String) {
        FileOutputStream(File(entry, "reason.txt"), true).use { output ->
            output.write("$line\n".toByteArray())
            output.fd.sync()
        }
    }

    private fun String.sanitize(): String = replace(Regex("[^A-Za-z0-9._-]"), "_")
}
