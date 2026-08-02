package com.lavacrafter.notes

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.library.MAX_FOLDER_NAME_CODE_POINTS
import com.lavacrafter.notes.library.folderNameCodePointCount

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
fun FolderOptionsDialog(
    folder: FolderEntity,
    duplicateInProgress: Boolean,
    onDismiss: () -> Unit,
    onRename: () -> Unit,
    onChangeAppearance: () -> Unit,
    onMove: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Folder Options") },
        text = {
            Column {
                Text(folder.name, style = MaterialTheme.typography.titleMedium)
                DialogOption("Rename", onRename)
                DialogOption("Change icon/color", onChangeAppearance)
                DialogOption("Move", onMove)
                DialogOption(
                    label = "Duplicate",
                    onClick = onDuplicate,
                    enabled = !duplicateInProgress,
                    supportingText = if (duplicateInProgress) "In progress" else null,
                )
                DialogOption("Delete", onDelete, isDestructive = true)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun DialogOption(
    label: String,
    onClick: () -> Unit,
    isDestructive: Boolean = false,
    enabled: Boolean = true,
    supportingText: String? = null,
) {
    val textColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        isDestructive -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }
    ListItem(
        headlineContent = { Text(label, color = textColor) },
        supportingContent = supportingText?.let { text ->
            { Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        },
        modifier = Modifier
            .semantics { contentDescription = "Action $label" }
            .clickable(enabled = enabled, onClick = onClick),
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
            TextButton(onClick = { onConfirm(trimmedName) }, enabled = trimmedName.isNotBlank()) {
                Text(confirmLabel)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun FolderNameDialog(
    folder: FolderEntity,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var folderName by remember(folder.id, folder.name) { mutableStateOf(folder.name) }
    val trimmedName = folderName.trim()
    val nameCodePoints = trimmedName.folderNameCodePointCount()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename Folder") },
        text = {
            OutlinedTextField(
                value = folderName,
                onValueChange = { folderName = it },
                label = { Text("Folder name") },
                supportingText = { Text("$nameCodePoints / $MAX_FOLDER_NAME_CODE_POINTS") },
                isError = nameCodePoints > MAX_FOLDER_NAME_CODE_POINTS,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(trimmedName) },
                enabled = trimmedName.isNotBlank() &&
                    nameCodePoints <= MAX_FOLDER_NAME_CODE_POINTS &&
                    trimmedName != folder.name,
            ) {
                Text("Rename")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun FolderAppearanceDialog(
    folder: FolderEntity,
    onDismiss: () -> Unit,
    onConfirm: (iconName: String, iconColor: String) -> Unit,
) {
    var selectedIconName by remember(folder.id, folder.iconName) {
        mutableStateOf(folderIconOption(folder.iconName).name)
    }
    var selectedIconColor by remember(folder.id, folder.iconColor) {
        mutableStateOf(folder.iconColor)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Change Folder Appearance") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                FolderAppearancePicker(
                    selectedIconName = selectedIconName,
                    selectedIconColor = selectedIconColor,
                    onIconSelected = { selectedIconName = it },
                    onColorSelected = { selectedIconColor = it },
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(selectedIconName, selectedIconColor) },
                enabled = selectedIconName != folder.iconName || selectedIconColor != folder.iconColor,
            ) {
                Text("Save")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun FolderAppearancePicker(
    selectedIconName: String,
    selectedIconColor: String,
    onIconSelected: (String) -> Unit,
    onColorSelected: (String) -> Unit,
) {
    Text("Icon", style = MaterialTheme.typography.labelMedium)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FolderIconOptions.chunked(2).forEach { rowOptions ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rowOptions.forEach { option ->
                    FilterChip(
                        selected = selectedIconName == option.name,
                        onClick = { onIconSelected(option.name) },
                        label = {},
                        leadingIcon = {
                            Icon(
                                option.icon,
                                contentDescription = null,
                                modifier = Modifier.size(22.dp),
                                tint = folderIconColor(selectedIconColor),
                            )
                        },
                        modifier = Modifier.semantics {
                            contentDescription = "Folder icon ${option.label}"
                        },
                    )
                }
            }
        }
    }
    Text("Color", style = MaterialTheme.typography.labelMedium)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FolderIconColors.chunked(4).forEach { colors ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                colors.forEach { colorValue ->
                    FilterChip(
                        selected = selectedIconColor == colorValue,
                        onClick = { onColorSelected(colorValue) },
                        label = {},
                        leadingIcon = {
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .background(folderIconColor(colorValue), CircleShape),
                            )
                        },
                        modifier = Modifier.semantics {
                            contentDescription = "Folder color $colorValue"
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun MoveFolderDialog(
    folder: FolderEntity,
    folders: List<FolderEntity>,
    onDismiss: () -> Unit,
    onConfirm: (Long?) -> Unit,
) {
    val targets = remember(folders, folder.id) {
        buildMoveFolderTargets(folders, folder.id)
    }
    val validTargetIds = remember(targets) { targets.map { it.folder.id }.toSet() }
    var selectedParentId by remember(folder.id, folder.parentId) { mutableStateOf(folder.parentId) }
    val selectedTargetIsValid = selectedParentId?.let(validTargetIds::contains) ?: true

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Move Folder") },
        text = {
            Box(modifier = Modifier.heightIn(max = 400.dp)) {
                LazyColumn {
                    item {
                        ListItem(
                            headlineContent = { Text("Top level") },
                            leadingContent = {
                                RadioButton(
                                    selected = selectedParentId == null,
                                    onClick = { selectedParentId = null },
                                )
                            },
                            modifier = Modifier.clickable { selectedParentId = null },
                        )
                    }
                    items(targets, key = { it.folder.id }) { node ->
                        val target = node.folder
                        ListItem(
                            headlineContent = { Text(target.name) },
                            leadingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(
                                        selected = selectedParentId == target.id,
                                        onClick = { selectedParentId = target.id },
                                    )
                                    Icon(
                                        folderIconOption(target.iconName).icon,
                                        contentDescription = null,
                                        tint = folderIconColor(target.iconColor),
                                    )
                                }
                            },
                            modifier = Modifier
                                .padding(start = (node.depth * 12).dp)
                                .clickable { selectedParentId = target.id },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(selectedParentId) },
                enabled = selectedTargetIsValid && selectedParentId != folder.parentId,
            ) {
                Text("Move")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun DeleteFolderConfirmationDialog(
    folder: FolderEntity,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete ${folder.name}?") },
        text = {
            Text(
                "This folder, all subfolders, and their notes will be removed. " +
                    "Notes will be moved to Trash.",
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Delete", color = MaterialTheme.colorScheme.error)
            }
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
