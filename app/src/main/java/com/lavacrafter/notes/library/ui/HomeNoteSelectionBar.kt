// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Deselect
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaTooltip

/** Floats over the bottom of the notes while some are being selected. [error] is why the last action changed nothing. */
@Composable
internal fun HomeNoteSelectionBar(
    count: Int,
    allSelected: Boolean,
    busy: Boolean,
    error: String?,
    onSelectAll: () -> Unit,
    onClear: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.extraLarge,
        shadowElevation = 6.dp,
        modifier = modifier.widthIn(max = 480.dp).testTag("home-note-selection"),
    ) {
        Column {
            if (error != null) {
                Text(
                    error,
                    Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(if (busy) R.string.home_notes_busy else R.string.home_notes_selected, count),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (allSelected && count > 0) {
                    BarAction(Icons.Default.Deselect, R.string.home_notes_clear_selection, !busy, "home-select-none", onClear)
                } else {
                    BarAction(Icons.Default.SelectAll, R.string.home_notes_select_all, !busy, "home-select-all", onSelectAll)
                }
                BarAction(Icons.AutoMirrored.Filled.DriveFileMove, R.string.home_move, !busy && count > 0, "home-selection-move", onMove)
                BarAction(
                    Icons.Default.Delete, R.string.home_move_to_trash, !busy && count > 0, "home-selection-delete", onDelete,
                    color = MaterialTheme.colorScheme.error,
                )
                BarAction(Icons.Default.Close, R.string.home_notes_end_selection, !busy, "home-selection-close", onClose)
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun BarAction(
    icon: ImageVector,
    label: Int,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    val text = stringResource(label)
    LavaTooltip(text = text) {
        LavaIconButton(
            onClick = onClick,
            enabled = enabled,
            contentDescription = text,
            contentColor = color,
            modifier = Modifier.testTag(tag),
        ) { Icon(icon, contentDescription = null) }
    }
}
