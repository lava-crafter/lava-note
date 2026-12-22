// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * A top-level destination in the navigation rail or bar: an icon over its label. The selected item
 * gets a container in the theme's [shape], so the square style has square indicators, and the
 * press feedback of the other Lava controls. Exposed as a selectable tab.
 */
@Composable
fun LavaNavigationItem(
    selected: Boolean,
    onClick: () -> Unit,
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.medium,
) {
    val colors = MaterialTheme.colorScheme
    LavaInteractiveSurface(
        modifier = modifier,
        selected = selected,
        selectionSemantics = true,
        onClick = onClick,
        shape = shape,
        minWidth = 64.dp,
        minHeight = 56.dp,
        contentColor = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
        selectedContainerColor = colors.secondaryContainer,
        selectedBorderColor = colors.secondaryContainer,
        role = Role.Tab,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}
