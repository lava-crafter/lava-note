// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.ui.toolbar.ToolbarDockEdge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceTabBarTest {
    private fun total(widths: List<Dp>) = widths.fold(0.dp) { sum, width -> sum + width } + WorkspaceTabBarDefaults.tabGap * (widths.size - 1)

    @Test
    fun aFewTabsShareTheWidthAndOfManyTheCurrentStaysWide() {
        assertEquals(listOf(99.dp, 99.dp), workspaceTabWidths(2, 0, 200.dp))
        assertEquals("not wider than a title needs", listOf(160.dp, 160.dp), workspaceTabWidths(2, 0, 480.dp))
        val five = workspaceTabWidths(5, 2, 330.dp)
        assertEquals(96.dp, five[2])
        assertEquals(1, five.count { it == 96.dp })
        assertTrue(total(five) <= 330.dp)
        assertEquals("they scroll before they get too narrow", 48.dp, workspaceTabWidths(5, 0, 150.dp)[4])
        assertEquals(emptyList<Dp>(), workspaceTabWidths(0, 0, 100.dp))
    }

    @Test
    fun titlesThatBeginAlikeShowWhereTheyDiffer() {
        assertEquals(listOf("…10", "…12", "Groceries"), workspaceTabLabels(listOf("Lecture 10", "Lecture 12", "Groceries")))
        assertEquals(listOf("…waves", "…optics"), workspaceTabLabels(listOf("Physics waves", "Physics optics")))
        assertEquals(listOf("…1讲", "…12讲"), workspaceTabLabels(listOf("线性代数第1讲", "线性代数第12讲")))
        assertEquals("the same title twice", listOf("Lecture", "Lecture"), workspaceTabLabels(listOf("Lecture", "Lecture")))
        assertEquals("a short beginning stays", listOf("HW 1", "HW 2"), workspaceTabLabels(listOf("HW 1", "HW 2")))
        assertEquals("one is the beginning of the other", listOf("Lecture", "…notes"), workspaceTabLabels(listOf("Lecture", "Lecture notes")))
    }

    /** Wherever the bar is, the page under it starts below it, and no other pane has to move. */
    @Test
    fun onlyAPageUnderTheBarMakesRoomForIt() {
        val bar = Rect(700f, 6f, 1274f, 54f)
        assertEquals(54f, heightUnderTabBar(Rect(640f, 0f, 1280f, 800f), bar))
        assertEquals(14f, heightUnderTabBar(Rect(640f, 40f, 1280f, 800f), bar))
        assertEquals("beside it", 0f, heightUnderTabBar(Rect(0f, 0f, 640f, 800f), bar))
        assertEquals("below it", 0f, heightUnderTabBar(Rect(0f, 400f, 1280f, 800f), bar))
        assertEquals("no bar", 0f, heightUnderTabBar(Rect(0f, 0f, 1280f, 800f), null))
    }

    private fun placement(dock: ToolbarDockEdge, toolbar: DpBounds?, width: Dp = 1280.dp) =
        workspaceTabBarPlacement(width, resolveCanvasChromeRegions(dock, 40.dp), toolbar)

    @Test
    fun theBarIsBesideTheToolbarWhereThereIsRoom() {
        val floating = placement(ToolbarDockEdge.NONE, DpBounds(315.dp, 20.dp, 965.dp, 68.dp))
        assertEquals(WorkspaceTabBarPlacement(top = 20.dp, end = 6.dp, maxWidth = 301.dp), floating)
        val docked = placement(ToolbarDockEdge.TOP, DpBounds(315.dp, 0.dp, 965.dp, 40.dp))
        assertEquals(0.dp, docked.top)
        assertEquals(301.dp, docked.maxWidth)
    }

    @Test
    fun withoutRoomItIsBelowTheToolbar() {
        assertEquals(74.dp, placement(ToolbarDockEdge.NONE, DpBounds(8.dp, 20.dp, 376.dp, 68.dp), 384.dp).top)
        val docked = placement(ToolbarDockEdge.TOP, DpBounds(0.dp, 0.dp, 384.dp, 40.dp), 384.dp)
        assertEquals(46.dp, docked.top)
        assertTrue("it leaves the sidebar button free", docked.maxWidth <= 384.dp - 72.dp)
    }

    /** A phone 384dp wide. */
    @Test
    fun anUprightToolbarLeavesTheBarItsWiderSide() {
        val left = placement(ToolbarDockEdge.NONE, DpBounds(130.dp, 20.dp, 178.dp, 500.dp), 384.dp)
        assertEquals("at the end", 6.dp, left.end)
        assertEquals(192.dp, left.maxWidth)
        val center = placement(ToolbarDockEdge.NONE, DpBounds(172.dp, 20.dp, 212.dp, 500.dp), 384.dp)
        assertEquals(158.dp, center.maxWidth)
        val right = placement(ToolbarDockEdge.NONE, DpBounds(300.dp, 20.dp, 348.dp, 500.dp), 384.dp)
        assertEquals("before it", 92.dp, right.end)
        assertEquals(220.dp, right.maxWidth)
    }

    @Test
    fun aCutoutMovesTheBarOnlyAsFarAsItReaches() {
        fun placement(dock: ToolbarDockEdge, toolbar: DpBounds?, top: Dp, end: Dp) =
            workspaceTabBarPlacement(800.dp, resolveCanvasChromeRegions(dock, 40.dp), toolbar, top, end)
        assertEquals(WorkspaceTabBarPlacement(35.dp, 6.dp, 480.dp), placement(ToolbarDockEdge.NONE, null, 35.dp, 0.dp))
        assertEquals("beside the toolbar in its band", 0.dp, placement(ToolbarDockEdge.TOP, DpBounds(0.dp, 0.dp, 400.dp, 40.dp), 35.dp, 0.dp).top)
        val side = placement(ToolbarDockEdge.NONE, DpBounds(100.dp, 20.dp, 400.dp, 68.dp), 0.dp, 35.dp)
        assertEquals(41.dp, side.end)
        assertTrue("clear of the toolbar", side.maxWidth <= 800.dp - 41.dp - 400.dp)
        assertEquals("the band is wider than the cutout", 46.dp, placement(ToolbarDockEdge.RIGHT, null, 0.dp, 35.dp).end)
    }

    @Test
    fun aToolbarElsewhereLeavesTheCornerFree() {
        assertEquals(6.dp, placement(ToolbarDockEdge.BOTTOM, DpBounds(0.dp, 760.dp, 800.dp, 800.dp), 800.dp).top)
        assertEquals(6.dp, placement(ToolbarDockEdge.NONE, DpBounds(300.dp, 400.dp, 900.dp, 448.dp)).top)
        assertEquals(6.dp, placement(ToolbarDockEdge.NONE, null).top)
        assertEquals(46.dp, placement(ToolbarDockEdge.RIGHT, null).end)
        assertEquals("in a band without a toolbar", 0.dp, placement(ToolbarDockEdge.TOP, null).top)
        val upright = placement(ToolbarDockEdge.NONE, DpBounds(1200.dp, 20.dp, 1248.dp, 600.dp))
        assertEquals("beside one that stands in the corner", 88.dp, upright.end)
        assertEquals(6.dp, upright.top)
    }
}
