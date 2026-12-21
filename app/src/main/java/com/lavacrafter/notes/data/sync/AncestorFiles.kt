// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.sync

import android.util.Log
import com.lavacrafter.notes.data.fsyncDirectory
import com.lavacrafter.notes.sync.model.ContentHash
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/**
 * Common ancestor contents, one file per content named by its SHA-256 in hex and never changed
 * once written. The database refers to them by hash. A file is written and made durable before a
 * reference to it is committed, and deleted only after the last reference is gone, so a crash can
 * leave files nobody refers to ([deleteAllExcept] removes them) but never a reference without its
 * file. A file that is missing or does not match its name reads as no content; one that does not
 * match is deleted when read, so that the next [write] of that content stores it again.
 */
internal class AncestorFiles(val directory: File) {

    fun file(hash: ContentHash): File = File(directory, hash.toHex())

    /** Stores [content] under [hash] unless it is already there; durable when this returns. */
    fun write(hash: ContentHash, content: ByteArray) {
        require(hash.matches(content)) { "ancestor content does not match its hash" }
        val target = file(hash)
        // Already there, from another peer or an earlier write. Not read back: a damaged copy is
        // found and deleted when it is read, and written again the next time.
        if (target.isFile && target.length() == content.size.toLong()) return
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("cannot create ${directory.path}")
        val temporary = File(directory, "${hash.toHex()}$TEMPORARY_MARKER${UUID.randomUUID()}")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(content)
                output.fd.sync()
            }
            if (!temporary.renameTo(target)) throw IOException("cannot rename ${temporary.path} to ${target.name}")
        } finally {
            temporary.delete()
        }
        fsyncDirectory(directory)
    }

    /** The content stored under [hash], or null if its file is missing, unreadable or does not match. */
    fun read(hash: ContentHash): ByteArray? {
        val file = file(hash)
        val content = try {
            file.readBytes()
        } catch (e: IOException) {
            Log.w(TAG, "ancestor ${hash.toHex()} cannot be read: ${e.message}")
            return null
        }
        if (!hash.matches(content)) {
            Log.w(TAG, "ancestor ${hash.toHex()} does not match its hash (${content.size} bytes), deleting it")
            file.delete()
            return null
        }
        return content
    }

    fun delete(hash: ContentHash) {
        file(hash).delete()
    }

    /**
     * Deletes every file whose name is not in [keep] (hashes in hex), half-written ones included.
     * Returns how many it deleted.
     */
    fun deleteAllExcept(keep: Set<String>): Int {
        val files = directory.listFiles() ?: return 0
        var deleted = 0
        for (file in files) {
            if (file.name !in keep && file.delete()) deleted++
        }
        return deleted
    }

    /** The names of the files present, for tests. */
    fun names(): Set<String> = directory.list()?.toSet().orEmpty()

    private companion object {
        const val TAG = "SyncAncestorFiles"
        const val TEMPORARY_MARKER = ".tmp-"
    }
}
