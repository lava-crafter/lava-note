// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.ui.design.component.LavaDialog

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
