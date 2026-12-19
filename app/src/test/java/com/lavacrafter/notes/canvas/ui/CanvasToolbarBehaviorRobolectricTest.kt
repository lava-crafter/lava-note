// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.canvas.CanvasToolState
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.tools.BrushPresetId
import com.lavacrafter.notes.canvas.tools.CanvasBrushState
import com.lavacrafter.notes.data.QuickColorSettingsSnapshot
import com.lavacrafter.notes.data.ToolbarDockPolicy
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.shape.ShapeToolMode
import com.lavacrafter.notes.ui.toolbar.ToolbarAction
import com.lavacrafter.notes.ui.design.component.LavaPanelSide
import com.lavacrafter.notes.ui.toolbar.ToolbarDockEdge
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig
import com.lavacrafter.notes.ui.toolbar.ToolbarOrientation
import com.lavacrafter.notes.ui.toolbar.resolveToolbarMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Undo state, leaving lasso, and how the tool panels close. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1000dp-h800dp")
class CanvasToolbarBehaviorRobolectricTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val actionsWithHistory = listOf(
        ToolbarAction.PEN,
        ToolbarAction.HIGHLIGHTER,
        ToolbarAction.ERASER,
        ToolbarAction.SHAPES,
        ToolbarAction.LASSO,
        ToolbarAction.UNDO,
        ToolbarAction.REDO,
    )

    @Test
    fun undoAndRedoAreEnabledOnlyWhenThereIsAStep() {
        val harness = setToolbar()

        composeRule.onNodeWithTag(AutomationTags.canvasActionUndo).assertIsNotEnabled()
        composeRule.onNodeWithTag(AutomationTags.canvasActionRedo).assertIsNotEnabled()

        harness.canUndo.value = true
        composeRule.onNodeWithTag(AutomationTags.canvasActionUndo).assertIsEnabled()
        composeRule.onNodeWithTag(AutomationTags.canvasActionRedo).assertIsNotEnabled()

        harness.canRedo.value = true
        composeRule.onNodeWithTag(AutomationTags.canvasActionRedo).assertIsEnabled()

        harness.historyEditingEnabled.value = false
        composeRule.onNodeWithTag(AutomationTags.canvasActionUndo).assertIsNotEnabled()
        composeRule.onNodeWithTag(AutomationTags.canvasActionRedo).assertIsNotEnabled()
    }

    @Test
    fun aNarrowToolbarKeepsUndoAndRedoOnTheBarWithTheSameState() {
        val harness = setToolbar(
            visibleActions = ToolbarLayoutConfig.defaultActions,
            toolbarWidth = 192.dp,
        )
        harness.canUndo.value = true

        composeRule.onAllNodesWithContentDescription(
            composeRule.activity.getString(R.string.canvas_more_options),
        ).assertCountEquals(0)
        composeRule.onNodeWithTag(AutomationTags.canvasActionUndo).performScrollTo().assertIsEnabled()
        composeRule.onNodeWithTag(AutomationTags.canvasActionRedo).performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun tappingAQuickColorDoesNotMoveTheBarUnderTheFinger() {
        val harness = setToolbar(
            visibleActions = ToolbarLayoutConfig.defaultActions,
            toolbarWidth = 192.dp,
            initialTool = ToolType.ERASER,
        )
        val color = composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.canvas_quick_color_number, 5),
        )
        composeRule.onNodeWithTag(AutomationTags.canvasActionEraser).performScrollTo()
        val before = color.getUnclippedBoundsInRoot()

        color.performClick()

        composeRule.runOnIdle { assertEquals(ToolType.PEN, harness.state.selectedToolType) }
        assertEquals(before, color.getUnclippedBoundsInRoot())
    }

    @Test
    fun aQuickColorCountsAsAnEditOfTheSelectedHighlighter() {
        val harness = setToolbar(visibleActions = ToolbarLayoutConfig.defaultActions, initialTool = ToolType.HIGHLIGHTER)

        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.canvas_quick_color_number, 2),
        ).performClick()

        // A new highlighter copies the one edited last.
        composeRule.runOnIdle {
            assertEquals(listOf(harness.brushState.selectedHighlighterPresetId), harness.editedPresets)
        }
    }

    @Test
    fun aToolSelectedOutOfViewIsShownClearOfTheFade() {
        val harness = setToolbar(visibleActions = ToolbarLayoutConfig.defaultActions, toolbarWidth = 192.dp)
        val fade = resolveToolbarMetrics(ToolbarLayoutConfig()).actionSlotSize / 2
        fun assertClear(tag: String) {
            val bar = composeRule.onNodeWithTag(AutomationTags.canvasToolbar).getUnclippedBoundsInRoot()
            val tool = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertTrue("$tag $tool in $bar", tool.left >= bar.left + fade - 1.dp && tool.right <= bar.right - fade + 1.dp)
        }

        harness.state.selectedToolType = ToolType.SHAPES
        composeRule.waitForIdle()
        assertClear(AutomationTags.canvasActionShapes)

        harness.state.selectedToolType = ToolType.HIGHLIGHTER
        composeRule.waitForIdle()
        assertClear(AutomationTags.canvasActionHighlighter)
    }

    @Test
    fun leavingLassoScrollsBackToTheToolItReturnsTo() {
        val harness = setToolbar(visibleActions = ToolbarLayoutConfig.defaultActions, toolbarWidth = 192.dp)
        val lasso = composeRule.onNodeWithTag(AutomationTags.canvasActionLasso)
        lasso.performScrollTo().performClick()
        lasso.performClick()

        composeRule.runOnIdle { assertEquals(ToolType.PEN, harness.state.selectedToolType) }
        composeRule.onNodeWithTag(AutomationTags.canvasActionPen).assertIsDisplayed()
    }

    @Test
    fun leavingLassoReturnsToTheToolItWasEnteredFrom() {
        val harness = setToolbar()

        composeRule.onNodeWithTag(AutomationTags.canvasActionEraser).performClick()
        composeRule.onNodeWithTag(AutomationTags.canvasActionLasso).performClick()
        composeRule.runOnIdle { assertEquals(ToolType.LASSO, harness.state.selectedToolType) }
        composeRule.onNodeWithTag(AutomationTags.canvasActionLasso).performClick()

        composeRule.runOnIdle { assertEquals(ToolType.ERASER, harness.state.selectedToolType) }
    }

    @Test
    fun leavingLassoForShapesTurnsShapesModeOn() {
        val harness = setToolbar()

        composeRule.onNodeWithTag(AutomationTags.canvasActionShapes).performClick()
        composeRule.onNodeWithTag(AutomationTags.canvasActionLasso).performClick()
        composeRule.runOnIdle { harness.shapesModeCalls.value = 0 }
        composeRule.onNodeWithTag(AutomationTags.canvasActionLasso).performClick()

        composeRule.runOnIdle {
            assertEquals(ToolType.SHAPES, harness.state.selectedToolType)
            assertEquals(1, harness.shapesModeCalls.value)
        }
    }

    @Test
    fun leavingLassoWithNoEarlierToolSelectsThePen() {
        val harness = setToolbar(initialTool = ToolType.LASSO)

        composeRule.onNodeWithTag(AutomationTags.canvasActionLasso).performClick()

        composeRule.runOnIdle { assertEquals(ToolType.PEN, harness.state.selectedToolType) }
    }

    @Test
    fun tappingTheToolWhosePanelIsOpenClosesThePanel() {
        val harness = setToolbar()
        val pen = composeRule.onNodeWithTag(AutomationTags.canvasActionPen)

        pen.performClick()
        composeRule.runOnIdle { assertEquals(ToolType.PEN, harness.state.activeMenuTool) }

        pen.performClick()
        composeRule.runOnIdle {
            assertNull(harness.state.activeMenuTool)
            assertEquals(ToolType.PEN, harness.state.selectedToolType)
        }
    }

    @Test
    fun anotherToolbarActionClosesTheOpenPanel() {
        val harness = setToolbar()
        harness.canUndo.value = true

        composeRule.onNodeWithTag(AutomationTags.canvasActionPen).performClick()
        composeRule.runOnIdle { assertEquals(ToolType.PEN, harness.state.activeMenuTool) }
        composeRule.onNodeWithTag(AutomationTags.canvasActionUndo).performClick()

        composeRule.runOnIdle {
            assertNull(harness.state.activeMenuTool)
            assertEquals(1, harness.undoCalls.value)
        }
    }

    @Test
    fun backClosesTheOpenPanelAndGoesNoFurther() {
        val harness = setToolbar()

        composeRule.onNodeWithTag(AutomationTags.canvasActionPen).performClick()
        composeRule.runOnIdle { assertEquals(ToolType.PEN, harness.state.activeMenuTool) }
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }

        composeRule.runOnIdle {
            assertNull(harness.state.activeMenuTool)
            assertEquals(0, harness.outerBackCalls.value)
        }
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.runOnIdle { assertEquals(1, harness.outerBackCalls.value) }
    }

    @Test
    fun touchingThePaperClosesTheOpenPanelWithoutChangingTheTool() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val bindings = CanvasToolbarRouteBindings.from(CanvasToolState(state), CanvasBrushState())
        bindings.selectedToolType = ToolType.HIGHLIGHTER
        bindings.activeMenuTool = ToolType.HIGHLIGHTER

        bindings.dismissPanelsOnPaperTouch()

        assertNull(bindings.activeMenuTool)
        assertEquals(ToolType.HIGHLIGHTER, bindings.selectedToolType)
        assertTrue(bindings.toolPanelClosedByPaperTouch)
    }

    @Test
    fun aPanelClosedByThePaperGoesAtOnceWhileOtherClosesFadeOut() {
        val harness = setToolbar()
        val bindings = CanvasToolbarRouteBindings.from(CanvasToolState(harness.state), CanvasBrushState())
        val pen = composeRule.onNodeWithTag(AutomationTags.canvasActionPen)

        pen.performClick()
        composeRule.onNodeWithTag(AutomationTags.canvasToolPanel).assertExists()
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread {
            bindings.dismissPanelsOnPaperTouch()
            Snapshot.sendApplyNotifications()
        }
        composeRule.mainClock.advanceTimeByFrame()
        // Gone in the first frame: a window fading out would cover the stroke the touch draws.
        composeRule.onAllNodesWithTag(AutomationTags.canvasToolPanel).assertCountEquals(0)

        composeRule.mainClock.autoAdvance = true
        pen.performClick()
        composeRule.runOnIdle { assertTrue(!harness.state.toolPanelClosedByPaperTouch) }
        composeRule.onNodeWithTag(AutomationTags.canvasToolPanel).assertExists()
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread {
            harness.state.activeMenuTool = null
            Snapshot.sendApplyNotifications()
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onAllNodesWithTag(AutomationTags.canvasToolPanel).assertCountEquals(1)
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.onAllNodesWithTag(AutomationTags.canvasToolPanel).assertCountEquals(0)
    }

    @Test
    fun tappingTheSelectedPenOpensItsPageAndBackReturns() {
        val harness = setToolbar()
        val pen2 = "pen-preset-${BrushPresetId.DefaultPen2.value}"
        composeRule.onNodeWithTag(AutomationTags.canvasActionPen).performClick()

        composeRule.onNodeWithTag(pen2).performClick()
        composeRule.runOnIdle { assertEquals(BrushPresetId.DefaultPen2, harness.brushState.selectedPenPresetId) }
        composeRule.onAllNodesWithTag("pen-pressure-${BrushPresetId.DefaultPen2.value}").assertCountEquals(0)

        composeRule.onNodeWithTag(pen2).performClick()
        composeRule.onNodeWithTag("pen-pressure-${BrushPresetId.DefaultPen2.value}").assertExists()
        composeRule.onNodeWithTag("pen-preset-name").assertExists()

        composeRule.onNodeWithTag("panel-page-back").performClick()
        composeRule.onNodeWithTag(pen2).assertExists()
        composeRule.runOnIdle { assertEquals(ToolType.PEN, harness.state.activeMenuTool) }
    }

    @Test
    fun aPaletteInkColorsTheSelectedPenAndTheCustomInkOpensTheColorPage() {
        val harness = setToolbar()
        composeRule.onNodeWithTag(AutomationTags.canvasActionPen).performClick()

        composeRule.onNodeWithTag("ink-palette-color:D32F2F").performClick()
        composeRule.runOnIdle {
            assertEquals(0xFFD32F2F.toInt(), harness.brushState.selectedPenPreset().color.toArgb())
        }

        composeRule.onNodeWithTag("ink-palette-custom").performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.canvas_hex)).assertExists()
        composeRule.onNodeWithTag("panel-page-back").performClick()
        composeRule.onNodeWithTag("ink-palette-custom").assertExists()
    }

    @Test
    fun theThicknessButtonsStepTheSelectedPen() {
        val harness = setToolbar()
        composeRule.onNodeWithTag(AutomationTags.canvasActionPen).performClick()
        val before = composeRule.runOnIdle { harness.brushState.selectedPenPreset().size }

        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.canvas_thicker)).performClick()

        composeRule.runOnIdle { assertTrue(harness.brushState.selectedPenPreset().size > before) }
    }

    @Test
    fun toolPanelsOpenAwayFromTheDockedEdge() {
        val floating = ToolbarLayoutConfig()
        assertEquals(LavaPanelSide.BELOW, toolPanelSide(floating))
        assertEquals(LavaPanelSide.BELOW, toolPanelSide(floating.copy(dockEdge = ToolbarDockEdge.TOP)))
        assertEquals(LavaPanelSide.ABOVE, toolPanelSide(floating.copy(dockEdge = ToolbarDockEdge.BOTTOM)))
        assertEquals(LavaPanelSide.RIGHT, toolPanelSide(floating.copy(dockEdge = ToolbarDockEdge.LEFT)))
        assertEquals(LavaPanelSide.LEFT, toolPanelSide(floating.copy(dockEdge = ToolbarDockEdge.RIGHT)))
        assertEquals(LavaPanelSide.RIGHT, toolPanelSide(floating.copy(orientation = ToolbarOrientation.VERTICAL)))
    }

    private class Harness(
        val state: CanvasUiState,
        val brushState: CanvasBrushState,
        val canUndo: androidx.compose.runtime.MutableState<Boolean>,
        val canRedo: androidx.compose.runtime.MutableState<Boolean>,
        val historyEditingEnabled: androidx.compose.runtime.MutableState<Boolean>,
        val undoCalls: androidx.compose.runtime.MutableState<Int>,
        val shapesModeCalls: androidx.compose.runtime.MutableState<Int>,
        val outerBackCalls: androidx.compose.runtime.MutableState<Int>,
        val editedPresets: MutableList<com.lavacrafter.notes.canvas.tools.BrushPresetId> = mutableListOf(),
    )

    private fun setToolbar(
        visibleActions: List<ToolbarAction> = actionsWithHistory,
        toolbarWidth: Dp = 900.dp,
        initialTool: ToolType = ToolType.PEN,
    ): Harness {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null).apply { selectedToolType = initialTool }
        val brushState = CanvasBrushState()
        val harness = Harness(
            state = state,
            brushState = brushState,
            canUndo = mutableStateOf(false),
            canRedo = mutableStateOf(false),
            historyEditingEnabled = mutableStateOf(true),
            undoCalls = mutableStateOf(0),
            shapesModeCalls = mutableStateOf(0),
            outerBackCalls = mutableStateOf(0),
        )
        composeRule.setContent {
            // Stands for the workspace's own back handling, registered before the toolbar's.
            BackHandler { harness.outerBackCalls.value += 1 }
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.requiredWidth(toolbarWidth).fillMaxHeight()) {
                    CanvasToolbarLayer(
                        toolbarConfig = ToolbarLayoutConfig(visibleActions = visibleActions),
                        toolbarDockPolicy = ToolbarDockPolicy.DISABLED,
                        onToolbarConfigChanged = {},
                        onToolbarBoundsChanged = {},
                        selectedToolType = state.selectedToolType,
                        lastWritingToolType = state.lastWritingToolType,
                        activeMenuTool = state.activeMenuTool,
                        onActiveMenuToolChange = { tool ->
                            val opened = tool?.takeIf { it == state.selectedToolType }
                            if (opened != null) state.toolPanelClosedByPaperTouch = false
                            state.activeMenuTool = opened
                        },
                        toolPanelClosedByPaperTouch = state.toolPanelClosedByPaperTouch,
                        onSelectedToolTypeChange = { tool ->
                            if (state.selectedToolType != tool) {
                                state.activeMenuTool = null
                                state.selectedToolType = tool
                            }
                        },
                        onShapesModeEnabled = { harness.shapesModeCalls.value += 1 },
                        selectedPenPresetId = brushState.selectedPenPresetId,
                        onSelectedPenPresetIdChange = { brushState.selectedPenPresetId = it },
                        selectedHighlighterPresetId = brushState.selectedHighlighterPresetId,
                        onSelectedHighlighterPresetIdChange = { brushState.selectedHighlighterPresetId = it },
                        penPresets = brushState.penPresets,
                        highlighterPresets = brushState.highlighterPresets,
                        onPenPresetEdited = { harness.editedPresets += it },
                        quickColorSettings = QuickColorSettingsSnapshot(),
                        onQuickColorSelect = { _, _ -> },
                        onQuickColorUpdate = { _, _, _ -> },
                        eraserSize = brushState.eraserSize,
                        onEraserSizeChange = { brushState.eraserSize = it },
                        pdfImportInFlight = false,
                        onOpenPdfImport = {},
                        onNavigateToMathPage = {},
                        selectedShapeMode = ShapeToolMode.AUTO,
                        regularShapeEnabled = false,
                        onSelectedShapeModeChange = {},
                        onRegularShapeEnabledChange = {},
                        onFlushPendingShapeStrokesForModeChange = {},
                        onUndo = { harness.undoCalls.value += 1 },
                        onRedo = {},
                        onAddPage = {},
                        historyEditingEnabled = harness.historyEditingEnabled.value,
                        canUndo = harness.canUndo.value,
                        canRedo = harness.canRedo.value,
                        toolBeforeLasso = state.toolBeforeLasso,
                    )
                }
            }
        }
        return harness
    }

}
