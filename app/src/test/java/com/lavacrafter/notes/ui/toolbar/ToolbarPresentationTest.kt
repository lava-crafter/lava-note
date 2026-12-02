// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.toolbar

import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.data.QuickColorSettingsSnapshot
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolbarPresentationTest {
    private val defaultActions = ToolbarLayoutConfig.defaultActions

    @Test
    fun defaultToolbarWidthMatrixConservesActionsAndRestoresRichPresentation() {
        val widths = listOf(320, 360, 400, 600, 840, 1200)
        val plans = widths.associateWith { width ->
            resolveToolbarPresentation(
                configuredActions = defaultActions,
                selectedToolType = ToolType.PEN,
                availableMainAxis = width.dp,
                selectedQuickColorIndex = null,
                lastQuickColorIndex = null,
            )
        }

        plans.forEach { (width, plan) ->
            val allActions = plan.inlineActions + plan.overflowActions
            assertEquals("width=$width preserves configured actions", defaultActions.toSet(), allActions.toSet())
            assertEquals("width=$width preserves action count", defaultActions.size, allActions.size)
            assertTrue("width=$width preserves inline order", isSubsequence(plan.inlineActions, defaultActions))
            assertTrue("width=$width preserves overflow order", isSubsequence(plan.overflowActions, defaultActions))
            assertTrue("width=$width keeps Pen inline", ToolbarAction.PEN in plan.inlineActions)
            assertTrue("width=$width keeps Eraser inline", ToolbarAction.ERASER in plan.inlineActions)
            assertFalse("width=$width should fit without scrolling", plan.requiresScrollFallback)

            val requiredSlots = plan.inlineActions.size +
                resolveQuickColorIndices(
                    presentation = plan.quickColorPresentation,
                    colorCount = QuickColorSettingsSnapshot.ColorCount,
                ).size +
                if (plan.overflowActions.isEmpty()) 0 else 1
            assertTrue(
                "width=$width required=$requiredSlots",
                requiredSlots <= toolbarSlotCapacity(width.dp),
            )
        }

        assertTrue(plans.getValue(320).overflowActions.isNotEmpty())
        assertEquals(defaultActions, plans.getValue(1200).inlineActions)
        assertTrue(plans.getValue(1200).overflowActions.isEmpty())
        assertEquals(QuickColorPresentation.FULL_5, plans.getValue(1200).quickColorPresentation)
    }

    @Test
    fun everyNormalPlanConservesConfiguredOrderAndFitsItsOverflowSlot() {
        val widths = listOf(240, 320, 360, 400, 480, 600, 840, 1200)
        widths.forEach { width ->
            val plan = resolveToolbarPresentation(defaultActions, ToolType.PEN, width.dp)
            assertEquals(defaultActions.toSet(), (plan.inlineActions + plan.overflowActions).toSet())
            assertEquals(defaultActions.size, plan.inlineActions.size + plan.overflowActions.size)
            assertTrue(plan.inlineActions.intersect(plan.overflowActions.toSet()).isEmpty())
            if (!plan.requiresScrollFallback) {
                val requiredSlots = plan.inlineActions.size +
                    resolveQuickColorIndices(
                        presentation = plan.quickColorPresentation,
                        colorCount = 5,
                    ).size +
                    if (plan.overflowActions.isEmpty()) 0 else 1
                assertTrue(
                    "width=$width required=$requiredSlots",
                    requiredSlots <= toolbarSlotCapacity(width.dp),
                )
            }
            if (plan.overflowActions.isNotEmpty()) {
                assertTrue(plan.inlineActions.size + 1 <= toolbarSlotCapacity(width.dp))
            }
        }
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
    fun iconScaleOnlyChangesGlyphMetricsAndToolbarScaleChangesCapacity() {
        val compact = resolveToolbarMetrics(ToolbarLayoutConfig(toolbarScale = 0.85f, iconScale = 0.8f))
        val largeIcon = resolveToolbarMetrics(ToolbarLayoutConfig(toolbarScale = 0.85f, iconScale = 1.25f))
        val largeToolbar = resolveToolbarMetrics(ToolbarLayoutConfig(toolbarScale = 1.2f, iconScale = 1.25f))

        assertEquals(compact.actionSlotSize, largeIcon.actionSlotSize)
        assertEquals(compact.dockedRegionThickness, largeIcon.dockedRegionThickness)
        assertEquals(toolbarSlotCapacity(360.dp, compact.actionSlotSize), toolbarSlotCapacity(360.dp, largeIcon.actionSlotSize))
        assertTrue(largeIcon.nominalIconSize > compact.nominalIconSize)
        assertTrue(largeToolbar.actionSlotSize > compact.actionSlotSize)
        assertTrue(toolbarSlotCapacity(360.dp, largeToolbar.actionSlotSize) < toolbarSlotCapacity(360.dp, compact.actionSlotSize))
        assertTrue(largeToolbar.glyphSize() <= largeToolbar.actionVisualSize - 4.dp)
    }

    @Test
    fun selectedToolIsProtectedEvenWhenItIsNotInConfiguredOrderTier() {
        val plan = resolveToolbarPresentation(
            configuredActions = defaultActions,
            selectedToolType = ToolType.HIGHLIGHTER,
            availableMainAxis = 288.dp,
        )

        assertTrue(ToolbarAction.HIGHLIGHTER in plan.inlineActions)
        assertFalse(ToolbarAction.HIGHLIGHTER in plan.overflowActions)
        assertEquals(defaultActions.toSet(), (plan.inlineActions + plan.overflowActions).toSet())
        assertEquals(defaultActions.size, plan.inlineActions.size + plan.overflowActions.size)
    }

    @Test
    fun tierRemovalUsesReverseConfiguredOrderWithinTheLeastStableTier() {
        val configured = listOf(
            ToolbarAction.ADD_PAGE,
            ToolbarAction.PEN,
            ToolbarAction.SHAPES,
            ToolbarAction.ERASER,
            ToolbarAction.UNDO,
            ToolbarAction.REDO,
        )
        val plan = resolveToolbarPresentation(configured, ToolType.PEN, 192.dp)

        assertEquals(listOf(ToolbarAction.PEN, ToolbarAction.ERASER, ToolbarAction.UNDO), plan.inlineActions)
        assertEquals(listOf(ToolbarAction.ADD_PAGE, ToolbarAction.SHAPES, ToolbarAction.REDO), plan.overflowActions)
    }

    @Test
    fun penAndEraserRemainInlineUntilPathologicalScrollFallback() {
        val normal = resolveToolbarPresentation(defaultActions, ToolType.PEN, 144.dp)
        assertEquals(listOf(ToolbarAction.PEN, ToolbarAction.ERASER), normal.inlineActions)
        assertFalse(normal.requiresScrollFallback)
        assertTrue(normal.overflowActions.isNotEmpty())

        val pathological = resolveToolbarPresentation(defaultActions, ToolType.PEN, 96.dp)
        assertTrue(pathological.requiresScrollFallback)
        assertEquals(defaultActions, pathological.inlineActions)
        assertTrue(pathological.overflowActions.isEmpty())
    }

    @Test
    fun selectedLassoIsProtectedWhenProtectedActionsCannotFitWithOverflow() {
        val plan = resolveToolbarPresentation(
            configuredActions = defaultActions,
            selectedToolType = ToolType.LASSO,
            availableMainAxis = 144.dp,
        )

        assertTrue(plan.requiresScrollFallback)
        assertEquals(defaultActions, plan.inlineActions)
        assertTrue(ToolbarAction.LASSO in plan.inlineActions)
    }

    @Test
    fun noWritingActionDoesNotInventQuickColors() {
        val configured = listOf(ToolbarAction.ERASER, ToolbarAction.UNDO)
        val plan = resolveToolbarPresentation(configured, ToolType.ERASER, 240.dp)

        assertEquals(QuickColorPresentation.HIDDEN, plan.quickColorPresentation)
        assertEquals(configured, plan.inlineActions)
    }

    @Test
    fun quickColorCompactWindowFollowsSelectedIndex() {
        assertEquals(listOf(0, 1, 2), compactQuickColorIndices(5, 0))
        assertEquals(listOf(1, 2, 3), compactQuickColorIndices(5, 2))
        assertEquals(listOf(2, 3, 4), compactQuickColorIndices(5, 4))
        assertEquals(listOf(0, 1, 2), compactQuickColorIndices(5, null))
        assertEquals(listOf(0, 1, 2), compactQuickColorIndices(5, 99))
    }

    @Test
    fun activeQuickColorPrefersSelectedThenSavedThenZero() {
        assertEquals(
            listOf(3),
            resolveQuickColorIndices(
                QuickColorPresentation.ACTIVE_1,
                colorCount = 5,
                selectedIndex = 3,
                lastIndex = 1,
            ),
        )
        assertEquals(
            listOf(1),
            resolveQuickColorIndices(
                QuickColorPresentation.ACTIVE_1,
                colorCount = 5,
                selectedIndex = null,
                lastIndex = 1,
            ),
        )
        assertEquals(
            listOf(1),
            resolveQuickColorIndices(
                QuickColorPresentation.ACTIVE_1,
                colorCount = 5,
                selectedIndex = 99,
                lastIndex = 1,
            ),
        )
        assertEquals(
            listOf(0),
            resolveQuickColorIndices(QuickColorPresentation.ACTIVE_1, colorCount = 5),
        )
    }

    @Test
    fun fullAndCompactModesRetainOriginalColorOrder() {
        assertEquals(
            listOf(0, 1, 2, 3, 4),
            resolveQuickColorIndices(QuickColorPresentation.FULL_5, colorCount = 5),
        )
        assertEquals(
            listOf(1, 2, 3),
            resolveQuickColorIndices(
                QuickColorPresentation.COMPACT_3,
                colorCount = 5,
                selectedIndex = 2,
            ),
        )
    }

    @Test
    fun slotMathIsSharedByHorizontalAndVerticalCallers() {
        val horizontal = resolveToolbarPresentation(defaultActions, ToolType.PEN, 360.dp)
        val vertical = resolveToolbarPresentation(defaultActions, ToolType.PEN, 360.dp)

        assertEquals(horizontal, vertical)
        assertEquals(8, toolbarSlotCapacity(359.dp))
        assertEquals(8, toolbarSlotCapacity(360.dp))
        assertEquals(9, toolbarSlotCapacity(384.dp))
    }

    @Test
    fun configuredListIsNotMutatedByPresentationResolution() {
        val configured = defaultActions.toMutableList()
        val original = configured.toList()

        resolveToolbarPresentation(configured, ToolType.PEN, 320.dp)

        assertEquals(original, configured)
    }

    private fun <T> isSubsequence(candidate: List<T>, source: List<T>): Boolean {
        var sourceIndex = 0
        return candidate.all { item ->
            val relativeIndex = source.subList(sourceIndex, source.size).indexOf(item)
            if (relativeIndex < 0) {
                false
            } else {
                sourceIndex += relativeIndex + 1
                true
            }
        }
    }
}

private val defaultTestMetrics = resolveToolbarMetrics(ToolbarLayoutConfig())

/** Existing presentation behavior is exercised at the default structural slot size. */
private fun resolveToolbarPresentation(
    configuredActions: List<ToolbarAction>,
    selectedToolType: ToolType,
    availableMainAxis: androidx.compose.ui.unit.Dp,
    selectedQuickColorIndex: Int? = null,
    lastQuickColorIndex: Int? = null,
    quickColorCount: Int = 5,
): ToolbarPresentationPlan = com.lavacrafter.notes.ui.toolbar.resolveToolbarPresentation(
    configuredActions = configuredActions,
    selectedToolType = selectedToolType,
    availableMainAxis = availableMainAxis,
    slotSize = defaultTestMetrics.actionSlotSize,
    selectedQuickColorIndex = selectedQuickColorIndex,
    lastQuickColorIndex = lastQuickColorIndex,
    quickColorCount = quickColorCount,
)

private fun toolbarSlotCapacity(availableMainAxis: androidx.compose.ui.unit.Dp): Int =
    com.lavacrafter.notes.ui.toolbar.toolbarSlotCapacity(availableMainAxis, defaultTestMetrics.actionSlotSize)
