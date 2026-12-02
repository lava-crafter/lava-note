// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
fun BackupSettingsGroup(
    uiState: BackupUiState,
    suggestedFileName: () -> String,
    onExport: (android.net.Uri?) -> Unit,
    onImport: (android.net.Uri?) -> Unit,
) {
    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
        onResult = onExport,
    )
    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
        onResult = onImport,
    )
    SettingsGroup(title = stringResource(R.string.settings_backup)) {
        SettingsClickableItem(
            title = "Export Note Library",
            description = "Back up notes, folders, tasks, boards, links, and both recycle bins to .zip",
            icon = Icons.Default.Download,
            enabled = !uiState.isBusy,
            tag = com.lavacrafter.notes.automation.AutomationTags.settingsExportBackup,
            onClick = { exportBackupLauncher.launch(suggestedFileName()) },
        )
        SettingsClickableItem(
            title = "Import Note Library",
            description = "Append notes, folders, tasks, boards, links, and recycle bins from .zip",
            icon = Icons.Default.Upload,
            enabled = !uiState.isBusy,
            tag = com.lavacrafter.notes.automation.AutomationTags.settingsImportBackup,
            onClick = { importBackupLauncher.launch(arrayOf("application/zip")) },
        )
        if (uiState.isBusy) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        uiState.statusMessage?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
    }
}
