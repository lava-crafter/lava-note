// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.asset

import com.lavacrafter.notes.sync.model.ContentHash
import java.io.File
import java.io.FileInputStream

/**
 * The hashes of the files this process sent, so that each file is read for it once. A file counts as the
 * same while its length and modification time stay. Used from one thread at a time.
 */
class AssetHashes {
    private class Entry(val length: Long, val modifiedAtMillis: Long, val hash: ContentHash)

    private val entries = HashMap<String, Entry>()

    /** Opens [file]; returns it, at any position, with the hash of what was opened. */
    internal fun open(file: File): Pair<FileInputStream, ContentHash> {
        // Before it is opened: a file put in its place meanwhile then has another time than the entry.
        val length = file.length()
        val modifiedAtMillis = file.lastModified()
        val input = FileInputStream(file)
        try {
            val known = entries[file.absolutePath]?.takeIf { it.length == length && it.modifiedAtMillis == modifiedAtMillis }
            val hash = known?.hash ?: ContentHash.of(input).also { entries[file.absolutePath] = Entry(length, modifiedAtMillis, it) }
            return input to hash
        } catch (e: Throwable) {
            input.close()
            throw e
        }
    }
}
