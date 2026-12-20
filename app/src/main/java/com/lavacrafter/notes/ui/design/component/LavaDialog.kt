// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design.component

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.lavacrafter.notes.R

/** Shared confirmation/dialog surface with consistent shape and destructive action semantics. */
@Composable
fun LavaDialog(
    title: String,
    onDismissRequest: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    text: String? = null,
    confirmLabel: String? = null,
    confirmEnabled: Boolean = true,
    dismissLabel: String? = null,
    destructive: Boolean = false,
    content: (@Composable () -> Unit)? = null,
) {
    val resolvedConfirmLabel = confirmLabel ?: stringResource(R.string.common_confirm)
    val resolvedDismissLabel = dismissLabel ?: stringResource(R.string.common_cancel)
    AlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text(title) },
        text = if (text != null || content != null) {
            {
                if (text != null) Text(text)
                content?.invoke()
            }
        } else {
            null
        },
        dismissButton = resolvedDismissLabel.let { label ->
            {
                LavaButton(
                    onClick = onDismissRequest,
                    style = LavaButtonStyle.Outlined,
                ) {
                    Text(label)
                }
            }
        },
        confirmButton = {
            LavaButton(
                onClick = onConfirm,
                style = LavaButtonStyle.Filled,
                enabled = confirmEnabled,
                destructive = destructive,
            ) {
                Text(resolvedConfirmLabel)
            }
        },
    )
}
