// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.library.ui.CreateFolder
import com.lavacrafter.notes.library.ui.FolderPickerAction
import com.lavacrafter.notes.library.ui.FolderPickerDialog
import kotlinx.coroutines.delay

private const val EXTERNAL_PDF_PLACEMENT_ACTION_TIMEOUT_MS = 5_000L

@Composable
internal fun ExternalPdfPlacementAction(
    pendingNoteId: Long?,
    folders: List<FolderEntity>,
    onFolderSelected: (Long, Long?) -> Unit,
    onDismiss: (Long) -> Unit,
    modifier: Modifier = Modifier,
    onCreateFolder: CreateFolder? = null,
) {
    var pickerNoteId by rememberSaveable { mutableStateOf<Long?>(null) }

    LaunchedEffect(pendingNoteId) { if (pickerNoteId != pendingNoteId) pickerNoteId = null }
    // The auto-dismiss pauses while the folder picker is open and restarts in full if it is cancelled.
    LaunchedEffect(pendingNoteId, pickerNoteId) {
        val noteId = pendingNoteId ?: return@LaunchedEffect
        if (pickerNoteId != null) return@LaunchedEffect
        delay(EXTERNAL_PDF_PLACEMENT_ACTION_TIMEOUT_MS)
        onDismiss(noteId)
    }

    if (pendingNoteId != null) {
        Surface(
            modifier = modifier,
            shape = MaterialTheme.shapes.large,
            tonalElevation = 6.dp,
            shadowElevation = 4.dp,
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.external_pdf_saved_in_lost_found),
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(
                    onClick = { pickerNoteId = pendingNoteId },
                    modifier = Modifier.automationTag(AutomationTags.workspaceSaveExternalPdf),
                ) {
                    Text(stringResource(R.string.external_pdf_save_to_library))
                }
            }
        }
    }

    pickerNoteId?.let { noteId ->
        FolderPickerDialog(
            folders = folders,
            onDismiss = { pickerNoteId = null },
            onCreateFolder = onCreateFolder,
            placed = noteId,
            actions = listOf(
                FolderPickerAction("choose", stringResource(R.string.common_confirm)) { folderId ->
                    pickerNoteId = null
                    onFolderSelected(noteId, folderId)
                },
            ),
        )
    }
}
