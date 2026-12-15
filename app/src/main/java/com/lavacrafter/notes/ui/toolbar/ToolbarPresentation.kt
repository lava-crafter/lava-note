// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.toolbar

import com.lavacrafter.notes.model.ToolType

/** The most quick colors the toolbar shows. */
internal const val TOOLBAR_QUICK_COLOR_LIMIT = 5

/**
 * Index of the configured action that the quick colors follow: the last pen or highlighter, or
 * -1 when the toolbar has neither.
 *
 * The toolbar always shows every configured action and every quick color in this order. When
 * they do not fit, it scrolls along its main axis instead of hiding any of them.
 */
internal fun quickColorAnchorIndex(actions: List<ToolbarAction>): Int =
    actions.indexOfLast { it == ToolbarAction.PEN || it == ToolbarAction.HIGHLIGHTER }

/** The canvas tool an action selects, or null for actions that are not tools. */
internal fun ToolbarAction.toolType(): ToolType? = when (this) {
    ToolbarAction.PEN -> ToolType.PEN
    ToolbarAction.HIGHLIGHTER -> ToolType.HIGHLIGHTER
    ToolbarAction.ERASER -> ToolType.ERASER
    ToolbarAction.LASSO -> ToolType.LASSO
    ToolbarAction.SHAPES -> ToolType.SHAPES
    else -> null
}
