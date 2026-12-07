// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/**
 * Staging files of the imports running in this process. An import writes its asset to
 * `<asset dir>/import-<uuid>.tmp` outside the note lock and renames it under the lock. Only this
 * process writes them, so a staging file nobody here owns is a leftover of a process that died.
 * GC skips every `.tmp` ([isImmutableNoteAssetFile]) and [NoteFileFreezer] skips staging names,
 * so a live one is never collected, backed up or copied with the note.
 */
internal object ImportStaging {
    private const val PREFIX = "import-"
    private const val SUFFIX = ".tmp"
    private val live: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Registered before the file exists, so a cleanup can never see it unowned. */
    fun newFile(directory: File): File =
        File(directory, "$PREFIX${UUID.randomUUID()}$SUFFIX").also { live += it.absolutePath }

    /** True for a name [newFile] gives, live or left over. */
    fun isStagingFileName(name: String): Boolean = name.startsWith(PREFIX) && name.endsWith(SUFFIX)

    fun release(file: File) {
        live -= file.absolutePath
    }

    /**
     * Deletes staging files in [directories] that no import of this process owns, and the
     * `<name>.webp.tmp` files older versions of the clipboard encoder left. Call under the note lock.
     */
    fun removeLeftovers(directories: List<File>): List<File> = directories.flatMap { directory ->
        directory.listFiles().orEmpty().filter { file ->
            file.isFile && file.absolutePath !in live && (
                isStagingFileName(file.name) ||
                    (file.name.startsWith("image_") && file.name.endsWith(".webp$SUFFIX"))
                )
        }.filter { file ->
            StorageWriteProbe.bracket(StorageWriteKind.DELETE_FILE, file) { file.delete() }
        }
    }
}

/**
 * An asset written and fsynced to a staging file, with the SHA-256 of its bytes. [publish] gives it
 * its final name under the note lock; [close] deletes whatever is left of the staging file and can
 * be called more than once.
 */
internal class StagedAsset(
    val file: File,
    /** Lower-case hex. */
    val sha256: String,
) : Closeable {
    /**
     * The target, when [publish] created it under a name nothing had. Only this file may be deleted
     * when the import then fails: one that was already there can be in use by other pages.
     */
    @Volatile
    var created: File? = null
        private set

    /** The name the asset is published under, so the same bytes get the same name. */
    fun assetName(extension: String): String = "$sha256.$extension"

    /**
     * Puts the asset at [target], which is named by [assetName], and fsyncs the directory, so a
     * page list or image placement committed after this never references a file a power cut could
     * lose. The caller holds the note lock.
     *
     * A [target] that already holds the asset's bytes is reused. Its directory is fsynced all the
     * same: the import that renamed it may have died before its own fsync. One that holds anything
     * else, or cannot be read, is damaged; [setAside] keeps a copy before the rename replaces it.
     */
    fun publish(target: File, setAside: (File) -> Unit) {
        check(file.isFile) { "no staging file ${file.path}" }
        val existed = target.exists()
        val reuse = existed && target.length() == file.length() && sha256OrNull(target) == sha256
        if (existed && !reuse) setAside(target)
        StorageWriteProbe.bracket(StorageWriteKind.ASSET_PUBLISH, target, fsyncs = 1) {
            if (!reuse) {
                if (!file.renameTo(target)) throw IOException("Cannot publish ${file.name} as ${target.absolutePath}")
                if (!existed) created = target
            }
            fsyncDirectory(requireNotNull(target.parentFile))
        }
    }

    private fun sha256OrNull(stored: File): String? = try {
        val digest = MessageDigest.getInstance("SHA-256")
        stored.inputStream().use { input ->
            val buffer = ByteArray(STAGING_COPY_BUFFER)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        digest.toHex()
    } catch (failure: IOException) {
        Log.w("ImportStaging", "cannot read ${stored.path}", failure)
        null
    }

    override fun close() {
        file.delete()
        ImportStaging.release(file)
    }
}

/**
 * Writes an imported asset to a new staging file in [directory] through [write], hashing it on the
 * way, then fsyncs it. Returns null when [write] reports failure; rethrows cancellation and I/O
 * failures after deleting the staging file. Never takes the note lock.
 */
internal suspend fun stageAsset(directory: File, write: suspend (OutputStream) -> Boolean): StagedAsset? {
    val file = ImportStaging.newFile(directory)
    var staged: StagedAsset? = null
    try {
        if (!file.createNewFile()) throw IOException("Staging file exists: ${file.absolutePath}")
        StorageWriteProbe.emit { StorageWriteEvent(StorageWriteKind.ASSET_STAGE, StorageWritePhase.BEFORE, file) }
        val digest = MessageDigest.getInstance("SHA-256")
        val written = FileOutputStream(file).use { output ->
            val hashing = DigestOutputStream(output, digest)
            write(hashing).also { ok ->
                if (ok) {
                    hashing.flush()
                    output.fd.sync()
                }
            }
        }
        if (!written) return null
        coroutineContext.ensureActive()
        StorageWriteProbe.emit {
            StorageWriteEvent(StorageWriteKind.ASSET_STAGE, StorageWritePhase.AFTER, file, file.length(), fsyncs = 1)
        }
        return StagedAsset(file, digest.toHex()).also { staged = it }
    } finally {
        if (staged == null) {
            file.delete()
            ImportStaging.release(file)
        }
    }
}

/**
 * Copies [sourceUri] into a staging file, checking for cancellation between 64 KiB chunks. Null
 * when the source cannot be opened or read; cancellation propagates.
 */
internal suspend fun stageCopy(context: Context, sourceUri: Uri, directory: File, tag: String): StagedAsset? {
    val job = coroutineContext[Job]
    val input = try {
        context.contentResolver.openInputStream(sourceUri)
    } catch (failure: Exception) {
        Log.w(tag, "cannot open source uri=$sourceUri", failure)
        null
    } ?: return null
    return try {
        input.use { source ->
            stageAsset(directory) { output ->
                val buffer = ByteArray(STAGING_COPY_BUFFER)
                while (true) {
                    job?.ensureActive()
                    val count = source.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
                true
            }
        }
    } catch (failure: Throwable) {
        // Throwable; stageAsset has already removed the staging file.
        if (failure is CancellationException) throw failure
        Log.e(tag, "failed to copy source uri=$sourceUri", failure)
        null
    }
}

private fun MessageDigest.toHex(): String = digest().joinToString("") { "%02x".format(Locale.ROOT, it) }

internal const val STAGING_COPY_BUFFER = 64 * 1024

/** Checks [job] before each read, so a decoder fed from it stops when the import is cancelled. */
internal class CancellableInputStream(private val delegate: InputStream, private val job: Job) : InputStream() {
    override fun read(): Int {
        job.ensureActive()
        return delegate.read()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        job.ensureActive()
        return delegate.read(buffer, offset, length)
    }

    override fun close() = delegate.close()
}

/** Checks [job] before each write, so an encoder writing to it stops when the import is cancelled. */
internal class CancellableOutputStream(output: OutputStream, private val job: Job) : FilterOutputStream(output) {
    override fun write(value: Int) {
        job.ensureActive()
        super.write(value)
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        job.ensureActive()
        out.write(buffer, offset, length)
    }
}
