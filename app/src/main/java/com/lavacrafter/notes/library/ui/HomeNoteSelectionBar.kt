// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R

@Composable
internal fun HomeNoteSelectionBar(
    count: Int, busy: Boolean, onSelectAll: () -> Unit, onClear: () -> Unit,
    onMove: () -> Unit, onDelete: () -> Unit, onClose: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("home-note-selection")) {
            Text(stringResource(R.string.home_notes_selected, count), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onSelectAll, enabled = !busy, modifier = Modifier.testTag("home-select-all")) { Text(stringResource(R.string.home_notes_select_all)) }
                TextButton(onClick = onClear, enabled = !busy && count > 0) { Text(stringResource(R.string.home_notes_clear_selection)) }
                OutlinedButton(onClick = onMove, enabled = !busy && count > 0, modifier = Modifier.testTag("home-selection-move")) { Text(stringResource(R.string.home_move)) }
                OutlinedButton(onClick = onDelete, enabled = !busy && count > 0, modifier = Modifier.testTag("home-selection-delete")) { Text(stringResource(R.string.home_delete)) }
                TextButton(onClick = onClose, enabled = !busy) { Text(stringResource(R.string.common_cancel)) }
            }
            if (busy) {
                Text(stringResource(R.string.home_notes_busy), style = MaterialTheme.typography.labelMedium)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}
