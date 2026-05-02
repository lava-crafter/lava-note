package com.lavacrafter.notes.ui.toolbar
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/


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
            ToolbarAction.LASSO,
            ToolbarAction.SHAPES,
            ToolbarAction.UNDO,
            ToolbarAction.REDO,
            ToolbarAction.SIDEBAR,
        )

        val essentialActions = setOf(
            ToolbarAction.PEN,
            ToolbarAction.ERASER,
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
