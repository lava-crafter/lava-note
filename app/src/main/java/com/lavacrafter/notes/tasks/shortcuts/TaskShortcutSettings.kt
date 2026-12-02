// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.shortcuts

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsGroup

@Composable
fun TaskShortcutSettings() {
    val context = LocalContext.current
    val activity = LocalActivity.current
    SettingsGroup(stringResource(R.string.task_shortcut_title)) {
        Text(stringResource(R.string.task_shortcut_description))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { activity?.let(::requestTaskTile) }, enabled = activity != null,
                modifier = Modifier.testTag("task-shortcut-add-tile")) { Text(stringResource(R.string.task_shortcut_add_tile)) }
            OutlinedButton(onClick = { requestTaskWidget(context) }, modifier = Modifier.testTag("task-shortcut-add-widget")) {
                Text(stringResource(R.string.task_shortcut_add_widget))
            }
        }
    }
}
