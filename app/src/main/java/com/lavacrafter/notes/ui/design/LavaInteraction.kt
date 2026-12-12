// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design

data class LavaInteractionTokens(
    val selectedContainerAlpha: Float = 0.16f,
    val hoveredContainerAlpha: Float = 0.08f,
    val pressedContainerAlpha: Float = 0.12f,
    val focusedBorderAlpha: Float = 0.72f,
    /** Material 3 disabled content opacity. */
    val disabledContentAlpha: Float = 0.38f,
)

object LavaInteraction {
    val defaults = LavaInteractionTokens()
}
