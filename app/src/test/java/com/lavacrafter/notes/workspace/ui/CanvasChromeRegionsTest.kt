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
            Triple("no dock", false, ToolbarDockEdge.NONE) to CanvasChromeRegions(0.dp, 0.dp, 0.dp, 0.dp),
            Triple("left dock", false, ToolbarDockEdge.LEFT) to CanvasChromeRegions(0.dp, toolbarThickness, 0.dp, 0.dp),
            Triple("top dock", false, ToolbarDockEdge.TOP) to CanvasChromeRegions(toolbarThickness, 0.dp, 0.dp, 0.dp),
            Triple("tab bar", true, ToolbarDockEdge.NONE) to CanvasChromeRegions(56.dp, 0.dp, 0.dp, 0.dp),
        )

        cases.forEach { (configuration, expected) ->
            val (_, tabBarExpanded, dockEdge) = configuration
            val closed = resolveCanvasChromeRegions(tabBarExpanded, dockEdge)
            val open = resolveCanvasChromeRegions(tabBarExpanded, dockEdge)

            assertEquals(configuration.first, closed, open)
            assertEquals(expected, open)
        }
    }

    @Test
    fun expandedTabBarStacksAboveTopToolbar() {
        val regions = resolveCanvasChromeRegions(
            tabBarExpanded = true,
            dockEdge = ToolbarDockEdge.TOP,
        )

        assertEquals(56.dp + toolbarThickness, regions.topChromeHeight)
        assertEquals(0.dp, regions.leftChromeWidth)
        assertEquals(0.dp, regions.rightChromeWidth)
        assertEquals(0.dp, regions.bottomChromeHeight)
    }

    @Test
    fun leftDockReservesOnlyItsOwnRegion() {
        val regions = resolveCanvasChromeRegions(
            tabBarExpanded = false,
            dockEdge = ToolbarDockEdge.LEFT,
        )

        assertEquals(toolbarThickness, regions.leftChromeWidth)
        assertEquals(0.dp, regions.topChromeHeight)
    }

    @Test
    fun rightAndBottomDocksReserveTheirOwnEdges() {
        val right = resolveCanvasChromeRegions(false, ToolbarDockEdge.RIGHT)
        val bottom = resolveCanvasChromeRegions(false, ToolbarDockEdge.BOTTOM)

        assertEquals(toolbarThickness, right.rightChromeWidth)
        assertEquals(toolbarThickness, bottom.bottomChromeHeight)
    }

    @Test
    fun collapsedTabBarReleasesTabRegionForEveryToolbarEdge() {
        val top = resolveCanvasChromeRegions(false, ToolbarDockEdge.TOP)
        val left = resolveCanvasChromeRegions(false, ToolbarDockEdge.LEFT)
        val right = resolveCanvasChromeRegions(false, ToolbarDockEdge.RIGHT)
        val bottom = resolveCanvasChromeRegions(false, ToolbarDockEdge.BOTTOM)

        assertEquals(toolbarThickness, top.topChromeHeight)
        assertEquals(0.dp, left.topChromeHeight)
        assertEquals(0.dp, right.topChromeHeight)
        assertEquals(0.dp, bottom.topChromeHeight)
    }
}
