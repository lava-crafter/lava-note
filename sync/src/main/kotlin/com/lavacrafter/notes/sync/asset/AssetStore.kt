// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.asset

import com.lavacrafter.notes.sync.model.ContentHash
import java.io.File

/** A file of a note, by its path in the note: `pdf/<name>` or `images/<name>`. */
data class AssetRef(val noteUuid: String, val path: String) {
    /** The hash in a name like `<sha256>.pdf`; null for the names older versions gave. */
    val nameHash: ContentHash? get() = ContentHash.fromHexOrNull(path.substringAfterLast('/').substringBefore('.'))
}

/** The notes' files. The app implements it for one peer; only the session's thread calls it. */
interface AssetStore {
    /** What the notes refer to and lack, and this peer may be asked for. Leaves out what cannot be read. */
    fun missing(): List<AssetRef>

    /** The file to give this peer; null when there is none or the peer may not have it. */
    fun file(ref: AssetRef): File?

    /**
     * Moves [verified], a complete file with the hash [hash], into the note. Returns false when the note is
     * gone. What is left of [verified] after either answer is deleted. Throws an [IOException] when the file
     * cannot be moved there; it is kept for a later session.
     */
    fun add(ref: AssetRef, verified: File, hash: ContentHash): Boolean
}
