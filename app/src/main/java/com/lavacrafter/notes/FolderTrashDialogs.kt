package com.lavacrafter.notes

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.ListItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.data.FolderEntity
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

@Composable
internal fun TrashRestoreDestinationDialog(
    folders: List<FolderEntity>,
    onDismiss: () -> Unit,
    onSelect: (Long?) -> Unit,
) {
    val tree = remember(folders) { buildFolderTree(folders.filter { it.deletedAt == null }) }
    val maxHeight = folderDialogContentMaxHeight()
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.trash_restore_to)) },
        text = { LazyColumn(Modifier.heightIn(max = maxHeight)) {
            item { ListItem(headlineContent = { Text(stringResource(R.string.home_folder)) }, modifier = Modifier.clickable { onSelect(null) }) }
            items(tree, key = { it.folder.id }) { node ->
                ListItem(headlineContent = { Text(node.folder.name) },
                    modifier = Modifier.padding(start = (node.depth * 16).dp).clickable { onSelect(node.folder.id) })
            }
        } },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } })
}
