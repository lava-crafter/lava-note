// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design.component

import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Test

class LavaFloatingPanelPlacementTest {
    private val window = IntSize(2000, 1200)
    private val panel = IntSize(720, 500)
    private val margin = 16
    private val gap = 16

    private fun place(
        anchor: IntRect,
        side: LavaPanelSide,
        panel: IntSize = this.panel,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
        sheet: Boolean = false,
    ) = floatingPanelPlacement(anchor, window, panel, side, layoutDirection, margin, gap, sheet)

    @Test
    fun opensBelowTheControlLinedUpWithItsStartEdge() {
        val placement = place(IntRect(400, 40, 496, 136), LavaPanelSide.BELOW)

        assertEquals(IntOffset(400, 152), placement.offset)
        assertEquals(TransformOrigin(48f / 720f, 0f), placement.transformOrigin)
    }

    @Test
    fun linesUpWithTheEndEdgeInRightToLeftLayouts() {
        val placement = place(IntRect(1400, 40, 1496, 136), LavaPanelSide.BELOW, layoutDirection = LayoutDirection.Rtl)

        assertEquals(IntOffset(1496 - 720, 152), placement.offset)
    }

    @Test
    fun opensAboveAToolbarDockedAtTheBottom() {
        val placement = place(IntRect(400, 1080, 496, 1176), LavaPanelSide.ABOVE)

        assertEquals(IntOffset(400, 1080 - 16 - 500), placement.offset)
        assertEquals(1f, placement.transformOrigin.pivotFractionY)
    }

    @Test
    fun movesToTheOtherSideWhenOnlyThatOneHasRoom() {
        // Asked for below, but a control this low leaves room only above.
        val below = place(IntRect(400, 900, 496, 996), LavaPanelSide.BELOW)
        assertEquals(900 - 16 - 500, below.offset.y)

        // Asked for the right of a control on the right edge.
        val right = place(IntRect(1880, 300, 1976, 396), LavaPanelSide.RIGHT)
        assertEquals(1880 - 16 - 720, right.offset.x)
        assertEquals(1f, right.transformOrigin.pivotFractionX)
    }

    @Test
    fun staysOnTheAskedSideWhenNeitherSideHasRoom() {
        val tall = IntSize(720, 1100)
        val placement = place(IntRect(400, 500, 496, 596), LavaPanelSide.BELOW, panel = tall)

        // Pushed up inside the window instead, over the control.
        assertEquals(IntOffset(400, 1200 - 16 - 1100), placement.offset)
    }

    @Test
    fun opensBesideAVerticalToolbar() {
        val placement = place(IntRect(8, 300, 104, 396), LavaPanelSide.RIGHT)

        assertEquals(IntOffset(104 + 16, 300), placement.offset)
        assertEquals(TransformOrigin(0f, 48f / 500f), placement.transformOrigin)
    }

    @Test
    fun isPushedInsideTheWindowByTheMargin() {
        val nearEnd = place(IntRect(1900, 40, 1996, 136), LavaPanelSide.BELOW)
        assertEquals(2000 - 16 - 720, nearEnd.offset.x)

        val nearStart = place(IntRect(-40, 40, 56, 136), LavaPanelSide.BELOW)
        assertEquals(16, nearStart.offset.x)

        val lowBeside = place(IntRect(8, 1000, 104, 1096), LavaPanelSide.RIGHT)
        assertEquals(1200 - 16 - 500, lowBeside.offset.y)
    }

    @Test
    fun aPanelWiderThanTheWindowStartsAtTheMargin() {
        val placement = place(IntRect(400, 40, 496, 136), LavaPanelSide.BELOW, panel = IntSize(2100, 500))

        assertEquals(16, placement.offset.x)
    }

    @Test
    fun aSheetSitsCenteredOnTheBottomEdge() {
        val placement = place(IntRect(400, 40, 496, 136), LavaPanelSide.BELOW, panel = IntSize(1280, 600), sheet = true)

        assertEquals(IntOffset((2000 - 1280) / 2, 1200 - 600), placement.offset)
        assertEquals(TransformOrigin(0.5f, 1f), placement.transformOrigin)
    }

    @Test
    fun aSheetOpensAboveAToolbarDockedAtTheBottom() {
        val placement = place(IntRect(400, 1104, 496, 1200), LavaPanelSide.ABOVE, panel = IntSize(1280, 600), sheet = true)

        assertEquals(IntOffset((2000 - 1280) / 2, 1104 - 16 - 600), placement.offset)
    }

    @Test
    fun aSheetWithNoRoomAboveTheControlStaysOnTheBottomEdge() {
        val placement = place(IntRect(400, 500, 496, 596), LavaPanelSide.ABOVE, panel = IntSize(1280, 1000), sheet = true)

        assertEquals(1200 - 1000, placement.offset.y)
    }

    @Test
    fun aSheetThatMayCoverItsControlStaysOnTheBottomEdge() {
        fun y(covers: Boolean) = floatingPanelPlacement(
            IntRect(300, 663, 400, 800), IntSize(412, 915), IntSize(412, 590), LavaPanelSide.ABOVE, LayoutDirection.Ltr, 8, 8,
            sheet = true, sheetCoversControl = covers,
        ).offset.y
        assertEquals(65, y(covers = false))
        assertEquals(325, y(covers = true))
    }
}
