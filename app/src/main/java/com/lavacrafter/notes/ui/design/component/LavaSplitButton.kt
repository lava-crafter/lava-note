// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** A button for the usual choice, with an arrow beside it that opens a menu with the others. */
@Composable
internal fun LavaSplitButton(
    label: String,
    onClick: () -> Unit,
    menuDescription: String,
    menuExpanded: Boolean,
    onMenuExpandedChange: (Boolean) -> Unit,
    menuActions: List<LavaContextAction>,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    buttonModifier: Modifier = Modifier,
    menuModifier: Modifier = Modifier,
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        LavaButton(onClick = onClick, enabled = enabled, style = LavaButtonStyle.Tonal, modifier = buttonModifier) { Text(label) }
        Box {
            LavaIconButton(
                onClick = { onMenuExpandedChange(!menuExpanded) },
                enabled = enabled,
                contentDescription = menuDescription,
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                // Drawn as high as the button; touches count over 48dp, like there.
                minimumSize = 40.dp,
                modifier = menuModifier.minimumInteractiveComponentSize(),
            ) { Icon(Icons.Default.KeyboardArrowDown, contentDescription = null) }
            LavaMenu(expanded = menuExpanded, onDismissRequest = { onMenuExpandedChange(false) }, actions = menuActions)
        }
    }
}
