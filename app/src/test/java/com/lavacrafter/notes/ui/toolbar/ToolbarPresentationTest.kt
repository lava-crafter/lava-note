// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.toolbar

import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolbarPresentationTest {
    @Test
    fun quickColorsFollowTheLastPenOrHighlighter() {
        assertEquals(1, quickColorAnchorIndex(ToolbarLayoutConfig.defaultActions))
        assertEquals(
            2,
            quickColorAnchorIndex(
                listOf(ToolbarAction.HIGHLIGHTER, ToolbarAction.UNDO, ToolbarAction.PEN, ToolbarAction.ERASER),
            ),
        )
    }

    @Test
    fun aToolbarWithoutPenOrHighlighterHasNoQuickColors() {
        assertEquals(-1, quickColorAnchorIndex(listOf(ToolbarAction.ERASER, ToolbarAction.UNDO)))
        assertEquals(-1, quickColorAnchorIndex(emptyList()))
    }

    @Test
    fun onlyToolActionsSelectATool() {
        assertEquals(ToolType.PEN, ToolbarAction.PEN.toolType())
        assertEquals(ToolType.HIGHLIGHTER, ToolbarAction.HIGHLIGHTER.toolType())
        assertEquals(ToolType.ERASER, ToolbarAction.ERASER.toolType())
        assertEquals(ToolType.LASSO, ToolbarAction.LASSO.toolType())
        assertEquals(ToolType.SHAPES, ToolbarAction.SHAPES.toolType())
        listOf(
            ToolbarAction.UNDO,
            ToolbarAction.REDO,
            ToolbarAction.ADD_PAGE,
            ToolbarAction.PDF_IMPORT,
            ToolbarAction.MATH_PAGE,
            ToolbarAction.MATH_EDITOR,
            ToolbarAction.TWO_FINGER_SCROLL,
        ).forEach { assertNull(it.name, it.toolType()) }
    }

    @Test
    fun theDefaultToolbarHasGapsBeforeUndoAndBeforeTwoFingerScroll() {
        val actions = ToolbarLayoutConfig.defaultActions
        val gaps = toolbarGroupGapsBefore(actions)

        assertEquals(
            listOf(ToolbarAction.UNDO, ToolbarAction.TWO_FINGER_SCROLL),
            actions.filterIndexed { index, _ -> gaps[index] },
        )
    }

    @Test
    fun groupsFollowTheConfiguredOrderInsteadOfReorderingIt() {
        val actions = listOf(
            ToolbarAction.UNDO,
            ToolbarAction.PEN,
            ToolbarAction.ERASER,
            ToolbarAction.ADD_PAGE,
            ToolbarAction.REDO,
        )

        assertEquals(listOf(false, true, false, true, true), toolbarGroupGapsBefore(actions))
        assertEquals(emptyList<Boolean>(), toolbarGroupGapsBefore(emptyList()))
    }

    @Test
    fun everyActionBelongsToTheExpectedGroup() {
        ToolbarAction.entries.forEach { action ->
            val expected = when {
                action.toolType() != null -> ToolbarActionGroup.TOOLS
                action == ToolbarAction.UNDO || action == ToolbarAction.REDO -> ToolbarActionGroup.HISTORY
                else -> ToolbarActionGroup.OTHER
            }
            assertEquals(action.name, expected, action.group)
        }
    }

    @Test
    fun groupGapScalesWithTheToolbar() {
        assertEquals(6.8f, resolveToolbarMetrics(ToolbarLayoutConfig()).groupGap.value, 0.01f)
        assertEquals(9.6f, resolveToolbarMetrics(ToolbarLayoutConfig(toolbarScale = 1.2f)).groupGap.value, 0.01f)
    }

    @Test
    fun defaultMetricsKeepCompactSlotsWhileUsingFullNominalGlyphs() {
        val metrics = resolveToolbarMetrics(ToolbarLayoutConfig())
        assertEquals(40.8f, metrics.actionSlotSize.value, 0.01f)
        assertEquals(34f, metrics.actionVisualSize.value, 0.01f)
        assertEquals(24f, metrics.nominalIconSize.value, 0.01f)
        assertEquals(40.8f, metrics.quickColorHitSize.value, 0.01f)
        assertEquals(40.8f, metrics.dockedRegionThickness.value, 0.01f)
    }

    @Test
    fun iconScaleOnlyChangesGlyphMetricsAndToolbarScaleChangesSlots() {
        val compact = resolveToolbarMetrics(ToolbarLayoutConfig(toolbarScale = 0.85f, iconScale = 0.8f))
        val largeIcon = resolveToolbarMetrics(ToolbarLayoutConfig(toolbarScale = 0.85f, iconScale = 1.25f))
        val largeToolbar = resolveToolbarMetrics(ToolbarLayoutConfig(toolbarScale = 1.2f, iconScale = 1.25f))

        assertEquals(compact.actionSlotSize, largeIcon.actionSlotSize)
        assertEquals(compact.dockedRegionThickness, largeIcon.dockedRegionThickness)
        assertTrue(largeIcon.nominalIconSize > compact.nominalIconSize)
        assertTrue(largeToolbar.actionSlotSize > compact.actionSlotSize)
        assertTrue(largeToolbar.glyphSize() <= largeToolbar.actionVisualSize - 4.dp)
    }
}
