package com.lavacrafter.notes.canvas.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.canvas.tools.CanvasBrushState
import com.lavacrafter.notes.data.QuickColorSettingsSnapshot
import com.lavacrafter.notes.data.QuickColorFamily
import com.lavacrafter.notes.data.ToolbarDockPolicy
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.shape.ShapeToolMode
import com.lavacrafter.notes.ui.toolbar.ToolbarAction
import com.lavacrafter.notes.ui.toolbar.ToolbarDockEdge
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig
import com.lavacrafter.notes.ui.toolbar.ToolbarOrientation
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CanvasToolbarLayerComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun firstTapOnUnselectedBrushSelectsWithoutOpeningSettings() {
        lateinit var brushState: CanvasBrushState
        var selectedTool by mutableStateOf(ToolType.PEN)
        var lastWritingTool by mutableStateOf(ToolType.PEN)
        var activeMenuTool by mutableStateOf<ToolType?>(null)

        composeRule.setContent {
            brushState = remember { CanvasBrushState() }
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    CanvasToolbarLayer(
                        toolbarConfig = ToolbarLayoutConfig(
                            visibleActions = listOf(ToolbarAction.PEN, ToolbarAction.HIGHLIGHTER),
                        ),
                        toolbarDockPolicy = ToolbarDockPolicy.DISABLED,
                        onToolbarConfigChanged = {},
                        onToolbarBoundsChanged = {},
                        selectedToolType = selectedTool,
                        lastWritingToolType = lastWritingTool,
                        activeMenuTool = activeMenuTool,
                        onActiveMenuToolChange = { tool ->
                            activeMenuTool = tool?.takeIf { it == selectedTool }
                        },
                        onSelectedToolTypeChange = { tool ->
                            if (selectedTool != tool) {
                                activeMenuTool = null
                                selectedTool = tool
                                if (tool == ToolType.PEN || tool == ToolType.HIGHLIGHTER) {
                                    lastWritingTool = tool
                                }
                            }
                        },
                        onShapesModeEnabled = {},
                        selectedPenPresetId = brushState.selectedPenPresetId,
                        onSelectedPenPresetIdChange = { brushState.selectedPenPresetId = it },
                        selectedHighlighterPresetId = brushState.selectedHighlighterPresetId,
                        onSelectedHighlighterPresetIdChange = { brushState.selectedHighlighterPresetId = it },
                        penPresets = brushState.penPresets,
                        highlighterPresets = brushState.highlighterPresets,
                        quickColorSettings = QuickColorSettingsSnapshot(),
                        onQuickColorSelect = { _, _ -> },
                        onQuickColorUpdate = { _, _, _ -> },
                        eraserSize = brushState.eraserSize,
                        onEraserSizeChange = { brushState.eraserSize = it },
                        pdfImportInFlight = false,
                        onOpenPdfImport = {},
                        onNavigateToMathPage = {},
                        onOpenMathEditor = {},
                        selectedShapeMode = ShapeToolMode.AUTO,
                        regularShapeEnabled = false,
                        onSelectedShapeModeChange = {},
                        onRegularShapeEnabledChange = {},
                        onFlushPendingShapeStrokesForModeChange = {},
                        onUndo = {},
                        onRedo = {},
                        onAddPage = {},
                    )
                }
            }
        }

        val highlighter = composeRule.onNodeWithTag(AutomationTags.canvasActionHighlighter)
        val bounds = highlighter.getUnclippedBoundsInRoot()
        assertEquals(36f, bounds.right.value - bounds.left.value, 0.5f)
        assertEquals(36f, bounds.bottom.value - bounds.top.value, 0.5f)

        highlighter.performTouchInput {
            down(center)
            up()
        }

        composeRule.runOnIdle {
            assertEquals(ToolType.HIGHLIGHTER, selectedTool)
            assertEquals(null, activeMenuTool)
        }
        composeRule.onNodeWithTag(AutomationTags.canvasActionPen).assertIsNotSelected()
        highlighter.assertIsSelected()
        composeRule.onAllNodesWithText(
            composeRule.activity.getString(R.string.canvas_highlighter_settings),
        ).assertCountEquals(0)
    }

    @Test
    fun secondTapOnSelectedBrushOpensSettings() {
        val harness = setToolbarContent(
            visibleActions = listOf(ToolbarAction.PEN, ToolbarAction.HIGHLIGHTER),
        )
        val highlighter = composeRule.onNodeWithTag(AutomationTags.canvasActionHighlighter)

        highlighter.performTouchInput {
            down(center)
            up()
        }
        composeRule.onAllNodesWithText(
            composeRule.activity.getString(R.string.canvas_highlighter_settings),
        ).assertCountEquals(0)

        highlighter.performClick()

        composeRule.runOnIdle {
            assertEquals(ToolType.HIGHLIGHTER, harness.selectedTool.value)
            assertEquals(ToolType.HIGHLIGHTER, harness.activeMenuTool.value)
        }
        composeRule.onNodeWithText(
            composeRule.activity.getString(R.string.canvas_highlighter_settings),
        ).assertIsDisplayed()
    }

    @Test
    fun switchingToolClosesPreviouslyOpenSettings() {
        val harness = setToolbarContent(
            visibleActions = listOf(ToolbarAction.PEN, ToolbarAction.HIGHLIGHTER),
        )

        composeRule.onNodeWithTag(AutomationTags.canvasActionPen).performClick()
        composeRule.onNodeWithTag(AutomationTags.canvasActionHighlighter).performClick()

        composeRule.runOnIdle {
            assertEquals(ToolType.HIGHLIGHTER, harness.selectedTool.value)
            assertEquals(null, harness.activeMenuTool.value)
        }
        composeRule.onAllNodesWithText(
            composeRule.activity.getString(R.string.canvas_highlighter_settings),
        ).assertCountEquals(0)
    }

    @Test
    fun eraserUsesSameTwoTapContract() {
        val harness = setToolbarContent(
            visibleActions = listOf(ToolbarAction.PEN, ToolbarAction.ERASER),
        )
        val eraser = composeRule.onNodeWithTag(AutomationTags.canvasActionEraser)
        val settings = composeRule.activity.getString(R.string.canvas_eraser_settings)

        eraser.performClick()
        composeRule.runOnIdle {
            assertEquals(ToolType.ERASER, harness.selectedTool.value)
            assertEquals(null, harness.activeMenuTool.value)
        }
        composeRule.onAllNodesWithText(settings).assertCountEquals(0)

        eraser.performClick()

        composeRule.runOnIdle {
            assertEquals(ToolType.ERASER, harness.selectedTool.value)
            assertEquals(ToolType.ERASER, harness.activeMenuTool.value)
        }
        composeRule.onNodeWithText(settings).assertIsDisplayed()
    }

    @Test
    fun shapesUsesSameTwoTapContract() {
        var shapesModeEnabledCalls = 0
        val harness = setToolbarContent(
            visibleActions = listOf(ToolbarAction.PEN, ToolbarAction.SHAPES),
            onShapesModeEnabled = { shapesModeEnabledCalls += 1 },
        )
        val shapes = composeRule.onNodeWithTag(AutomationTags.canvasActionShapes)
        val settings = composeRule.activity.getString(R.string.shape_settings_title)

        shapes.performClick()
        composeRule.runOnIdle {
            assertEquals(ToolType.SHAPES, harness.selectedTool.value)
            assertEquals(null, harness.activeMenuTool.value)
            assertEquals(1, shapesModeEnabledCalls)
        }
        composeRule.onAllNodesWithText(settings).assertCountEquals(0)

        shapes.performClick()

        composeRule.runOnIdle {
            assertEquals(ToolType.SHAPES, harness.selectedTool.value)
            assertEquals(ToolType.SHAPES, harness.activeMenuTool.value)
            assertEquals(1, shapesModeEnabledCalls)
        }
        composeRule.onNodeWithText(settings).assertIsDisplayed()
    }

    @Test
    fun quickColorFirstTapAssignsBrushAndSecondTapOpensEditor() {
        val harness = setToolbarContent(visibleActions = listOf(ToolbarAction.PEN, ToolbarAction.HIGHLIGHTER))
        val quickColor = composeRule.onNodeWithContentDescription("Quick color 2")

        quickColor.performClick()
        composeRule.runOnIdle {
            assertEquals(QuickColorSettingsSnapshot.DefaultPenColors[1], harness.brushState.selectedPenPreset().color.toArgb())
            assertEquals(1, harness.quickColors.value.lastPenIndex)
            assertEquals(null, harness.activeMenuTool.value)
        }

        quickColor.performClick()
        composeRule.onAllNodesWithText("Quick color 2").assertCountEquals(1)
    }

    @Test
    fun penBrushColorNavigationOpensOneEditor() {
        setToolbarContent(visibleActions = listOf(ToolbarAction.PEN, ToolbarAction.HIGHLIGHTER))

        composeRule.onNodeWithTag(AutomationTags.canvasActionPen).performClick()
        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.canvas_edit_color, "#000000"),
        ).performClick()

        composeRule.onAllNodesWithText(
            composeRule.activity.getString(R.string.canvas_current_brush),
        ).assertCountEquals(1)
    }

    @Test
    fun reorderedToolbarKeepsHighlighterQuickColorEditorSingle() {
        val harness = setToolbarContent(
            visibleActions = listOf(ToolbarAction.HIGHLIGHTER, ToolbarAction.PEN),
            initialSelectedTool = ToolType.HIGHLIGHTER,
        )
        val quickColor = composeRule.onNodeWithContentDescription("Quick color 2")

        quickColor.performClick()
        composeRule.runOnIdle {
            assertEquals(QuickColorSettingsSnapshot.DefaultHighlighterColors[1], harness.brushState.selectedHighlighterPreset().color.toArgb())
            assertEquals(1, harness.quickColors.value.lastHighlighterIndex)
        }

        quickColor.performClick()
        composeRule.onAllNodesWithText("Quick color 2").assertCountEquals(1)
    }

    @Test
    fun quickColorFromEraserSelectsTheLastWritingBrush() {
        val harness = setToolbarContent(
            visibleActions = listOf(ToolbarAction.PEN, ToolbarAction.HIGHLIGHTER, ToolbarAction.ERASER),
        )

        composeRule.onNodeWithTag(AutomationTags.canvasActionHighlighter).performClick()
        composeRule.onNodeWithTag(AutomationTags.canvasActionEraser).performClick()
        composeRule.onNodeWithContentDescription("Quick color 2").performClick()

        composeRule.runOnIdle {
            assertEquals(ToolType.HIGHLIGHTER, harness.selectedTool.value)
            assertEquals(ToolType.HIGHLIGHTER, harness.lastWritingTool.value)
            assertEquals(
                QuickColorSettingsSnapshot.DefaultHighlighterColors[1],
                harness.brushState.selectedHighlighterPreset().color.toArgb(),
            )
            assertEquals(1, harness.quickColors.value.lastHighlighterIndex)
            assertEquals(null, harness.activeMenuTool.value)
        }
        composeRule.onAllNodesWithText("Quick color 2").assertCountEquals(0)
    }

    @Test
    fun selectedQuickColorFromEraserSelectsPenInsteadOfOpeningEditor() {
        val harness = setToolbarContent(
            visibleActions = listOf(ToolbarAction.PEN, ToolbarAction.ERASER),
        )

        composeRule.onNodeWithContentDescription("Quick color 2").performClick()
        composeRule.onNodeWithTag(AutomationTags.canvasActionEraser).performClick()
        composeRule.onNodeWithContentDescription("Quick color 2").performClick()

        composeRule.runOnIdle {
            assertEquals(ToolType.PEN, harness.selectedTool.value)
            assertEquals(ToolType.PEN, harness.lastWritingTool.value)
            assertEquals(1, harness.quickColors.value.lastPenIndex)
            assertEquals(null, harness.activeMenuTool.value)
        }
        composeRule.onAllNodesWithText("Quick color 2").assertCountEquals(0)
    }

    @Test
    fun dockedQuickColorsUseTheEdgeResolvedOrientationAndStayWithinTheDockWidth() {
        setToolbarContent(
            toolbarConfig = ToolbarLayoutConfig(
                orientation = ToolbarOrientation.HORIZONTAL,
                visibleActions = listOf(ToolbarAction.PEN),
                dockEdge = ToolbarDockEdge.LEFT,
            ),
            toolbarDockPolicy = ToolbarDockPolicy.AUTO_EDGE,
        )

        val bounds = composeRule.onNodeWithTag(AutomationTags.canvasToolbar).getUnclippedBoundsInRoot()
        assertEquals(44f, bounds.right.value - bounds.left.value, 0.5f)
        assertEquals(
            ToolbarOrientation.VERTICAL.name,
            composeRule.onNodeWithTag(AutomationTags.canvasToolbar)
                .fetchSemanticsNode().config[com.lavacrafter.notes.ui.toolbar.ToolbarOrientationSemanticsKey],
        )
    }

    @Test
    fun brushIndicatorsKeepFixedGeometryAndReflectQuickColorSelection() {
        setToolbarContent(visibleActions = listOf(ToolbarAction.PEN, ToolbarAction.HIGHLIGHTER))

        assertIndicatorBounds(AutomationTags.canvasActionPenIndicator)
        assertIndicatorBounds(AutomationTags.canvasActionHighlighterIndicator)

        composeRule.onNodeWithContentDescription("Quick color 2").performClick()
        composeRule.waitForIdle()

        val image = composeRule.onNodeWithTag(
            AutomationTags.canvasActionPenIndicator,
            useUnmergedTree = true,
        ).captureToImage()
        assertEquals(
            QuickColorSettingsSnapshot.DefaultPenColors[1],
            image.toPixelMap()[image.width / 2, image.height / 2].toArgb(),
        )
    }

    private fun assertIndicatorBounds(tag: String) {
        val bounds = composeRule.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(22f, bounds.right.value - bounds.left.value, 0.5f)
        assertEquals(3f, bounds.bottom.value - bounds.top.value, 0.5f)
    }

    private data class ToolbarHarness(
        val selectedTool: MutableState<ToolType>,
        val lastWritingTool: MutableState<ToolType>,
        val activeMenuTool: MutableState<ToolType?>,
        val brushState: CanvasBrushState,
        val quickColors: MutableState<QuickColorSettingsSnapshot>,
    )

    private fun setToolbarContent(
        visibleActions: List<ToolbarAction> = ToolbarLayoutConfig.defaultActions,
        initialSelectedTool: ToolType = ToolType.PEN,
        onShapesModeEnabled: () -> Unit = {},
        toolbarConfig: ToolbarLayoutConfig = ToolbarLayoutConfig(visibleActions = visibleActions),
        toolbarDockPolicy: ToolbarDockPolicy = ToolbarDockPolicy.DISABLED,
    ): ToolbarHarness {
        val selectedTool = mutableStateOf(initialSelectedTool)
        val lastWritingTool = mutableStateOf(
            initialSelectedTool.takeIf { it == ToolType.PEN || it == ToolType.HIGHLIGHTER } ?: ToolType.PEN,
        )
        val activeMenuTool = mutableStateOf<ToolType?>(null)
        val brushState = CanvasBrushState()
        val quickColors = mutableStateOf(QuickColorSettingsSnapshot())
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    CanvasToolbarLayer(
                        toolbarConfig = toolbarConfig,
                        toolbarDockPolicy = toolbarDockPolicy,
                        onToolbarConfigChanged = {},
                        onToolbarBoundsChanged = {},
                        selectedToolType = selectedTool.value,
                        lastWritingToolType = lastWritingTool.value,
                        activeMenuTool = activeMenuTool.value,
                        onActiveMenuToolChange = { tool ->
                            activeMenuTool.value = tool?.takeIf { it == selectedTool.value }
                        },
                        onSelectedToolTypeChange = { tool ->
                            if (selectedTool.value != tool) {
                                activeMenuTool.value = null
                                selectedTool.value = tool
                                if (tool == ToolType.PEN || tool == ToolType.HIGHLIGHTER) {
                                    lastWritingTool.value = tool
                                }
                            }
                        },
                        onShapesModeEnabled = onShapesModeEnabled,
                        selectedPenPresetId = brushState.selectedPenPresetId,
                        onSelectedPenPresetIdChange = { brushState.selectedPenPresetId = it },
                        selectedHighlighterPresetId = brushState.selectedHighlighterPresetId,
                        onSelectedHighlighterPresetIdChange = { brushState.selectedHighlighterPresetId = it },
                        penPresets = brushState.penPresets,
                        highlighterPresets = brushState.highlighterPresets,
                        quickColorSettings = quickColors.value,
                        onQuickColorSelect = { family, index ->
                            quickColors.value = when (family) {
                                QuickColorFamily.PEN -> quickColors.value.copy(lastPenIndex = index)
                                QuickColorFamily.HIGHLIGHTER -> quickColors.value.copy(lastHighlighterIndex = index)
                            }
                        },
                        onQuickColorUpdate = { family, index, color ->
                            val colors = quickColors.value.colors(family).toMutableList().apply { this[index] = color }
                            quickColors.value = when (family) {
                                QuickColorFamily.PEN -> quickColors.value.copy(penColors = colors, lastPenIndex = index)
                                QuickColorFamily.HIGHLIGHTER -> quickColors.value.copy(highlighterColors = colors, lastHighlighterIndex = index)
                            }
                        },
                        eraserSize = brushState.eraserSize,
                        onEraserSizeChange = { brushState.eraserSize = it },
                        pdfImportInFlight = false,
                        onOpenPdfImport = {},
                        onNavigateToMathPage = {},
                        onOpenMathEditor = {},
                        selectedShapeMode = ShapeToolMode.AUTO,
                        regularShapeEnabled = false,
                        onSelectedShapeModeChange = {},
                        onRegularShapeEnabledChange = {},
                        onFlushPendingShapeStrokesForModeChange = {},
                        onUndo = {},
                        onRedo = {},
                        onAddPage = {},
                    )
                }
            }
        }
        return ToolbarHarness(selectedTool, lastWritingTool, activeMenuTool, brushState, quickColors)
    }
}
