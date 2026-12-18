// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.toolbar

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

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
        get() = toolbarContainerColor(MaterialTheme.colorScheme)

    /** The thin outline that replaces most of the shadow at rest. */
    val outline: Color
        @Composable @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.outlineVariant
}

/**
 * In the light theme the toolbar is white: the desk around the page and the docked region
 * ([com.lavacrafter.notes.canvas.ui.CANVAS_DESK_COLOR]) are the same light grey as
 * `surfaceContainerHigh`, so a toolbar in that grey had no visible edge there. In the dark theme
 * the dark container already stands out from the light desk.
 */
internal fun toolbarContainerColor(scheme: ColorScheme): Color {
    val isLight = scheme.surface.luminance() > 0.5f
    val base = if (isLight) scheme.surfaceContainerLowest else scheme.surfaceContainerHigh
    return base.copy(alpha = 0.94f)
}
