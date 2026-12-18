// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.automation.automationTag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * The note's page list and its previous version cannot be read. The pages can still be listed from
 * what is on disk, each with its content, but in the order they were created and with default page
 * settings. The user chooses: go back, make a copy of the note as it is and then recover it, or
 * recover it directly.
 */
@Composable
internal fun PageListRecoveryDialog(
    canCopy: Boolean,
    onBack: () -> Unit,
    /** Recovers the note, after copying it when the argument is true; throws when that fails. */
    recover: suspend (copyFirst: Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    fun start(copyFirst: Boolean) {
        working = true
        failed = false
        scope.launch {
            try {
                recover(copyFirst)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                Log.e("PageListRecovery", "recovery failed copyFirst=$copyFirst", failure)
                failed = true
            } finally {
                working = false
            }
        }
    }
    AlertDialog(
        // Only an explicit choice closes it: the note cannot be shown as it is.
        onDismissRequest = {},
        modifier = Modifier.automationTag("canvas-page-list-recovery-root"),
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text(stringResource(R.string.canvas_page_list_recovery_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.canvas_page_list_recovery_message))
                if (failed) {
                    Text(
                        stringResource(R.string.canvas_page_list_recovery_failed),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onBack,
                    enabled = !working,
                    modifier = Modifier.fillMaxWidth().automationTag("canvas-page-list-recovery-action-back"),
                    shape = MaterialTheme.shapes.small,
                ) { Text(stringResource(R.string.canvas_page_list_recovery_back)) }
                if (canCopy) {
                    OutlinedButton(
                        onClick = { start(copyFirst = true) },
                        enabled = !working,
                        modifier = Modifier.fillMaxWidth().automationTag("canvas-page-list-recovery-action-copy-and-open"),
                        shape = MaterialTheme.shapes.small,
                    ) { Text(stringResource(R.string.canvas_page_list_recovery_copy_and_open)) }
                }
                TextButton(
                    onClick = { start(copyFirst = false) },
                    enabled = !working,
                    modifier = Modifier.fillMaxWidth().automationTag("canvas-page-list-recovery-action-open-anyway"),
                    shape = MaterialTheme.shapes.small,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.canvas_page_list_recovery_open_anyway)) }
            }
        },
    )
}
