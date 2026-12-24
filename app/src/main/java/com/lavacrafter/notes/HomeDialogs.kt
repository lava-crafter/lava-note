// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.ui.platform.LocalConfiguration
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.library.MAX_FOLDER_NAME_CODE_POINTS
import com.lavacrafter.notes.library.folderNameCodePointCount
import com.lavacrafter.notes.ui.design.component.LavaDialog
import com.lavacrafter.notes.ui.design.component.lavaFocusIndicator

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
        title = {
            Text(
                stringResource(
                    if (note.deletedAt != null) {
                        R.string.home_trash_options
                    } else {
                        R.string.home_note_options
                    }
                )
            )
        },
        text = {
            Column {
                if (note.deletedAt == null) {
                    DialogOption(stringResource(R.string.home_rename), onRename)
                    DialogOption(stringResource(R.string.home_duplicate), onDuplicate)
                    DialogOption(stringResource(R.string.home_move), onMove)
                    DialogOption(stringResource(R.string.home_copy_to_folder), onCopy)
                    DialogOption(stringResource(R.string.home_move_to_trash), onDelete, isDestructive = true)
                } else {
                    DialogOption(stringResource(R.string.home_restore), onRestore)
                    DialogOption(
                        stringResource(R.string.home_delete_permanently),
                        onDelete,
                        isDestructive = true,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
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
    /** Null where the tree is already as deep as it can be. */
    onNewSubfolder: (() -> Unit)? = null,
) {
    val contentMaxHeight = folderDialogContentMaxHeight()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.home_folder_options)) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = contentMaxHeight)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(folder.name, style = MaterialTheme.typography.titleMedium)
                onNewSubfolder?.let { DialogOption(stringResource(R.string.home_new_subfolder), it) }
                DialogOption(stringResource(R.string.home_rename), onRename)
                DialogOption(stringResource(R.string.home_change_icon_color), onChangeAppearance)
                DialogOption(stringResource(R.string.home_move), onMove)
                DialogOption(
                    label = stringResource(R.string.home_duplicate),
                    onClick = onDuplicate,
                    enabled = !duplicateInProgress,
                    supportingText = if (duplicateInProgress) {
                        stringResource(R.string.home_in_progress)
                    } else {
                        null
                    },
                )
                DialogOption(stringResource(R.string.home_delete), onDelete, isDestructive = true)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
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
    val actionDescription = stringResource(R.string.home_action_description, label)
    ListItem(
        headlineContent = { Text(label, color = textColor) },
        supportingContent = supportingText?.let { text ->
            { Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        },
        modifier = Modifier
            .lavaFocusIndicator(enabled = enabled)
            .semantics {
                contentDescription = actionDescription
                role = Role.Button
            }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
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
                label = { Text(stringResource(R.string.home_note_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(trimmedName) }, enabled = trimmedName.isNotBlank()) {
                Text(confirmLabel)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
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
        title = { Text(stringResource(R.string.home_rename_folder)) },
        text = {
            OutlinedTextField(
                value = folderName,
                onValueChange = { folderName = it },
                label = { Text(stringResource(R.string.home_folder_name)) },
                supportingText = {
                    Text(
                        stringResource(
                            R.string.home_name_code_points,
                            nameCodePoints,
                            MAX_FOLDER_NAME_CODE_POINTS,
                        )
                    )
                },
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
                Text(stringResource(R.string.home_rename))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable
fun NewFolderNameDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var folderName by remember { mutableStateOf("") }
    val trimmedName = folderName.trim()
    val nameCodePoints = trimmedName.folderNameCodePointCount()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.home_new_folder)) },
        text = {
            OutlinedTextField(
                value = folderName,
                onValueChange = { folderName = it },
                label = { Text(stringResource(R.string.home_folder_name)) },
                supportingText = {
                    Text(
                        stringResource(
                            R.string.home_name_code_points,
                            nameCodePoints,
                            MAX_FOLDER_NAME_CODE_POINTS,
                        )
                    )
                },
                isError = nameCodePoints > MAX_FOLDER_NAME_CODE_POINTS,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(trimmedName) },
                enabled = trimmedName.isNotBlank() && nameCodePoints <= MAX_FOLDER_NAME_CODE_POINTS,
            ) { Text(stringResource(R.string.home_create)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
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
    val contentMaxHeight = folderDialogContentMaxHeight()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.home_change_folder_appearance)) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = contentMaxHeight)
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
                Text(stringResource(R.string.common_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable
internal fun folderDialogContentMaxHeight(): androidx.compose.ui.unit.Dp {
    return (LocalConfiguration.current.screenHeightDp.dp - 160.dp).coerceAtLeast(200.dp)
}

@Composable
internal fun FolderAppearancePicker(
    selectedIconName: String,
    selectedIconColor: String,
    onIconSelected: (String) -> Unit,
    onColorSelected: (String) -> Unit,
) {
    Text(stringResource(R.string.home_icon), style = MaterialTheme.typography.labelMedium)
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FolderIconOptions.forEach { option ->
            val iconDescription = stringResource(
                R.string.home_folder_icon_description,
                stringResource(option.label),
            )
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
                    contentDescription = iconDescription
                },
            )
        }
    }
    Text(stringResource(R.string.home_color), style = MaterialTheme.typography.labelMedium)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FolderIconColors.chunked(4).forEach { colors ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                colors.forEach { colorValue ->
                    val colorDescription = stringResource(
                        R.string.home_folder_color_description,
                        colorValue,
                    )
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
                            contentDescription = colorDescription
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
        title = { Text(stringResource(R.string.home_move_folder)) },
        text = {
            Box(modifier = Modifier.heightIn(max = 400.dp)) {
                LazyColumn {
                    item {
                        ListItem(
                            headlineContent = { Text(stringResource(R.string.home_top_level)) },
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
                Text(stringResource(R.string.home_move))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable
fun DeleteFolderConfirmationDialog(
    folder: FolderEntity,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    LavaDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.home_delete_folder_title, folder.name),
        text = stringResource(R.string.home_delete_folder_message),
        confirmLabel = stringResource(R.string.home_delete),
        dismissLabel = stringResource(R.string.common_cancel),
        destructive = true,
        onConfirm = onConfirm,
    )
}

@Composable
fun FolderPickerDialog(
    folders: List<FolderEntity>,
    onDismiss: () -> Unit,
    onFolderSelected: (Long?) -> Unit,
    busy: Boolean = false,
    error: String? = null,
    title: String = stringResource(R.string.home_select_target_folder),
) {
    var selected by remember { mutableStateOf<Long?>(null) }
    var hasSelection by remember { mutableStateOf(false) }
    val model = remember(folders) { com.lavacrafter.notes.library.NoteBrowserModel(folders, emptyList()) }
    com.lavacrafter.notes.library.ui.NoteBrowserDialog(
        title = title, onDismiss = onDismiss, busy = busy,
        actions = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
                androidx.compose.material3.Button(enabled = hasSelection && !busy, onClick = { onFolderSelected(selected) }) {
                    Text(stringResource(R.string.common_confirm))
                }
            }
        },
    ) {
        com.lavacrafter.notes.library.ui.NoteBrowser(
            folders = folders, notes = emptyList(), onNoteSelected = {}, foldersOnly = true,
            selectedFolderId = selected, folderSelectionMade = hasSelection,
            onFolderSelected = { if (!busy) { selected = it; hasSelection = true } },
            modifier = Modifier.weight(1f),
        )
        if (busy) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (hasSelection) Text(selected?.let(model::folderPath) ?: stringResource(R.string.task_editor_library_root),
            style = MaterialTheme.typography.labelSmall, maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}
