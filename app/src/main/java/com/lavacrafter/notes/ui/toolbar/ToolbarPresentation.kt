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

/** Kinds of toolbar actions. The toolbar leaves a gap where one kind ends and another begins. */
internal enum class ToolbarActionGroup {
    /** Pens, eraser, lasso and shapes; the quick colors belong here too. */
    TOOLS,
    HISTORY,
    OTHER,
}

internal val ToolbarAction.group: ToolbarActionGroup
    get() = when (this) {
        ToolbarAction.PEN,
        ToolbarAction.HIGHLIGHTER,
        ToolbarAction.ERASER,
        ToolbarAction.LASSO,
        ToolbarAction.SHAPES,
        -> ToolbarActionGroup.TOOLS

        ToolbarAction.UNDO,
        ToolbarAction.REDO,
        -> ToolbarActionGroup.HISTORY

        ToolbarAction.ADD_PAGE,
        ToolbarAction.PDF_IMPORT,
        ToolbarAction.MATH_PAGE,
        ToolbarAction.MATH_EDITOR,
        ToolbarAction.TWO_FINGER_SCROLL,
        -> ToolbarActionGroup.OTHER
    }

/**
 * For each action in configured order, whether a group gap goes before it. Groups follow the
 * order the user chose rather than reordering it, so a customised toolbar is grouped as well.
 */
internal fun toolbarGroupGapsBefore(actions: List<ToolbarAction>): List<Boolean> =
    actions.mapIndexed { index, action -> index > 0 && actions[index - 1].group != action.group }
