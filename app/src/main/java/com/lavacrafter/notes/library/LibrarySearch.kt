// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteEntity

/** The folders and notes that a search looks at. */
internal data class LibraryContents(val folders: List<FolderEntity>, val notes: List<NoteEntity>) {
    /** Those whose name has [query] in it. */
    fun matching(query: String): LibraryContents {
        val text = query.trim()
        return LibraryContents(
            folders.filter { it.name.contains(text, ignoreCase = true) },
            notes.filter { it.title.contains(text, ignoreCase = true) },
        )
    }

    /** What is in the folder [folderId] and below it, without that folder itself. */
    fun below(folderId: Long): LibraryContents {
        val subfolders = FolderHierarchy(folders).descendants(folderId)
        val ids = subfolders.mapTo(hashSetOf(folderId)) { it.id }
        return LibraryContents(subfolders, notes.filter { it.folderId in ids })
    }
}
