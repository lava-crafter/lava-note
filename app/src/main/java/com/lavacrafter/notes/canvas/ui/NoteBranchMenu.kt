// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import android.content.Context
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.NoteBranchMeta
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.ui.design.component.LavaDialog
import com.lavacrafter.notes.ui.design.component.LavaMenu
import com.lavacrafter.notes.ui.design.component.LavaMenuSection

/** The note's branches and what the menu on the branch's name does with them. */
internal data class CanvasNoteBranches(
    val branches: List<NoteBranchMeta> = emptyList(),
    val activeBranchId: String = "",
    val actionInFlight: Boolean = false,
    val onSwitch: (branchId: String) -> Unit = {},
    val onRename: (branchId: String, name: String) -> Unit = { _, _ -> },
    val onDuplicate: (branchId: String, name: String) -> Unit = { _, _ -> },
    val onCreateEmpty: (name: String) -> Unit = {},
    val onDelete: (branchId: String) -> Unit = {},
) {
    val active: NoteBranchMeta? get() = branches.firstOrNull { it.branchId == activeBranchId }
}

/** A dialog of the branch menu. It keeps the branch it was opened for, whichever is shown meanwhile. */
private sealed interface BranchDialog {
    data class Rename(val branchId: String) : BranchDialog
    data class Duplicate(val branchId: String) : BranchDialog
    data object CreateEmpty : BranchDialog
    data class Delete(val branchId: String) : BranchDialog
}

/**
 * Which dialog of the branch menu is open. It lives above the header: the keyboard of a dialog can make
 * the sidebar too low for the row the menu was opened from.
 */
@Stable
internal class NoteBranchDialogState {
    private var dialog by mutableStateOf<BranchDialog?>(null)

    fun rename(branchId: String) {
        dialog = BranchDialog.Rename(branchId)
    }

    fun duplicate(branchId: String) {
        dialog = BranchDialog.Duplicate(branchId)
    }

    fun createEmpty() {
        dialog = BranchDialog.CreateEmpty
    }

    fun delete(branchId: String) {
        dialog = BranchDialog.Delete(branchId)
    }

    private fun dismiss() {
        dialog = null
    }

    @Composable
    fun Content(note: CanvasNoteBranches) {
        val context = LocalContext.current
        fun branch(id: String) = note.branches.firstOrNull { it.branchId == id }
        when (val shown = dialog) {
            null -> Unit
            is BranchDialog.Rename -> branch(shown.branchId)?.let { branch ->
                BranchNameDialog(
                    title = stringResource(R.string.canvas_branch_rename_title),
                    confirmText = stringResource(R.string.home_rename),
                    initialName = branch.displayName,
                    accepts = { !note.actionInFlight && it != branch.displayName },
                    onConfirm = { note.onRename(branch.branchId, it) },
                    onDismiss = ::dismiss,
                )
            }
            is BranchDialog.Duplicate -> branch(shown.branchId)?.let { branch ->
                BranchNameDialog(
                    title = stringResource(R.string.canvas_branch_duplicate_title),
                    confirmText = stringResource(R.string.home_duplicate),
                    initialName = nextDuplicateBranchName(branch.displayName, note.branches, context),
                    accepts = { !note.actionInFlight },
                    onConfirm = { note.onDuplicate(branch.branchId, it) },
                    onDismiss = ::dismiss,
                )
            }
            BranchDialog.CreateEmpty -> BranchNameDialog(
                title = stringResource(R.string.canvas_branch_create_title),
                confirmText = stringResource(R.string.home_create),
                initialName = nextDefaultBranchName(note.branches, context),
                accepts = { !note.actionInFlight },
                onConfirm = note.onCreateEmpty,
                onDismiss = ::dismiss,
            )
            is BranchDialog.Delete -> branch(shown.branchId)?.let { branch ->
                LavaDialog(
                    title = stringResource(R.string.canvas_branch_delete_title),
                    text = stringResource(R.string.canvas_branch_delete_message, branch.displayName),
                    confirmLabel = stringResource(R.string.canvas_delete),
                    confirmEnabled = note.branches.size > 1 && !note.actionInFlight,
                    dismissLabel = stringResource(R.string.canvas_cancel),
                    destructive = true,
                    onDismissRequest = ::dismiss,
                    onConfirm = {
                        dismiss()
                        note.onDelete(branch.branchId)
                    },
                )
            }
        }
    }
}

/** Every branch, to switch with one tap, then what can be done with the one that is open. */
@Composable
internal fun NoteBranchMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    note: CanvasNoteBranches,
    dialogs: NoteBranchDialogState,
) {
    val active = note.active ?: return
    val enabled = !note.actionInFlight
    val canDelete = enabled && note.branches.size > 1
    LavaMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        sections = listOf(
            LavaMenuSection(
                label = stringResource(R.string.canvas_sidebar_branches),
                actions = note.branches.map { branch ->
                    val selected = branch.branchId == active.branchId
                    LavaContextAction(
                        id = "branch-${branch.branchId}",
                        label = branch.displayName,
                        onClick = { if (!selected) note.onSwitch(branch.branchId) },
                        enabled = enabled,
                        selectable = true,
                        selected = selected,
                        leadingIcon = {
                            // Its space is kept, so that the names line up.
                            if (selected) Icon(Icons.Default.Check, contentDescription = null) else Spacer(Modifier.size(24.dp))
                        },
                    )
                },
            ),
            LavaMenuSection(
                label = active.displayName,
                actions = listOf(
                    LavaContextAction(
                        id = "rename-branch",
                        label = stringResource(R.string.home_rename),
                        onClick = { dialogs.rename(active.branchId) },
                        enabled = enabled,
                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                    ),
                    LavaContextAction(
                        id = "duplicate-branch",
                        label = stringResource(R.string.home_duplicate),
                        onClick = { dialogs.duplicate(active.branchId) },
                        enabled = enabled,
                        leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                    ),
                    LavaContextAction(
                        id = "delete-branch",
                        label = stringResource(R.string.canvas_delete),
                        onClick = { dialogs.delete(active.branchId) },
                        enabled = canDelete,
                        destructive = true,
                        leadingIcon = {
                            val tint = if (canDelete) MaterialTheme.colorScheme.error else LocalContentColor.current
                            Icon(Icons.Default.Delete, contentDescription = null, tint = tint)
                        },
                    ),
                ),
            ),
            LavaMenuSection(
                label = "",
                actions = listOf(
                    LavaContextAction(
                        id = "new-branch",
                        label = stringResource(R.string.canvas_branch_new_empty),
                        onClick = dialogs::createEmpty,
                        enabled = enabled,
                        leadingIcon = { Icon(Icons.Default.Add, contentDescription = null) },
                    ),
                ),
            ),
        ),
    )
}

@Composable
private fun BranchNameDialog(
    title: String,
    confirmText: String,
    initialName: String,
    /** Asked with the trimmed name, which is never empty. */
    accepts: (String) -> Boolean,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    val trimmed = name.trim()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                label = { Text(stringResource(R.string.canvas_branch_name)) },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    onConfirm(trimmed)
                },
                enabled = trimmed.isNotEmpty() && accepts(trimmed),
            ) {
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
