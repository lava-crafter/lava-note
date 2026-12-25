// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.LibrarySort
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.library.NaturalNameOrder
import com.lavacrafter.notes.ui.design.component.LavaContextAction

enum class LibraryEntryKind { NOTE, FOLDER }

/** Low-cost library list model. It deliberately contains no content-derived metadata. */
data class LibraryEntryUiModel(
    val id: String,
    val kind: LibraryEntryKind,
    val title: String,
    val createdAt: Long?,
    val secondaryInfo: String?,
    /** Where it is, from the top level down, for a search that finds things in many places. */
    val path: String? = null,
    val note: NoteEntity? = null,
    val folder: FolderEntity? = null,
    val contextActions: List<LavaContextAction>,
    val onOpen: () -> Unit,
    val selected: Boolean? = null,
    val selectionEnabled: Boolean = true,
    /** In Trash: a note does not open there, so a tap offers its actions. */
    val deleted: Boolean = false,
    /** A note that is still being filled: it has no page to show and cannot be used yet. */
    val importing: Boolean = false,
)

/**
 * [openedOrder] maps a note id to its place among the opened notes, latest first; notes that were never
 * opened follow, newest first. Null keeps the input order, for a list that is already in open order.
 */
internal fun List<LibraryEntryUiModel>.filteredAndSorted(
    query: String,
    sort: LibrarySort,
    openedOrder: Map<Long, Int>? = null,
): List<LibraryEntryUiModel> {
    val matching = filter { it.title.contains(query.trim(), ignoreCase = true) }
    val foldersFirst = compareBy<LibraryEntryUiModel> { it.kind != LibraryEntryKind.FOLDER }
    // Stable sorts: entries that tie keep the repository order.
    return when (sort) {
        LibrarySort.NAME -> matching.sortedWith(foldersFirst.thenBy(NaturalNameOrder) { it.title })
        LibrarySort.CREATED -> matching.sortedWith(foldersFirst.thenByDescending { it.createdAt ?: Long.MIN_VALUE })
        LibrarySort.RECENTLY_OPENED -> matching.sortedWith(
            if (openedOrder == null) foldersFirst
            else foldersFirst.thenBy { entry -> entry.note?.let { openedOrder[it.id] } ?: Int.MAX_VALUE }
                .thenByDescending { it.createdAt ?: Long.MIN_VALUE },
        )
    }
}
