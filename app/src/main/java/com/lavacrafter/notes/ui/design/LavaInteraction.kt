// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

data class LavaInteractionTokens(
    val selectedContainerAlpha: Float = 0.16f,
    val hoveredContainerAlpha: Float = 0.08f,
    val pressedContainerAlpha: Float = 0.12f,
    val focusedBorderAlpha: Float = 0.72f,
    /** Material 3 disabled content opacity. */
    val disabledContentAlpha: Float = 0.38f,
    /** Scale of a pressed control, drawing only. */
    val pressedScale: Float = 0.92f,
    /** Largest shrink of a pressed control along its longer side, so large cards barely move. */
    val maxPressedShrink: Dp = 8.dp,
)

object LavaInteraction {
    val defaults = LavaInteractionTokens()
}
