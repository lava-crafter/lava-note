// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.library.BrowserNote
import com.lavacrafter.notes.library.ui.NoteBrowser
import com.lavacrafter.notes.library.ui.NoteBrowserRelated
import com.lavacrafter.notes.references.ObjectIdentity
import com.lavacrafter.notes.references.ObjectKinds
import com.lavacrafter.notes.tasks.domain.TaskSnapshot
import com.lavacrafter.notes.tasks.sidebar.relatedObjects
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch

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
    /** Read only while this is shown; tasks tell which notes belong together. */
    taskSnapshots: Flow<TaskSnapshot>? = null,
) {
    // Without the tasks the rest of the list still works.
    val tasks by produceState<TaskSnapshot?>(null, taskSnapshots) { taskSnapshots?.catch { }?.collect { value = it } }
    val active = remember(notes) { notes.filter { it.deletedAt == null } }
    val related = remember(tasks, active, folders, currentNoteId) { relatedItems(tasks, active, folders, currentNoteId) }
    NoteBrowser(
        folders = folders, openNoteIds = openNoteIds, revealNoteId = revealNoteId, activationKey = activationKey, expansionState = expansionState,
        notes = remember(active) { active.map(::browserNote) }, related = related, recentAsCovers = true,
        onNoteSelected = { onNoteSelected(it.toLong()) },
        currentNoteId = currentNoteId?.toString(), recentNoteIds = recentNoteIds,
        onNoteDragStart = { id, title, point -> onNoteDragStart(id.toLong(), title, point) },
        onNoteDrag = onNoteDrag, onNoteDragEnd = onNoteDragEnd, onNoteDragCancel = onNoteDragCancel,
    )
}

private fun browserNote(note: NoteEntity): BrowserNote {
    val width = note.canvasWidth ?: 0f
    val height = note.canvasPageHeight ?: 0f
    return BrowserNote(
        note.id.toString(), note.title, note.folderId, note.previewPath, note.previewRevision,
        pageRatio = if (width > 0f && height > 0f) width / height else 0.707f,
    )
}

/** The names of the shared tasks are the caption. References use UUIDs, the browser this database's IDs. */
internal fun relatedItems(tasks: TaskSnapshot?, notes: List<NoteEntity>, folders: List<FolderEntity>, currentNoteId: Long?): List<NoteBrowserRelated> {
    val current = notes.firstOrNull { it.id == currentNoteId } ?: return emptyList()
    if (tasks == null) return emptyList()
    val notesByUuid = notes.associateBy { it.uuid }
    val foldersByUuid = folders.associateBy { it.uuid }
    return relatedObjects(tasks, ObjectIdentity(ObjectKinds.NOTE, current.uuid)) { identity ->
        if (identity.kind == ObjectKinds.NOTE) notesByUuid[identity.id]?.title else foldersByUuid[identity.id]?.name
    }.map { related ->
        NoteBrowserRelated(
            noteId = notesByUuid[related.identity.id]?.id?.toString().takeIf { related.identity.kind == ObjectKinds.NOTE },
            folderId = foldersByUuid[related.identity.id]?.id.takeIf { related.identity.kind == ObjectKinds.FOLDER },
            caption = related.taskTitles.joinToString(" · "),
        )
    }
}
