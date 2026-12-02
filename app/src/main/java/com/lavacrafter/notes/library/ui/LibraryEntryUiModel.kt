// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import com.lavacrafter.notes.data.FolderEntity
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
    val note: NoteEntity? = null,
    val folder: FolderEntity? = null,
    val contextActions: List<LavaContextAction>,
    val onOpen: () -> Unit,
    val selected: Boolean? = null,
    val selectionEnabled: Boolean = true,
)

/** [RECENTLY_OPENED] keeps the input order, so it is only offered where the caller supplies open order (Recent). */
enum class LibrarySort { NAME, CREATED, RECENTLY_OPENED }

internal fun List<LibraryEntryUiModel>.filteredAndSorted(
    query: String,
    sort: LibrarySort,
): List<LibraryEntryUiModel> {
    val matching = filter { it.title.contains(query.trim(), ignoreCase = true) }
    return when (sort) {
        LibrarySort.NAME -> matching.sortedWith(compareBy<LibraryEntryUiModel> { it.kind != LibraryEntryKind.FOLDER }
            // Stable sort: only identical titles tie, and those keep the repository order.
            .thenBy(NaturalNameOrder) { it.title })
        LibrarySort.CREATED -> matching.sortedWith(compareBy<LibraryEntryUiModel> { it.kind != LibraryEntryKind.FOLDER }
            .thenByDescending { it.createdAt ?: Long.MIN_VALUE })
        // sortedWith is stable: folders first, notes stay in the order the repository delivered.
        LibrarySort.RECENTLY_OPENED -> matching.sortedWith(compareBy { it.kind != LibraryEntryKind.FOLDER })
    }
}
