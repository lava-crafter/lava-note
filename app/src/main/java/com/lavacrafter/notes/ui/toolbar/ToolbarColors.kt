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

    /** The docked band, the toolbar's whole edge of the window. */
    val band: Color
        @Composable @ReadOnlyComposable
        get() = toolbarBandColor(MaterialTheme.colorScheme)

    /** The thin outline of a floating toolbar, and the line between the docked band and the page. */
    val outline: Color
        @Composable @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.outlineVariant
}

/**
 * The toolbar's own color, opaque: the whole docked band is painted in it, so a docked toolbar is
 * one strip with the band, like a system bar. White in the light theme, because the desk around
 * the page ([com.lavacrafter.notes.canvas.ui.CANVAS_DESK_COLOR]) is the same light grey as
 * `surfaceContainerHigh`, and a toolbar in that grey had no visible edge there. In the dark theme
 * the dark container already stands out from the light desk.
 */
internal fun toolbarBandColor(scheme: ColorScheme): Color {
    val isLight = scheme.surface.luminance() > 0.5f
    return if (isLight) scheme.surfaceContainerLowest else scheme.surfaceContainerHigh
}

/** The floating toolbar's background: the band color, slightly see-through. */
internal fun toolbarContainerColor(scheme: ColorScheme): Color = toolbarBandColor(scheme).copy(alpha = 0.94f)
