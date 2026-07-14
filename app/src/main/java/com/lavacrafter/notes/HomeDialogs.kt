package com.lavacrafter.notes

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteEntity

enum class PickerMode { Move, Copy }

@Composable
fun NoteOptionsDialog(
    note: NoteEntity,
    onDismiss: () -> Unit,
    onDuplicate: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onRestore: () -> Unit,
    onMove: () -> Unit,
    onCopy: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (note.deletedAt != null) "Trash Options" else "Note Options") },
        text = {
            Column {
                if (note.deletedAt == null) {
                    DialogOption("Rename", onRename)
                    DialogOption("Duplicate", onDuplicate)
                    DialogOption("Move", onMove)
                    DialogOption("Copy to folder", onCopy)
                    DialogOption("Move to Trash", onDelete, isDestructive = true)
                } else {
                    DialogOption("Restore", onRestore)
                    DialogOption("Delete Permanently", onDelete, isDestructive = true)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun DialogOption(label: String, onClick: () -> Unit, isDestructive: Boolean = false) {
    ListItem(
        headlineContent = {
            Text(label, color = if (isDestructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
fun NoteNameDialog(
    title: String,
    initialName: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var noteName by remember(initialName) { mutableStateOf(initialName) }
    val trimmedName = noteName.trim()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = noteName,
                onValueChange = { noteName = it },
                label = { Text("Note name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(trimmedName) }, enabled = trimmedName.isNotBlank()) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun FolderPickerDialog(
    folders: List<FolderEntity>,
    onDismiss: () -> Unit,
    onFolderSelected: (Long?) -> Unit,
) {
    val folderTree = remember(folders) { buildFolderTree(folders) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Select Target Folder") },
        text = {
            Box(modifier = Modifier.heightIn(max = 400.dp)) {
                LazyColumn {
                    item {
                        ListItem(
                            headlineContent = { Text("None (All Notes)") },
                            leadingContent = { Icon(Icons.Default.Folder, null) },
                            modifier = Modifier.clickable { onFolderSelected(null) },
                        )
                    }
                    items(folderTree, key = { it.folder.id }) { node ->
                        val folder = node.folder
                        ListItem(
                            headlineContent = { Text(folder.name) },
                            leadingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (node.depth > 0) Spacer(Modifier.width((node.depth * 16).dp))
                                    Icon(
                                        folderIconOption(folder.iconName).icon,
                                        contentDescription = null,
                                        tint = folderIconColor(folder.iconColor),
                                    )
                                }
                            },
                            modifier = Modifier.clickable { onFolderSelected(folder.id) },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
