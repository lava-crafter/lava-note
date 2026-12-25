// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.library.ui.CreateFolder
import com.lavacrafter.notes.library.ui.FolderDestinations
import com.lavacrafter.notes.library.ui.FolderPickerAction
import com.lavacrafter.notes.library.ui.FolderPickerDialog
import com.lavacrafter.notes.ui.design.component.LavaDialog

internal fun trashChildren(folders: List<FolderEntity>, parentId: Long?): List<FolderEntity> {
    val ids = folders.mapTo(hashSetOf()) { it.id }
    return folders.filter { folder -> if (parentId == null) folder.parentId !in ids else folder.parentId == parentId }
}

internal fun trashBreadcrumb(folders: List<FolderEntity>, folderId: Long?): List<FolderEntity> {
    val byId = folders.associateBy { it.id }
    val result = mutableListOf<FolderEntity>()
    var cursor = folderId?.let(byId::get)
    while (cursor != null && result.none { it.id == cursor.id }) {
        result.add(0, cursor)
        cursor = cursor.parentId?.let(byId::get)
    }
    return result
}

internal fun canOpenLibraryNote(note: com.lavacrafter.notes.data.NoteEntity, selectedFolderId: Long?): Boolean =
    note.deletedAt == null && selectedFolderId != com.lavacrafter.notes.library.TRASH_FOLDER_ID

@Composable
internal fun TrashBreadcrumb(folders: List<FolderEntity>, folderId: Long?, onSelect: (Long?) -> Unit) {
    val path = trashBreadcrumb(folders, folderId)
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        TextButton(onClick = { onSelect(null) }) { Text(stringResource(R.string.home_trash)) }
        path.forEach { folder ->
            Text(" / ")
            TextButton(onClick = { onSelect(folder.id) }) { Text(folder.name) }
        }
        if (folderId != null) TextButton(onClick = {
            onSelect(path.getOrNull(path.lastIndex - 1)?.id)
        }) { Text(stringResource(R.string.trash_parent)) }
    }
}

@Composable
internal fun PermanentFolderDeleteDialog(folder: FolderEntity, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    LavaDialog(onDismissRequest = onDismiss, title = stringResource(R.string.trash_delete_folder_title),
        text = stringResource(R.string.trash_delete_folder_message, folder.name),
        onConfirm = onConfirm, confirmLabel = stringResource(R.string.home_delete_permanently), destructive = true)
}

/** The folder picker for what comes back from Trash. */
@Composable
internal fun TrashRestoreDestinationDialog(
    folders: List<FolderEntity>,
    onDismiss: () -> Unit,
    allowed: FolderDestinations = FolderDestinations { true },
    placed: Any? = null,
    onCreateFolder: CreateFolder? = null,
    onSelect: (Long?) -> Unit,
) {
    FolderPickerDialog(
        folders = folders,
        actions = listOf(FolderPickerAction("restore", stringResource(R.string.home_restore_here), onChosen = onSelect)),
        onDismiss = onDismiss,
        onCreateFolder = onCreateFolder,
        title = stringResource(R.string.trash_restore_to),
        allowed = allowed,
        placed = placed,
    )
}
