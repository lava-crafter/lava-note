package com.lavacrafter.notes.workspace.ui

import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.ui.toolbar.ToolbarDockEdge
import org.junit.Assert.assertEquals
import org.junit.Test

class CanvasChromeRegionsTest {
    @Test
    fun expandedTabBarStacksAboveTopToolbarAndSidebarOccupiesLeftRegion() {
        val regions = resolveCanvasChromeRegions(
            tabBarExpanded = true,
            dockEdge = ToolbarDockEdge.TOP,
            sidebarVisible = true,
        )

        assertEquals(112.dp, regions.topChromeHeight)
        assertEquals(280.dp, regions.leftChromeWidth)
        assertEquals(0.dp, regions.rightChromeWidth)
        assertEquals(0.dp, regions.bottomChromeHeight)
    }

    @Test
    fun leftDockIsOutsideSidebar() {
        val regions = resolveCanvasChromeRegions(
            tabBarExpanded = false,
            dockEdge = ToolbarDockEdge.LEFT,
            sidebarVisible = true,
        )

        assertEquals(336.dp, regions.leftChromeWidth)
        assertEquals(0.dp, regions.topChromeHeight)
    }

    @Test
    fun rightAndBottomDocksReserveTheirOwnEdges() {
        val right = resolveCanvasChromeRegions(false, ToolbarDockEdge.RIGHT, false)
        val bottom = resolveCanvasChromeRegions(false, ToolbarDockEdge.BOTTOM, false)

        assertEquals(56.dp, right.rightChromeWidth)
        assertEquals(56.dp, bottom.bottomChromeHeight)
    }

    @Test
    fun collapsedTabBarReleasesTabRegionForEveryToolbarEdge() {
        val top = resolveCanvasChromeRegions(false, ToolbarDockEdge.TOP, false)
        val left = resolveCanvasChromeRegions(false, ToolbarDockEdge.LEFT, false)
        val right = resolveCanvasChromeRegions(false, ToolbarDockEdge.RIGHT, false)
        val bottom = resolveCanvasChromeRegions(false, ToolbarDockEdge.BOTTOM, false)

        assertEquals(56.dp, top.topChromeHeight)
        assertEquals(0.dp, left.topChromeHeight)
        assertEquals(0.dp, right.topChromeHeight)
        assertEquals(0.dp, bottom.topChromeHeight)
    }
}
