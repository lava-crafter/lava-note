package com.lavacrafter.notes.canvas.ui

import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Test

class CanvasToolbarInteractionTest {
    @Test
    fun penToHighlighterSelectsOnly() {
        assertEquals(ToolTapResult.SelectOnly, resolveToolTap(ToolType.PEN, ToolType.HIGHLIGHTER))
    }

    @Test
    fun selectedHighlighterOpensSettings() {
        assertEquals(ToolTapResult.OpenSettings, resolveToolTap(ToolType.HIGHLIGHTER, ToolType.HIGHLIGHTER))
    }

    @Test
    fun penToEraserSelectsOnly() {
        assertEquals(ToolTapResult.SelectOnly, resolveToolTap(ToolType.PEN, ToolType.ERASER))
    }

    @Test
    fun selectedEraserOpensSettings() {
        assertEquals(ToolTapResult.OpenSettings, resolveToolTap(ToolType.ERASER, ToolType.ERASER))
    }

    @Test
    fun penToShapesSelectsOnly() {
        assertEquals(ToolTapResult.SelectOnly, resolveToolTap(ToolType.PEN, ToolType.SHAPES))
    }

    @Test
    fun selectedShapesOpensSettings() {
        assertEquals(ToolTapResult.OpenSettings, resolveToolTap(ToolType.SHAPES, ToolType.SHAPES))
    }
}
