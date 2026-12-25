// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Lower than this the title with the actions, a text field and a row of the list do not fit together. */
private val LeastHeightForEverything = 240.dp

/**
 * [content] is told when the keyboard leaves room for little more than the field that is typed in, as on a phone in
 * landscape. The title and the [actions] are gone then; they are back once the keyboard is closed.
 */
@Composable
internal fun NoteBrowserDialog(
    title: String,
    onDismiss: () -> Unit,
    busy: Boolean = false,
    actions: @Composable () -> Unit,
    content: @Composable ColumnScope.(tight: Boolean) -> Unit,
) {
    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
            dismissOnBackPress = !busy, dismissOnClickOutside = !busy),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding().padding(12.dp)) {
            val compact = maxHeight < 480.dp
            val tight = maxHeight < LeastHeightForEverything && WindowInsets.ime.getBottom(LocalDensity.current) > 0
            Box(Modifier.matchParentSize().clickable(enabled = !busy, onClick = onDismiss))
            Surface(
                modifier = Modifier.align(Alignment.Center).widthIn(max = 840.dp).fillMaxWidth()
                    .height(if (compact) maxHeight else (maxHeight * .85f).coerceAtMost(720.dp)),
                shape = MaterialTheme.shapes.extraLarge,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!tight) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(title, style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                            modifier = Modifier.weight(1f), maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
                        if (compact) actions()
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) { content(tight) }
                    if (!compact) Box(Modifier.align(Alignment.End)) { actions() }
                }
            }
        }
    }
}
