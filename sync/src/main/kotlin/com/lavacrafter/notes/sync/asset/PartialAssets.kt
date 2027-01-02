// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.asset

import com.lavacrafter.notes.sync.model.ContentHash
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * The files whose transfer is not complete, in [directory], which holds nothing else and is on the same
 * file system as the notes. A later session goes on where one stopped: a file's name has the hash of the
 * complete content, and its length is how much has arrived. One process-wide instance; one session at a
 * time uses it.
 */
class PartialAssets(
    private val directory: File,
    /** Space that stays free on the disk; a file that would take from it is not fetched. */
    private val reserveBytes: Long = 256L shl 20,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Deletes the files not written to for [KEEP_MILLIS], and all but the [KEEP_FILES] newest. Not while one is written. */
    fun prune() {
        val files = directory.listFiles().orEmpty().map { it to it.lastModified() }.sortedByDescending { it.second }
        val oldest = clock() - KEEP_MILLIS
        files.filterIndexed { i, (_, modifiedAtMillis) -> i >= KEEP_FILES || modifiedAtMillis < oldest }.forEach { it.first.delete() }
    }

    /** What is there of [ref], the newest if [hash] is null and there are several. */
    internal fun find(ref: AssetRef, hash: ContentHash?): PartialAsset? {
        val prefix = prefix(ref)
        return directory.listFiles { _, name -> name.startsWith(prefix) && name.endsWith(SUFFIX) }.orEmpty()
            .sortedByDescending { it.lastModified() }
            .firstNotNullOfOrNull { file ->
                val found = ContentHash.fromHexOrNull(file.name.removePrefix(prefix).removeSuffix(SUFFIX))
                if (found == null || (hash != null && found != hash)) null else PartialAsset(file, found)
            }
    }

    /** To fetch [ref] from its start; what was there of the same content is deleted. */
    internal fun new(ref: AssetRef, hash: ContentHash): PartialAsset {
        directory.mkdirs()
        val file = File(directory, "${prefix(ref)}${hash.toHex()}$SUFFIX")
        file.delete()
        return PartialAsset(file, hash)
    }

    @Suppress("UsableSpace") // Android's StorageManager, which lint suggests, does not exist here.
    internal fun hasRoomFor(bytes: Long): Boolean = directory.usableSpace - reserveBytes >= bytes

    private fun prefix(ref: AssetRef) = ContentHash.of("${ref.noteUuid}/${ref.path}".toByteArray()).toHex() + "."

    companion object {
        const val KEEP_MILLIS = 7 * 24 * 60 * 60_000L
        const val KEEP_FILES = 3
        private const val SUFFIX = ".part"
    }
}

/** The part of a file with the hash [hash] that has arrived. */
internal class PartialAsset(val file: File, val hash: ContentHash) : Closeable {
    var size = file.length()
        private set
    private var output: FileOutputStream? = null

    /** Creates the file if need be, also for an empty [chunk]. */
    fun append(chunk: ByteArray) {
        val out = output ?: FileOutputStream(file, true).also { output = it }
        out.write(chunk)
        size += chunk.size
    }

    /** Makes what was written durable and reads all of it back; whether it is what [hash] says. */
    fun finishAndVerify(): Boolean {
        output?.fd?.sync()
        close()
        return file.inputStream().use(ContentHash::of) == hash
    }

    fun delete() {
        close()
        file.delete()
    }

    override fun close() {
        val out = output ?: return
        output = null
        try {
            out.close()
        } catch (_: IOException) {
            // The content is checked before it is used.
        }
    }
}
