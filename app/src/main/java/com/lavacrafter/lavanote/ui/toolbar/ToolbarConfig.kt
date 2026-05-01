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
    MATH_EDITOR,
    SHAPES,
    UNDO,
    REDO,
    SIDEBAR,
}

@Serializable
enum class ToolbarOrientation {
    HORIZONTAL,
    VERTICAL,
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
) {
    companion object {
        val defaultActions = listOf(
            ToolbarAction.PEN,
            ToolbarAction.HIGHLIGHTER,
            ToolbarAction.ERASER,
            ToolbarAction.ADD_PAGE,
            ToolbarAction.PDF_IMPORT,
            ToolbarAction.LASSO,
            ToolbarAction.MATH_PAGE,
            ToolbarAction.MATH_EDITOR,
            ToolbarAction.SHAPES,
            ToolbarAction.UNDO,
            ToolbarAction.REDO,
            ToolbarAction.SIDEBAR,
        )

        val essentialActions = setOf(
            ToolbarAction.PEN,
            ToolbarAction.ERASER,
            ToolbarAction.UNDO,
            ToolbarAction.REDO,
        )
    }

    fun sanitized(): ToolbarLayoutConfig {
        val deduped = visibleActions.distinct()
        val withEssentials = (deduped + essentialActions.filterNot { it in deduped })
        return copy(
            visibleActions = if (withEssentials.isEmpty()) defaultActions else withEssentials,
            position = position.clamped(),
        )
    }
}
