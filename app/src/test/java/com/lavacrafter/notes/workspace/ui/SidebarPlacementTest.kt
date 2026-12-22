// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.ui.toolbar.ToolbarDockEdge
import com.lavacrafter.notes.canvas.ui.SidebarSheetHeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
        assertEquals(SidebarCardPlacement(start = 8.dp, top = 48.dp, width = 320.dp, height = 744.dp, coversToggle = false), placement)
    }

    @Test
    fun `with the button on a docked band the card starts below the band`() {
        // Tabs 56dp, band 40dp.
        assertEquals(104.dp, card(ToolbarDockEdge.TOP).top)
        val bottomDock = card(ToolbarDockEdge.BOTTOM)
        assertEquals(64.dp, bottomDock.top)
        assertEquals(800.dp - 64.dp - 40.dp - 8.dp, bottomDock.height)
        assertFalse(bottomDock.coversToggle)
    }

    @Test
    fun `with the button over the page the card covers it and starts below the tabs`() {
        for (dock in listOf(ToolbarDockEdge.NONE, ToolbarDockEdge.LEFT, ToolbarDockEdge.RIGHT)) {
            assertEquals("$dock", 56.dp + 8.dp, card(dock).top)
            assertEquals("$dock", 800.dp - 64.dp - 8.dp, card(dock).height)
            assertTrue("$dock", card(dock).coversToggle)
        }
        val leftDock = card(ToolbarDockEdge.LEFT)
        assertEquals(48.dp, leftDock.start)
    }

    @Test
    fun `a narrow or short area never gives a negative size`() {
        val placement = card(ToolbarDockEdge.LEFT, width = 40, height = 60)
        assertEquals(0.dp, placement.width)
        assertEquals(0.dp, placement.height)
    }

    private fun placement(dock: ToolbarDockEdge, width: Int, height: Int = 800, tabs: Boolean = true) =
        sidebarPlacement(
            availableWidth = width.dp,
            availableHeight = height.dp,
            regions = resolveCanvasChromeRegions(tabBarExpanded = tabs, dockEdge = dock, dockedRegionThickness = band),
            dockEdge = dock,
        )

    @Test
    fun `areas narrower than 600dp get a bottom sheet`() {
        assertTrue(placement(ToolbarDockEdge.TOP, width = 599) is SidebarSheetPlacement)
        assertTrue(placement(ToolbarDockEdge.TOP, width = 600) is SidebarCardPlacement)
    }

    @Test
    fun `the sheet spans the page between side toolbars and opens at half the page height`() {
        val sheet = placement(ToolbarDockEdge.TOP, width = 400) as SidebarSheetPlacement
        // Tabs 56dp and band 40dp above; full height leaves 8dp below them.
        assertEquals(SidebarSheetPlacement(start = 0.dp, end = 0.dp, top = 104.dp, bottom = 0.dp, halfHeight = 352.dp, fullHeight = 696.dp), sheet)
        val leftDock = placement(ToolbarDockEdge.LEFT, width = 400) as SidebarSheetPlacement
        assertEquals(40.dp, leftDock.start)
        assertEquals(0.dp, leftDock.end)
    }

    @Test
    fun `the sheet rests above a toolbar docked at the bottom`() {
        val sheet = placement(ToolbarDockEdge.BOTTOM, width = 400) as SidebarSheetPlacement
        assertEquals(40.dp, sheet.bottom)
        assertEquals(64.dp, sheet.top)
        assertEquals(800.dp - 64.dp - 40.dp, sheet.fullHeight)
    }

    @Test
    fun `at full height the sheet leaves a floating sidebar button in view`() {
        val sheet = placement(ToolbarDockEdge.NONE, width = 400, tabs = false) as SidebarSheetPlacement
        assertEquals(12.dp + 48.dp + 8.dp, sheet.top)
    }

    @Test
    fun `a short area never gives the sheet a negative height`() {
        val sheet = placement(ToolbarDockEdge.TOP, width = 400, height = 60) as SidebarSheetPlacement
        assertEquals(0.dp, sheet.fullHeight)
        assertEquals(0.dp, sheet.halfHeight)
    }

    @Test
    fun `a sheet let go rests at the nearer height, moves one height on a fling and closes well below half`() {
        val half = 0.5f
        assertEquals(SidebarSheetHeight.Half, sheetRestingHeight(0.55f, half, velocity = 0f, flingVelocity = 100f))
        assertEquals(SidebarSheetHeight.Full, sheetRestingHeight(0.8f, half, velocity = 0f, flingVelocity = 100f))
        assertEquals(null, sheetRestingHeight(0.3f, half, velocity = 0f, flingVelocity = 100f))
        // Flings: down from full goes to half, down from half closes, up goes to full.
        assertEquals(SidebarSheetHeight.Half, sheetRestingHeight(0.9f, half, velocity = 500f, flingVelocity = 100f))
        assertEquals(null, sheetRestingHeight(0.5f, half, velocity = 500f, flingVelocity = 100f))
        assertEquals(SidebarSheetHeight.Full, sheetRestingHeight(0.5f, half, velocity = -500f, flingVelocity = 100f))
    }
}
