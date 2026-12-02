// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R

/** P7-C1: widgets the page does not show (undefined) or shows faded (outdated), for the top-bar chip. */
internal fun List<MathWidget>.unresolvedMathWidgets(): List<MathWidget> = filter { !it.isDefined || it.outdated }

/**
 * P7-C1: the math page's undefined constructions (not drawn) and outdated ones (last result shown
 * faded), each with its name, why, and Delete. Undefined ones come back by themselves.
 */
@Composable
internal fun MathUndefinedObjectsDialog(
    widgets: List<MathWidget>,
    onDelete: (MathWidget) -> Unit,
    /** Review H2: functions the math plugin could not prepare (not drawn, so they cannot be tapped). */
    notPrepared: Set<Long> = emptySet(),
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("math_undefined_objects"),
        title = { Text(stringResource(R.string.math_undefined_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.math_undefined_hint), style = MaterialTheme.typography.bodySmall)
                widgets.forEach { widget ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(widget.label?.takeIf { it.isNotBlank() }
                                ?: widget.dependency?.operation?.let { operationLabel(it) } ?: widget.id.toString(),
                                style = MaterialTheme.typography.bodyLarge)
                            Text(stringResource(if (widget.id in notPrepared) R.string.math_function_not_prepared else when (widget.undefinedReason) {
                                MathUndefinedReason.NO_RESULT -> R.string.math_undefined_no_result
                                MathUndefinedReason.SOURCE_MISSING -> R.string.math_undefined_source_missing
                                MathUndefinedReason.SOURCE_UNDEFINED -> R.string.math_undefined_source_undefined
                                MathUndefinedReason.CYCLE -> R.string.math_undefined_cycle
                                null -> R.string.math_outdated_reason
                            }), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { onDelete(widget) }, modifier = Modifier.testTag("math_undefined_delete_${widget.id}")) {
                            Text(stringResource(R.string.math_delete))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.math_close)) } },
    )
}
