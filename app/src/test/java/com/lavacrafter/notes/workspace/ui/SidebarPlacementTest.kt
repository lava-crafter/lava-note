// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.ui.toolbar.ToolbarDockEdge
import org.junit.Assert.assertEquals
import org.junit.Test

class SidebarPlacementTest {
    private val band = 40.dp

    private fun card(dock: ToolbarDockEdge, tabs: Boolean = true, width: Int = 1000, height: Int = 800) =
        sidebarCardPlacement(
            availableWidth = width.dp,
            availableHeight = height.dp,
            regions = resolveCanvasChromeRegions(tabBarExpanded = tabs, dockEdge = dock, dockedRegionThickness = band),
            dockEdge = dock,
        )

    @Test
    fun `the card is 320dp wide and 8dp from the edges`() {
        val placement = card(ToolbarDockEdge.TOP, tabs = false)
        assertEquals(SidebarCardPlacement(start = 8.dp, top = 48.dp, width = 320.dp, height = 744.dp), placement)
    }

    @Test
    fun `with the button on a docked band the card starts below the band`() {
        // Tabs 56dp, band 40dp.
        assertEquals(104.dp, card(ToolbarDockEdge.TOP).top)
        val bottomDock = card(ToolbarDockEdge.BOTTOM)
        assertEquals(64.dp, bottomDock.top)
        assertEquals(800.dp - 64.dp - 40.dp - 8.dp, bottomDock.height)
    }

    @Test
    fun `with the button over the page the card starts below the button`() {
        // Tabs 56dp, then the button 12dp in and 48dp tall.
        assertEquals(56.dp + 12.dp + 48.dp + 8.dp, card(ToolbarDockEdge.NONE).top)
        assertEquals(56.dp + 12.dp + 48.dp + 8.dp, card(ToolbarDockEdge.RIGHT).top)
        val leftDock = card(ToolbarDockEdge.LEFT)
        assertEquals(48.dp, leftDock.start)
        assertEquals(56.dp + 12.dp + 48.dp + 8.dp, leftDock.top)
    }

    @Test
    fun `a narrow or short area never gives a negative size`() {
        val placement = card(ToolbarDockEdge.LEFT, width = 40, height = 60)
        assertEquals(0.dp, placement.width)
        assertEquals(0.dp, placement.height)
    }
}
