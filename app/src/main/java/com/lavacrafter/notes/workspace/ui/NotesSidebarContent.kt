// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.library.BrowserNote
import com.lavacrafter.notes.library.ui.NoteBrowser

@Composable
fun NotesSidebarContent(
    folders: List<FolderEntity>,
    notes: List<NoteEntity>,
    onNoteSelected: (Long) -> Unit,
    currentNoteId: Long? = null,
    recentNoteIds: List<Long> = emptyList(),
    onNoteDragStart: (Long, String, Offset) -> Unit = { _, _, _ -> },
    onNoteDrag: (Offset) -> Unit = {},
    onNoteDragEnd: () -> Unit = {},
    onNoteDragCancel: () -> Unit = {},
    openNoteIds: Set<String> = setOfNotNull(currentNoteId?.toString()),
    revealNoteId: String? = currentNoteId?.toString(),
    activationKey: String? = revealNoteId,
    expansionState: com.lavacrafter.notes.library.ui.NoteBrowserExpansionState = com.lavacrafter.notes.library.ui.rememberNoteBrowserExpansionState(),
) {
    NoteBrowser(
        folders = folders, openNoteIds = openNoteIds, revealNoteId = revealNoteId, activationKey = activationKey, expansionState = expansionState,
        notes = notes.filter { it.deletedAt == null }.map { BrowserNote(it.id.toString(), it.title, it.folderId) },
        onNoteSelected = { onNoteSelected(it.toLong()) },
        currentNoteId = currentNoteId?.toString(), recentNoteIds = recentNoteIds,
        onNoteDragStart = { id, title, point -> onNoteDragStart(id.toLong(), title, point) },
        onNoteDrag = onNoteDrag, onNoteDragEnd = onNoteDragEnd, onNoteDragCancel = onNoteDragCancel,
    )
}
