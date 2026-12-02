// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.toolbar

import kotlinx.serialization.Serializable

@Serializable
enum class ToolbarAction {
    PEN,
    HIGHLIGHTER,
    ERASER,
    LASSO,
    ADD_PAGE,
    PDF_IMPORT,
    MATH_PAGE,
    /**
     * Retired (P7-B1): the note page has no math editor; math is edited in the math workspace only.
     * Kept so the ProtoBuf ordinals of the actions after it stay valid in saved layouts; removed by
     * [ToolbarLayoutConfig.sanitized] and never offered.
     */
    MATH_EDITOR,
    SHAPES,
    UNDO,
    REDO,
    TWO_FINGER_SCROLL,
}

@Serializable
enum class ToolbarOrientation {
    HORIZONTAL,
    VERTICAL,
}

@Serializable
enum class ToolbarDockEdge {
    NONE,
    TOP,
    BOTTOM,
    LEFT,
    RIGHT,
}

@Serializable
data class ToolbarPosition(
    val x: Float = 0.5f,
    val y: Float = 0.06f,
) {
    fun clamped(): ToolbarPosition {
        return ToolbarPosition(
            x = x.coerceIn(0f, 1f),
            y = y.coerceIn(0f, 1f),
        )
    }
}

@Serializable
data class ToolbarLayoutConfig(
    val orientation: ToolbarOrientation = ToolbarOrientation.HORIZONTAL,
    val visibleActions: List<ToolbarAction> = defaultActions,
    val position: ToolbarPosition = ToolbarPosition(),
    /** The docked edge. NONE preserves the legacy floating behavior. */
    val dockEdge: ToolbarDockEdge = ToolbarDockEdge.NONE,
    /** Normalized offset along the docked edge. */
    val dockedOffset: Float = 0.5f,
    /** Structural toolbar size. This affects slots, placement bounds, and docking thickness. */
    val toolbarScale: Float = DEFAULT_TOOLBAR_SCALE,
    /** Glyph-only size. This must not affect slots, placement, or hit targets. */
    val iconScale: Float = DEFAULT_TOOLBAR_ICON_SCALE,
    val schemaVersion: Int = 0,
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 2

        /** Actions no longer offered; dropped from saved layouts. */
        val retiredActions = setOf(ToolbarAction.MATH_EDITOR)

        val defaultActions = listOf(
            ToolbarAction.PEN,
            ToolbarAction.HIGHLIGHTER,
            ToolbarAction.ERASER,
            ToolbarAction.LASSO,
            ToolbarAction.SHAPES,
            ToolbarAction.UNDO,
            ToolbarAction.REDO,
            ToolbarAction.TWO_FINGER_SCROLL,
        )

        val essentialActions = setOf(
            ToolbarAction.PEN,
            ToolbarAction.ERASER,
        )
    }

    fun sanitized(): ToolbarLayoutConfig {
        val deduped = visibleActions.distinct().filterNot { it in retiredActions }
        val withEssentials = deduped + essentialActions.filterNot { it in deduped }
        val migrated = if (
            schemaVersion == 0 && ToolbarAction.TWO_FINGER_SCROLL !in withEssentials
        ) {
            withEssentials + ToolbarAction.TWO_FINGER_SCROLL
        } else {
            withEssentials
        }
        return copy(
            visibleActions = if (migrated.isEmpty()) defaultActions else migrated,
            position = position.clamped(),
            dockedOffset = dockedOffset.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 0.5f,
            toolbarScale = toolbarScale.takeIf(Float::isFinite)
                ?.coerceIn(MIN_TOOLBAR_SCALE, MAX_TOOLBAR_SCALE) ?: DEFAULT_TOOLBAR_SCALE,
            iconScale = iconScale.takeIf(Float::isFinite)
                ?.coerceIn(MIN_TOOLBAR_ICON_SCALE, MAX_TOOLBAR_ICON_SCALE) ?: DEFAULT_TOOLBAR_ICON_SCALE,
            schemaVersion = CURRENT_SCHEMA_VERSION,
        )
    }

    fun undocked(): ToolbarLayoutConfig = copy(dockEdge = ToolbarDockEdge.NONE)
}

/** Resolves the presentation orientation, including the orientation imposed by a dock edge. */
internal fun ToolbarLayoutConfig.resolvedOrientation(): ToolbarOrientation = when (dockEdge) {
    ToolbarDockEdge.TOP, ToolbarDockEdge.BOTTOM -> ToolbarOrientation.HORIZONTAL
    ToolbarDockEdge.LEFT, ToolbarDockEdge.RIGHT -> ToolbarOrientation.VERTICAL
    ToolbarDockEdge.NONE -> orientation
}
