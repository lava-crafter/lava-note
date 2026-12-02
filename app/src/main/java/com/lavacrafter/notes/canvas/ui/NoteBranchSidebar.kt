// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.NoteBranchMeta
import com.lavacrafter.notes.ui.design.component.LavaCard
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaMenu

@Composable
internal fun NoteBranchSidebar(
    branches: List<NoteBranchMeta>,
    activeBranchId: String,
    branchActionInFlight: Boolean,
    onSwitchBranch: (String) -> Unit,
    onRenameBranch: (String, String) -> Unit,
    onDuplicateBranch: (String, String) -> Unit,
    onDeleteBranch: (String) -> Unit,
    onCreateFromCurrent: (String) -> Unit,
    onCreateEmpty: (String) -> Unit,
) {
    var createMode by remember { mutableStateOf<NoteBranchCreateMode?>(null) }
    var branchName by remember { mutableStateOf("") }
    var renameTargetId by remember { mutableStateOf<String?>(null) }
    var duplicateTargetId by remember { mutableStateOf<String?>(null) }
    var deleteTargetId by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current

    val renameTarget = branches.firstOrNull { it.branchId == renameTargetId }
    val duplicateTarget = branches.firstOrNull { it.branchId == duplicateTargetId }
    val deleteTarget = branches.firstOrNull { it.branchId == deleteTargetId }

    BranchNameDialog(
        visible = createMode != null,
        title = stringResource(R.string.canvas_branch_create_title),
        confirmText = stringResource(R.string.home_create),
        branchName = branchName,
        onBranchNameChange = { branchName = it },
        enabled = branchName.trim().isNotEmpty() && !branchActionInFlight,
        onConfirm = {
            val trimmedName = branchName.trim()
            when (createMode) {
                NoteBranchCreateMode.DuplicateCurrent -> onCreateFromCurrent(trimmedName)
                NoteBranchCreateMode.NewEmpty -> onCreateEmpty(trimmedName)
                null -> Unit
            }
            createMode = null
            branchName = ""
        },
        onDismiss = {
            createMode = null
            branchName = ""
        },
    )

    BranchNameDialog(
        visible = renameTarget != null,
        title = stringResource(R.string.canvas_branch_rename_title),
        confirmText = stringResource(R.string.home_rename),
        branchName = branchName,
        onBranchNameChange = { branchName = it },
        enabled = renameTarget != null && branchName.trim().isNotEmpty() && branchName.trim() != renameTarget.displayName && !branchActionInFlight,
        onConfirm = {
            renameTarget?.let { onRenameBranch(it.branchId, branchName.trim()) }
            renameTargetId = null
            branchName = ""
        },
        onDismiss = {
            renameTargetId = null
            branchName = ""
        },
    )

    BranchNameDialog(
        visible = duplicateTarget != null,
        title = stringResource(R.string.canvas_branch_duplicate_title),
        confirmText = stringResource(R.string.home_duplicate),
        branchName = branchName,
        onBranchNameChange = { branchName = it },
        enabled = duplicateTarget != null && branchName.trim().isNotEmpty() && !branchActionInFlight,
        onConfirm = {
            duplicateTarget?.let { onDuplicateBranch(it.branchId, branchName.trim()) }
            duplicateTargetId = null
            branchName = ""
        },
        onDismiss = {
            duplicateTargetId = null
            branchName = ""
        },
    )

    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = {
                if (!branchActionInFlight) {
                    deleteTargetId = null
                }
            },
            title = { Text(stringResource(R.string.canvas_branch_delete_title)) },
            text = {
                Text(stringResource(R.string.canvas_branch_delete_message, deleteTarget.displayName))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteBranch(deleteTarget.branchId)
                        deleteTargetId = null
                    },
                    enabled = branches.size > 1 && !branchActionInFlight,
                ) {
                    Text(stringResource(R.string.canvas_delete))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { deleteTargetId = null },
                    enabled = !branchActionInFlight,
                ) {
                    Text(stringResource(R.string.canvas_cancel))
                }
            },
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(12.dp),
    ) {
        item {
            Text(
                text = stringResource(R.string.canvas_sidebar_branches),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }

        items(branches, key = { it.branchId }) { branch ->
            BranchRow(
                branch = branch,
                active = branch.branchId == activeBranchId,
                enabled = !branchActionInFlight,
                canDelete = branches.size > 1,
                onClick = { onSwitchBranch(branch.branchId) },
                onRename = {
                    branchName = branch.displayName
                    renameTargetId = branch.branchId
                },
                onDuplicate = {
                    branchName = nextDuplicateBranchName(branch.displayName, branches, context)
                    duplicateTargetId = branch.branchId
                },
                onDelete = { deleteTargetId = branch.branchId },
            )
        }

        item {
            BranchActionRow(
                label = stringResource(R.string.canvas_branch_duplicate_current),
                enabled = !branchActionInFlight,
                onClick = {
                    branchName = nextDefaultBranchName(branches, context)
                    createMode = NoteBranchCreateMode.DuplicateCurrent
                },
            )
        }

        item {
            BranchActionRow(
                label = stringResource(R.string.canvas_branch_new_empty),
                enabled = !branchActionInFlight,
                onClick = {
                    branchName = nextDefaultBranchName(branches, context)
                    createMode = NoteBranchCreateMode.NewEmpty
                },
            )
        }
    }
}

