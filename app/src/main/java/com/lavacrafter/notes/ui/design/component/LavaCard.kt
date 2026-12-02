// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import com.lavacrafter.notes.ui.design.LavaSpacing

/** Card surface with the same interaction, selected-state, and shape tokens as other primitives. */
@Composable
fun LavaCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    contentDescription: String? = null,
    shape: Shape = MaterialTheme.shapes.medium,
    content: @Composable ColumnScope.() -> Unit,
) {
    LavaInteractiveSurface(
        modifier = modifier,
        enabled = enabled,
        selected = selected,
        selectionSemantics = selected,
        contentDescription = contentDescription,
        onClick = onClick,
        shape = shape,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(LavaSpacing.large),
    ) {
        Column(content = content)
    }
}
