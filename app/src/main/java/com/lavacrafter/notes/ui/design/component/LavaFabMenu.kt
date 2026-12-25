// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design.component

import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FloatingActionButtonMenu
import androidx.compose.material3.FloatingActionButtonMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleFloatingActionButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import com.lavacrafter.notes.ui.design.iconOnPrimaryContainer

/** An action rendered by the Material 3 Expressive FAB menu. */
data class LavaFabMenuAction(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val onClick: () -> Unit,
    val contentDescription: String = label,
    val modifier: Modifier = Modifier,
)

private val LeastHeightAboveTwoButtons = 480.dp

/**
 * Product facade for the Material 3 Expressive FAB menu.
 *
 * Feature screens should use this component instead of depending directly on the
 * Material 3 Expressive primitives.
 */
@Composable
fun LavaFabMenu(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    actions: List<LavaFabMenuAction>,
    fabContentDescription: String,
    expandedStateDescription: String,
    collapsedStateDescription: String,
    modifier: Modifier = Modifier,
    fabTestTag: String? = null,
    /** What the large button does at once. The menu then opens from a small button above it. */
    primary: LavaFabMenuAction? = null,
) {
    BackHandler(enabled = expanded) { onExpandedChange(false) }
    val colorScheme = MaterialTheme.colorScheme
    // The items keep room for one button below them, not for two: in a low window the last ones would lie under those.
    val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val asDropdown = primary != null && windowHeight < LeastHeightAboveTwoButtons

    FloatingActionButtonMenu(
        expanded = expanded && !asDropdown,
        modifier = modifier,
        button = {
            if (primary != null) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SmallFloatingActionButton(
                        onClick = { onExpandedChange(!expanded) },
                        containerColor = colorScheme.surfaceContainerHigh,
                        contentColor = colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .then(fabTestTag?.let(Modifier::testTag) ?: Modifier)
                            .semantics {
                                contentDescription = fabContentDescription
                                stateDescription = if (expanded) expandedStateDescription else collapsedStateDescription
                            },
                    ) {
                        Icon(if (expanded) Icons.Default.Close else Icons.Default.MoreHoriz, contentDescription = null)
                        if (asDropdown) LavaMenu(
                            expanded = expanded,
                            onDismissRequest = { onExpandedChange(false) },
                            actions = actions.map { action ->
                                LavaContextAction(
                                    id = action.id, label = action.label, onClick = action.onClick, contentDescription = action.contentDescription,
                                    leadingIcon = { Icon(action.icon, contentDescription = null) }, modifier = action.modifier,
                                )
                            },
                        )
                    }
                    FloatingActionButton(
                        onClick = {
                            onExpandedChange(false)
                            primary.onClick()
                        },
                        modifier = primary.modifier.semantics { contentDescription = primary.contentDescription },
                    ) { Icon(primary.icon, contentDescription = null) }
                }
                return@FloatingActionButtonMenu
            }
            ToggleFloatingActionButton(
                checked = expanded,
                onCheckedChange = onExpandedChange,
                modifier = Modifier
                    .then(fabTestTag?.let(Modifier::testTag) ?: Modifier)
                    .semantics {
                        contentDescription = fabContentDescription
                        stateDescription = if (expanded) {
                            expandedStateDescription
                        } else {
                            collapsedStateDescription
                        }
                        role = Role.Button
                    },
            ) {
                Icon(
                    imageVector = if (checkedProgress > 0.5f) Icons.Default.Close else Icons.Default.Add,
                    contentDescription = null,
                    // The container moves from primaryContainer to primary as the menu opens.
                    tint = lerp(colorScheme.iconOnPrimaryContainer, colorScheme.onPrimary, checkedProgress),
                )
            }
        },
    ) {
        if (!asDropdown) actions.forEach { action ->
            FloatingActionButtonMenuItem(
                onClick = {
                    onExpandedChange(false)
                    action.onClick()
                },
                icon = { Icon(action.icon, contentDescription = null) },
                text = { Text(action.label) },
                modifier = action.modifier.semantics {
                    contentDescription = action.contentDescription
                    role = Role.Button
                },
            )
        }
    }
}