private enum class NoteBranchCreateMode {
    DuplicateCurrent,
    NewEmpty,
}

@Composable
private fun BranchNameDialog(
    visible: Boolean,
    title: String,
    confirmText: String,
    branchName: String,
    onBranchNameChange: (String) -> Unit,
    enabled: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) {
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = branchName,
                onValueChange = onBranchNameChange,
                singleLine = true,
                label = { Text(stringResource(R.string.canvas_branch_name)) },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = enabled) {
                Text(confirmText)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.canvas_cancel))
            }
        },
    )
}

@Composable
private fun BranchRow(
    branch: NoteBranchMeta,
    active: Boolean,
    enabled: Boolean,
    canDelete: Boolean,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuExpanded by remember(branch.branchId) { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = if (active) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.medium,
            )
            .padding(start = 12.dp, top = 8.dp, end = 6.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .semantics { this.selected = active }
                .clickable(enabled = enabled, onClick = onClick)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (active) "\u2713" else "",
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(end = 10.dp),
            )
            Text(
                text = branch.displayName,
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
        Box {
            LavaIconButton(
                onClick = { menuExpanded = true },
                enabled = enabled,
                contentDescription = stringResource(R.string.canvas_branch_actions),
            ) {
                Icon(Icons.Default.MoreVert, contentDescription = null)
            }
            LavaMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                actions = listOf(
                    LavaContextAction(id = "rename", label = stringResource(R.string.home_rename), onClick = onRename, enabled = enabled),
                    LavaContextAction(id = "duplicate", label = stringResource(R.string.home_duplicate), onClick = onDuplicate, enabled = enabled),
                    LavaContextAction(
                        id = "delete",
                        label = stringResource(R.string.canvas_delete),
                        onClick = onDelete,
                        enabled = enabled && canDelete,
                        destructive = true,
                        confirmation = null,
                    ),
                ),
            )
        }
    }
}

@Composable
private fun BranchActionRow(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    LavaCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
        enabled = enabled,
        contentDescription = label,
    ) {
        Text(
            text = "+ $label",
            color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}

private fun nextDefaultBranchName(branches: List<NoteBranchMeta>, context: Context): String {
    val existingNames = branches.map { it.displayName }.toSet()
    var index = branches.size + 1
    while (true) {
        val candidate = context.getString(R.string.canvas_branch_default_name, index)
        if (candidate !in existingNames) {
            return candidate
        }
        index += 1
    }
}

private fun nextDuplicateBranchName(sourceName: String, branches: List<NoteBranchMeta>, context: Context): String {
    val existingNames = branches.map { it.displayName }.toSet()
    val trimmedSourceName = sourceName.trim().ifBlank { context.getString(R.string.canvas_sidebar_branches) }
    val baseCandidate = context.getString(R.string.canvas_branch_copy_name, trimmedSourceName)
    if (baseCandidate !in existingNames) {
        return baseCandidate
    }
    var index = 2
    while (true) {
        val candidate = context.getString(R.string.canvas_branch_copy_numbered_name, trimmedSourceName, index)
        if (candidate !in existingNames) {
            return candidate
        }
        index += 1
    }
}
