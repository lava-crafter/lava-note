package com.lavacrafter.notes.ui.design.component

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Shared confirmation/dialog surface with consistent shape and destructive action semantics. */
@Composable
fun LavaDialog(
    title: String,
    onDismissRequest: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    text: String? = null,
    confirmLabel: String = "Confirm",
    confirmEnabled: Boolean = true,
    dismissLabel: String? = "Cancel",
    destructive: Boolean = false,
    content: (@Composable () -> Unit)? = null,
) {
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
        dismissButton = dismissLabel?.let { label ->
            {
                TextButton(
                    onClick = onDismissRequest,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(label)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = confirmEnabled,
                shape = MaterialTheme.shapes.small,
                colors = if (destructive) {
                    ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    )
                } else {
                    ButtonDefaults.textButtonColors()
                },
            ) {
                Text(confirmLabel)
            }
        },
    )
}
