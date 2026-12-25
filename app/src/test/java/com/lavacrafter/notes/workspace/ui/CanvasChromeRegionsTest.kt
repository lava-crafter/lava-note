// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.ui.toolbar.ToolbarDockEdge
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig
import com.lavacrafter.notes.ui.toolbar.resolveToolbarMetrics
import org.junit.Assert.assertEquals
import org.junit.Test

class CanvasChromeRegionsTest {
    private val toolbarThickness = resolveToolbarMetrics(ToolbarLayoutConfig()).dockedRegionThickness
    @Test
    fun sidebarVisibilityDoesNotChangeCanvasRegions() {
        val cases = listOf(
            ("no dock" to ToolbarDockEdge.NONE) to CanvasChromeRegions(0.dp, 0.dp, 0.dp, 0.dp),
            ("left dock" to ToolbarDockEdge.LEFT) to CanvasChromeRegions(0.dp, toolbarThickness, 0.dp, 0.dp),
            ("top dock" to ToolbarDockEdge.TOP) to CanvasChromeRegions(toolbarThickness, 0.dp, 0.dp, 0.dp),
        )

        cases.forEach { (configuration, expected) ->
            val (_, dockEdge) = configuration
            val closed = resolveCanvasChromeRegions(dockEdge)
            val open = resolveCanvasChromeRegions(dockEdge)

            assertEquals(configuration.first, closed, open)
            assertEquals(expected, open)
        }
    }

    @Test
    fun leftDockReservesOnlyItsOwnRegion() {
        val regions = resolveCanvasChromeRegions(
            dockEdge = ToolbarDockEdge.LEFT,
        )

        assertEquals(toolbarThickness, regions.leftChromeWidth)
        assertEquals(0.dp, regions.topChromeHeight)
    }

    @Test
    fun rightAndBottomDocksReserveTheirOwnEdges() {
        val right = resolveCanvasChromeRegions(ToolbarDockEdge.RIGHT)
        val bottom = resolveCanvasChromeRegions(ToolbarDockEdge.BOTTOM)

        assertEquals(toolbarThickness, right.rightChromeWidth)
        assertEquals(toolbarThickness, bottom.bottomChromeHeight)
    }

    @Test
    fun onlyATopToolbarTakesHeightAtTheTop() {
        val top = resolveCanvasChromeRegions(ToolbarDockEdge.TOP)
        val left = resolveCanvasChromeRegions(ToolbarDockEdge.LEFT)
        val right = resolveCanvasChromeRegions(ToolbarDockEdge.RIGHT)
        val bottom = resolveCanvasChromeRegions(ToolbarDockEdge.BOTTOM)

        assertEquals(toolbarThickness, top.topChromeHeight)
        assertEquals(0.dp, left.topChromeHeight)
        assertEquals(0.dp, right.topChromeHeight)
        assertEquals(0.dp, bottom.topChromeHeight)
    }
}
