// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.toolbar

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color

/**
 * The editor toolbar's colors. All are neutral: the only color on the toolbar is ink (the quick
 * colors and the ink bars under the pens), so a theme color cannot be mistaken for an ink.
 */
internal object ToolbarColors {
    /** Strength of the selected tool's grey, over the toolbar's own background. */
    private const val SELECTED_ALPHA = 0.12f

    /** Behind the selected tool: mid grey, so black and white ink bars stay visible on it. */
    val selectedContainer: Color
        @Composable @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.onSurface.copy(alpha = SELECTED_ALPHA)

    val content: Color
        @Composable @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.onSurface

    /** The toolbar's background, floating or docked. */
    val container: Color
        @Composable @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f)

    /** The thin outline that replaces most of the shadow at rest. */
    val outline: Color
        @Composable @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.outlineVariant
}
