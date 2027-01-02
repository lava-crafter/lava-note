// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Test

class CanvasUiStateTest {
    @Test
    fun writingToolRemainsAvailableWhileUsingNonWritingTools() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)

        assertEquals(ToolType.PEN, state.selectedToolType)
        assertEquals(ToolType.PEN, state.lastWritingToolType)

        state.selectedToolType = ToolType.HIGHLIGHTER
        state.selectedToolType = ToolType.ERASER
        assertEquals(ToolType.ERASER, state.selectedToolType)
        assertEquals(ToolType.HIGHLIGHTER, state.lastWritingToolType)

        state.selectedToolType = ToolType.LASSO
        state.selectedToolType = ToolType.SHAPES
        assertEquals(ToolType.HIGHLIGHTER, state.lastWritingToolType)

        state.selectedToolType = ToolType.PEN
        assertEquals(ToolType.PEN, state.lastWritingToolType)
    }

    @Test
    fun lassoRemembersTheToolItWasEnteredFrom() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)

        state.selectedToolType = ToolType.LASSO
        assertEquals(ToolType.PEN, state.toolBeforeLasso)

        state.selectedToolType = ToolType.ERASER
        state.selectedToolType = ToolType.LASSO
        assertEquals(ToolType.ERASER, state.toolBeforeLasso)

        // Selecting lasso again while in lasso keeps the tool it was entered from.
        state.selectedToolType = ToolType.LASSO
        assertEquals(ToolType.ERASER, state.toolBeforeLasso)

        state.selectedToolType = ToolType.SHAPES
        state.selectedToolType = ToolType.LASSO
        assertEquals(ToolType.SHAPES, state.toolBeforeLasso)
    }

    @Test
    fun aPlaceholderViewportIsNotSaved() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        // What the canvas shows while the note loads: leaving the app then must not save it as the note's place.
        state.updateViewport(scale = 1f, offsetX = 0f, offsetY = 0f)
        assertEquals(null, state.viewportToSave())

        state.initialViewportSet = true
        assertEquals(state.preciseViewportPosition(), state.viewportToSave())
    }
}
