package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.canvas.input.stylusOnlyDialogProperties
import com.lavacrafter.notes.canvas.input.stylusOnlyInteractionGate
import com.lavacrafter.notes.canvas.input.stylusOnlyPopupProperties
import com.lavacrafter.notes.data.InkBranchMeta

@Composable
internal fun InkBranchSidebar(
    stylusOnlyInteractionEnabled: Boolean,
    branches: List<InkBranchMeta>,
    activeBranchId: String,
    branchActionInFlight: Boolean,
    onSwitchBranch: (String) -> Unit,
    onRenameBranch: (String, String) -> Unit,
    onDuplicateBranch: (String, String) -> Unit,
    onDeleteBranch: (String) -> Unit,
    onCreateFromCurrent: (String) -> Unit,
    onCreateEmpty: (String) -> Unit,
) {
    var createMode by remember { mutableStateOf<InkBranchCreateMode?>(null) }
    var branchName by remember { mutableStateOf("") }
    var renameTargetId by remember { mutableStateOf<String?>(null) }
    var duplicateTargetId by remember { mutableStateOf<String?>(null) }
    var deleteTargetId by remember { mutableStateOf<String?>(null) }

    val renameTarget = branches.firstOrNull { it.branchId == renameTargetId }
    val duplicateTarget = branches.firstOrNull { it.branchId == duplicateTargetId }
    val deleteTarget = branches.firstOrNull { it.branchId == deleteTargetId }

    BranchNameDialog(
        stylusOnlyInteractionEnabled = stylusOnlyInteractionEnabled,
        visible = createMode != null,
        title = "Create branch",
        confirmText = "Create",
        branchName = branchName,
        onBranchNameChange = { branchName = it },
        enabled = branchName.trim().isNotEmpty() && !branchActionInFlight,
        onConfirm = {
            val trimmedName = branchName.trim()
            when (createMode) {
                InkBranchCreateMode.DuplicateCurrent -> onCreateFromCurrent(trimmedName)
                InkBranchCreateMode.NewEmpty -> onCreateEmpty(trimmedName)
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
        stylusOnlyInteractionEnabled = stylusOnlyInteractionEnabled,
        visible = renameTarget != null,
        title = "Rename branch",
        confirmText = "Rename",
        branchName = branchName,
        onBranchNameChange = { branchName = it },
        enabled = renameTarget != null && branchName.trim().isNotEmpty() && branchName.trim() != renameTarget.name && !branchActionInFlight,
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
        stylusOnlyInteractionEnabled = stylusOnlyInteractionEnabled,
        visible = duplicateTarget != null,
        title = "Duplicate branch",
        confirmText = "Duplicate",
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
            modifier = Modifier.stylusOnlyInteractionGate(stylusOnlyInteractionEnabled),
            properties = stylusOnlyDialogProperties(stylusOnlyInteractionEnabled),
            title = { Text("Delete branch?") },
            text = {
                Text("Delete \"${deleteTarget.name}\"? This removes strokes and images stored only in this branch. Shared pages/PDF content will remain.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteBranch(deleteTarget.branchId)
                        deleteTargetId = null
                    },
                    enabled = branches.size > 1 && !branchActionInFlight,
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { deleteTargetId = null },
                    enabled = !branchActionInFlight,
                ) {
                    Text("Cancel")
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
                text = "Branches",
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }

        items(branches, key = { it.branchId }) { branch ->
            BranchRow(
                branch = branch,
                stylusOnlyInteractionEnabled = stylusOnlyInteractionEnabled,
                active = branch.branchId == activeBranchId,
                enabled = !branchActionInFlight,
                canDelete = branches.size > 1,
                onClick = { onSwitchBranch(branch.branchId) },
                onRename = {
                    branchName = branch.name
                    renameTargetId = branch.branchId
                },
                onDuplicate = {
                    branchName = nextDuplicateBranchName(branch.name, branches)
                    duplicateTargetId = branch.branchId
                },
                onDelete = { deleteTargetId = branch.branchId },
            )
        }

        item {
            BranchActionRow(
                label = "Duplicate current",
                enabled = !branchActionInFlight,
                onClick = {
                    branchName = nextDefaultBranchName(branches)
                    createMode = InkBranchCreateMode.DuplicateCurrent
                },
            )
        }

        item {
            BranchActionRow(
                label = "New empty branch",
                enabled = !branchActionInFlight,
                onClick = {
                    branchName = nextDefaultBranchName(branches)
                    createMode = InkBranchCreateMode.NewEmpty
                },
            )
        }
    }
}

private enum class InkBranchCreateMode {
    DuplicateCurrent,
    NewEmpty,
}

@Composable
private fun BranchNameDialog(
    stylusOnlyInteractionEnabled: Boolean,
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
        modifier = Modifier.stylusOnlyInteractionGate(stylusOnlyInteractionEnabled),
        properties = stylusOnlyDialogProperties(stylusOnlyInteractionEnabled),
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = branchName,
                onValueChange = onBranchNameChange,
                singleLine = true,
                label = { Text("Branch name") },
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
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun BranchRow(
    branch: InkBranchMeta,
    stylusOnlyInteractionEnabled: Boolean,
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
                color = if (active) Color(0xFF3D4C7A) else Color(0xFF383838),
                shape = MaterialTheme.shapes.medium,
            )
            .padding(start = 12.dp, top = 8.dp, end = 6.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (active) "\u2713" else "",
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(end = 10.dp),
            )
            Text(
                text = branch.name,
                color = Color.White,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
        Box {
            IconButton(onClick = { menuExpanded = !menuExpanded }, enabled = enabled) {
                Icon(Icons.Default.MoreVert, contentDescription = "Branch actions", tint = Color.White)
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                modifier = Modifier.stylusOnlyInteractionGate(stylusOnlyInteractionEnabled),
                properties = stylusOnlyPopupProperties(stylusOnlyInteractionEnabled = stylusOnlyInteractionEnabled),
            ) {
                DropdownMenuItem(
                    text = { Text("Rename") },
                    onClick = {
                        menuExpanded = false
                        onRename()
                    },
                    enabled = enabled,
                )
                DropdownMenuItem(
                    text = { Text("Duplicate") },
                    onClick = {
                        menuExpanded = false
                        onDuplicate()
                    },
                    enabled = enabled,
                )
                DropdownMenuItem(
                    text = { Text("Delete") },
                    onClick = {
                        menuExpanded = false
                        onDelete()
                    },
                    enabled = enabled && canDelete,
                )
            }
        }
    }
}

@Composable
private fun BranchActionRow(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Text(
        text = "+ $label",
        color = if (enabled) Color(0xFFD8E2FF) else Color(0xFF8E96A8),
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF2F2F2F), shape = MaterialTheme.shapes.medium)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
    )
}

private fun nextDefaultBranchName(branches: List<InkBranchMeta>): String {
    val existingNames = branches.map { it.name }.toSet()
    var index = branches.size + 1
    while (true) {
        val candidate = "Branch $index"
        if (candidate !in existingNames) {
            return candidate
        }
        index += 1
    }
}

private fun nextDuplicateBranchName(sourceName: String, branches: List<InkBranchMeta>): String {
    val existingNames = branches.map { it.name }.toSet()
    val trimmedSourceName = sourceName.trim().ifBlank { "Branch" }
    val baseCandidate = "$trimmedSourceName Copy"
    if (baseCandidate !in existingNames) {
        return baseCandidate
    }
    var index = 2
    while (true) {
        val candidate = "$trimmedSourceName Copy $index"
        if (candidate !in existingNames) {
            return candidate
        }
        index += 1
    }
}
