package com.lavacrafter.notes.canvas.ui

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.assertTextContains
import com.lavacrafter.notes.data.BrushKind
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import com.lavacrafter.notes.canvas.tools.BrushPresetId
import com.lavacrafter.notes.data.AdvancedPressureSettings
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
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
import com.lavacrafter.notes.ui.toolbar.resolveQuickColorIndices
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class CanvasToolbarLayerComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun wakeTestActivity() {
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).wakeUp()
        composeRule.runOnUiThread {
            composeRule.activity.setShowWhenLocked(true)
            composeRule.activity.setTurnScreenOn(true)
            composeRule.activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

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
                        onAddPenPreset = { brushState.addPenPreset(it) },
                        onPenPresetEdited = brushState::markPenEdited,
                        onDeletePenPreset = { brushState.deletePenPreset(it) },
                        onMovePenPreset = { id, index -> brushState.movePenPreset(id, index) },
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
        assertEquals(defaultMetrics.actionSlotSize.value, bounds.right.value - bounds.left.value, 0.5f)
        assertEquals(defaultMetrics.actionSlotSize.value, bounds.bottom.value - bounds.top.value, 0.5f)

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
    fun quickColorKeepsRadioButtonSemanticsOnFortyEightDpHitTarget() {
        setToolbarContent(visibleActions = listOf(ToolbarAction.PEN))

        val quickColor = composeRule.onNodeWithContentDescription("Quick color 2")
        quickColor.assertHasClickAction()
        assertEquals(Role.RadioButton, quickColor.fetchSemanticsNode().config[SemanticsProperties.Role])

        val bounds = quickColor.getUnclippedBoundsInRoot()
        assertEquals(defaultMetrics.quickColorHitSize.value, bounds.right.value - bounds.left.value, 0.5f)
        assertEquals(defaultMetrics.quickColorHitSize.value, bounds.bottom.value - bounds.top.value, 0.5f)
    }

    @Test
    fun quickColorDotsUseTwentyFourDpNormalAndTwentyEightDpSelectedVisuals() {
        setToolbarContent(visibleActions = listOf(ToolbarAction.PEN))
        // Nested ring border/padding rounds at two physical-pixel boundaries. Permit up to
        // 1.5 pixels while still asserting the resolved Dp contract across densities.
        val nestedRoundingToleranceDp = 1.5f / composeRule.density.density

        var dot = composeRule.onNodeWithTag("canvas-quick-color-dot:0", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        assertEquals(defaultMetrics.quickColorDotSize.value, dot.right.value - dot.left.value, nestedRoundingToleranceDp)
        assertEquals(defaultMetrics.quickColorDotSize.value, dot.bottom.value - dot.top.value, nestedRoundingToleranceDp)

        composeRule.onNodeWithContentDescription("Quick color 1").performClick()
        // Compose idling does not wait for finite animations; advance past the dot-size tween
        // before measuring its selected geometry.
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()

        dot = composeRule.onNodeWithTag("canvas-quick-color-dot:0", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        assertEquals(defaultMetrics.quickColorSelectedDotSize.value, dot.right.value - dot.left.value, nestedRoundingToleranceDp)
        assertEquals(defaultMetrics.quickColorSelectedDotSize.value, dot.bottom.value - dot.top.value, nestedRoundingToleranceDp)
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
    fun highlighterQuickColorEditorRemainsReachableThroughFallbackPen() {
        val harness = setToolbarContent(
            visibleActions = listOf(ToolbarAction.PEN),
            initialSelectedTool = ToolType.HIGHLIGHTER,
        )
        val quickColor = composeRule.onNodeWithContentDescription("Quick color 2")

        quickColor.performClick()
        composeRule.runOnIdle {
            assertEquals(
                QuickColorSettingsSnapshot.DefaultHighlighterColors[1],
                harness.brushState.selectedHighlighterPreset().color.toArgb(),
            )
            assertEquals(null, harness.activeMenuTool.value)
        }

        quickColor.performClick()

        composeRule.onNodeWithText(
            composeRule.activity.getString(R.string.canvas_quick_color_number, 2),
        ).assertIsDisplayed()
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
        assertEquals(defaultMetrics.dockedRegionThickness.value, bounds.right.value - bounds.left.value, 0.5f)
        assertEquals(
            ToolbarOrientation.VERTICAL.name,
            composeRule.onNodeWithTag(AutomationTags.canvasToolbar)
                .fetchSemanticsNode().config[com.lavacrafter.notes.ui.toolbar.ToolbarOrientationSemanticsKey],
        )
    }

    @Test
    fun toolbarOverflowInvokesHiddenUndoExactlyOnceWithoutChangingConfiguredActions() {
        var undoCalls = 0
        var configChanges = 0
        val configured = ToolbarLayoutConfig.defaultActions
        val harness = setToolbarContent(
            toolbarConfig = ToolbarLayoutConfig(visibleActions = configured),
            toolbarWidth = 192.dp,
            onUndo = { undoCalls += 1 },
            onToolbarConfigChanged = { configChanges += 1 },
        )

        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.canvas_more_options),
        ).performClick()
        composeRule.onNodeWithText(
            composeRule.activity.getString(R.string.toolbar_action_undo),
        ).performClick()

        composeRule.runOnIdle {
            assertEquals(1, undoCalls)
            assertEquals(0, configChanges)
            assertEquals(ToolType.PEN, harness.selectedTool.value)
        }
    }

    @Test
    fun toolbarHostUsesCompactAndWidePresentationsWithoutChangingConfiguredActions() {
        var configChanges = 0
        val harness = setToolbarContent(
            toolbarConfig = ToolbarLayoutConfig(visibleActions = ToolbarLayoutConfig.defaultActions),
            toolbarWidth = 320.dp,
            onToolbarConfigChanged = { configChanges += 1 },
        )
        listOf(320, 1200).forEach { width ->
            composeRule.runOnIdle { harness.toolbarWidth.value = width.dp }
            composeRule.waitForIdle()

            val host = composeRule.onNodeWithTag("canvas-toolbar-test-host").getUnclippedBoundsInRoot()
            val toolbar = composeRule.onNodeWithTag(AutomationTags.canvasToolbar).getUnclippedBoundsInRoot()
            assertTrue(
                "toolbar leaves host at $width",
                toolbar.left.value >= host.left.value - 1f && toolbar.right.value <= host.right.value + 1f,
            )

            val expected = com.lavacrafter.notes.ui.toolbar.resolveToolbarPresentation(
                configuredActions = ToolbarLayoutConfig.defaultActions,
                selectedToolType = ToolType.PEN,
                availableMainAxis = width.dp,
                slotSize = com.lavacrafter.notes.ui.toolbar
                    .resolveToolbarMetrics(ToolbarLayoutConfig()).actionSlotSize,
            )
            expected.inlineActions.forEach { action ->
                val bounds = composeRule.onNodeWithTag(toolbarActionTag(action)).getUnclippedBoundsInRoot()
                assertEquals("action=$action width=$width", defaultMetrics.actionSlotSize.value, bounds.right.value - bounds.left.value, 0.5f)
                assertEquals("action=$action height=$width", defaultMetrics.actionSlotSize.value, bounds.bottom.value - bounds.top.value, 0.5f)
                assertTrue(
                    "action=$action leaves host at $width",
                    bounds.left.value >= host.left.value - 1f && bounds.right.value <= host.right.value + 1f,
                )
            }
            composeRule.onAllNodesWithContentDescription(
                composeRule.activity.getString(R.string.canvas_more_options),
            ).assertCountEquals(if (expected.overflowActions.isEmpty()) 0 else 1)
            if (expected.overflowActions.isNotEmpty()) {
                composeRule.onNodeWithContentDescription(
                    composeRule.activity.getString(R.string.canvas_more_options),
                ).performClick()
                expected.overflowActions.forEach { action ->
                    composeRule.onNodeWithTag(toolbarOverflowActionTag(action)).assertIsDisplayed()
                }
            }
            resolveQuickColorIndices(
                presentation = expected.quickColorPresentation,
                colorCount = QuickColorSettingsSnapshot.ColorCount,
            ).forEach { index ->
                val bounds = composeRule.onNodeWithContentDescription(
                    composeRule.activity.getString(R.string.canvas_quick_color_number, index + 1),
                ).getUnclippedBoundsInRoot()
                assertEquals("quick color=$index width=$width", defaultMetrics.quickColorHitSize.value, bounds.right.value - bounds.left.value, 0.5f)
                assertEquals("quick color=$index height=$width", defaultMetrics.quickColorHitSize.value, bounds.bottom.value - bounds.top.value, 0.5f)
                assertTrue(
                    "quick color=$index leaves host at $width",
                    bounds.left.value >= host.left.value - 1f && bounds.right.value <= host.right.value + 1f,
                )
            }
            composeRule.runOnIdle { assertEquals(0, configChanges) }
        }
    }

    @Test
    fun toolbarOverflowExecutesHiddenActionWithoutChangingConfiguredActions() {
        var configChanges = 0
        val harness = setToolbarContent(
            toolbarWidth = 240.dp,
            onToolbarConfigChanged = { configChanges++ },
        )

        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.canvas_more_options),
        ).performClick()
        composeRule.onNodeWithText(
            composeRule.activity.getString(R.string.toolbar_action_lasso),
        ).performClick()

        composeRule.runOnIdle {
            assertEquals(ToolType.LASSO, harness.selectedTool.value)
            assertEquals(0, configChanges)
        }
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

    @Test
    fun penPressureDialogWorksInsideToolbarPopupAndNewPenCopiesItsEditedPreset() {
        val harness = setToolbarContent(visibleActions = listOf(ToolbarAction.PEN))
        composeRule.waitUntil(5_000) {
            runCatching { composeRule.onNodeWithTag(AutomationTags.canvasActionPen).fetchSemanticsNode() }.isSuccess
        }
        composeRule.onNodeWithTag(AutomationTags.canvasActionPen).performClick()
        composeRule.onNodeWithTag("pen-pressure-${BrushPresetId.DefaultPen2.value}").performScrollTo().performClick()
        composeRule.waitUntil(5_000) {
            runCatching { composeRule.onNodeWithTag("advanced-pressure-root").fetchSemanticsNode() }.isSuccess
        }
        composeRule.onNodeWithTag("pressure-min-handle").performSemanticsAction(SemanticsActions.SetProgress) { it(0.2f) }
        composeRule.runOnIdle {
            assertEquals(0.2f, harness.brushState.penPresets[1].pressureSettings.minPressure, 0f)
            assertEquals(AdvancedPressureSettings(), harness.brushState.penPresets[0].pressureSettings)
        }
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
        composeRule.waitUntil(5_000) {
            runCatching { composeRule.onNodeWithTag("advanced-pressure-root").fetchSemanticsNode() }.isFailure
        }
        composeRule.onNodeWithTag("pen-preset-add").performScrollTo().performClick()
        composeRule.runOnIdle {
            assertEquals(4, harness.brushState.penPresets.size)
            assertEquals(harness.brushState.penPresets[1].snapshot().copy(
                id = harness.brushState.penPresets.last().id.value, name = null,
            ), harness.brushState.penPresets.last().snapshot())
        }
    }

    @Test
    fun penTypePickerAndNamingWorkInsideTheToolbarPopup() {
        val harness = setToolbarContent(visibleActions = listOf(ToolbarAction.PEN))
        composeRule.onNodeWithTag(AutomationTags.canvasActionPen).performClick()
        composeRule.onNodeWithTag("pen-preset-add-type").performScrollTo().performClick()
        composeRule.onNodeWithTag("pen-preset-create-PENCIL").performClick()
        var addedId = BrushPresetId.DefaultPencil
        composeRule.runOnIdle {
            addedId = harness.brushState.selectedPenPresetId
            assertEquals(BrushKind.PENCIL, harness.brushState.selectedPenPreset().kind)
            assertEquals(harness.brushState.penPresets[2].effectiveColor, harness.brushState.selectedPenPreset().effectiveColor)
        }
        composeRule.onNodeWithTag("pen-pressure-${addedId.value}").performScrollTo().performClick()
        composeRule.onNodeWithTag("pen-preset-name").performTextReplacement("草稿")
        composeRule.onNodeWithTag("advanced-pressure-back").performClick()
        composeRule.onNodeWithTag("pen-preset-${addedId.value}").assertTextContains("草稿")
        composeRule.runOnIdle { assertEquals("草稿", harness.brushState.selectedPenPreset().name) }
    }

    @Test
    fun penReorderingAndDeletionWorkInsideTheToolbarPopup() {
        val harness = setToolbarContent(visibleActions = listOf(ToolbarAction.PEN))
        composeRule.waitUntil(5_000) {
            runCatching { composeRule.onNodeWithTag(AutomationTags.canvasActionPen).fetchSemanticsNode() }.isSuccess
        }
        composeRule.onNodeWithTag(AutomationTags.canvasActionPen).performClick()
        val slot = with(composeRule.density) { 184.dp.toPx() }
        composeRule.onNodeWithTag("pen-preset-${BrushPresetId.DefaultPen2.value}").performScrollTo().performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width * 0.3f, centerY))
            advanceEventTime(700)
            moveBy(androidx.compose.ui.geometry.Offset(-slot, 0f), delayMillis = 150)
            up()
        }
        composeRule.runOnIdle {
            assertEquals(listOf(BrushPresetId.DefaultPen2, BrushPresetId.DefaultPen1, BrushPresetId.DefaultPencil), harness.brushState.penPresets.map { it.id })
        }
        composeRule.onNodeWithTag("pen-pressure-${BrushPresetId.DefaultPen1.value}").performScrollTo().performClick()
        composeRule.onNodeWithTag("pen-preset-delete").performScrollTo().performClick()
        composeRule.waitUntil(5_000) {
            runCatching { composeRule.onNodeWithTag("advanced-pressure-root").fetchSemanticsNode() }.isFailure
        }
        composeRule.runOnIdle {
            assertEquals(listOf(BrushPresetId.DefaultPen2, BrushPresetId.DefaultPencil), harness.brushState.penPresets.map { it.id })
            assertEquals(BrushPresetId.DefaultPencil, harness.brushState.selectedPenPresetId)
        }
        composeRule.onNodeWithTag("pen-preset-add").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun quickColorEditBecomesTheNewPenSourceEvenAfterSelectingAnotherPen() {
        val harness = setToolbarContent(visibleActions = listOf(ToolbarAction.PEN))
        composeRule.waitUntil(5_000) {
            runCatching { composeRule.onNodeWithTag(AutomationTags.canvasActionPen).fetchSemanticsNode() }.isSuccess
        }
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.canvas_quick_color_number, 2)).performClick()
        composeRule.onNodeWithTag(AutomationTags.canvasActionPen).performClick()
        composeRule.onNodeWithTag("pen-preset-${BrushPresetId.DefaultPencil.value}").performScrollTo().performClick()
        composeRule.onNodeWithTag("pen-preset-add").performScrollTo().performClick()
        composeRule.runOnIdle {
            assertEquals(harness.brushState.penPresets.first().snapshot().copy(
                id = harness.brushState.penPresets.last().id.value, name = null,
            ), harness.brushState.penPresets.last().snapshot())
        }
    }

    private fun assertIndicatorBounds(tag: String) {
        val bounds = composeRule.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(defaultMetrics.statusIndicatorWidth.value, bounds.right.value - bounds.left.value, 0.5f)
        assertEquals(defaultMetrics.statusIndicatorMinThickness.value, bounds.bottom.value - bounds.top.value, 0.5f)
    }

    private data class ToolbarHarness(
        val selectedTool: MutableState<ToolType>,
        val lastWritingTool: MutableState<ToolType>,
        val activeMenuTool: MutableState<ToolType?>,
        val brushState: CanvasBrushState,
        val quickColors: MutableState<QuickColorSettingsSnapshot>,
        val toolbarWidth: MutableState<Dp>,
    )

    private fun setToolbarContent(
        visibleActions: List<ToolbarAction> = ToolbarLayoutConfig.defaultActions,
        initialSelectedTool: ToolType = ToolType.PEN,
        onShapesModeEnabled: () -> Unit = {},
        onUndo: () -> Unit = {},
        onToolbarConfigChanged: (ToolbarLayoutConfig) -> Unit = {},
        toolbarWidth: Dp = 600.dp,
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
        val toolbarWidthState = mutableStateOf(toolbarWidth)
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(
                    Modifier
                        .requiredWidth(toolbarWidthState.value)
                        .fillMaxHeight()
                        .testTag("canvas-toolbar-test-host"),
                ) {
                    CanvasToolbarLayer(
                        toolbarConfig = toolbarConfig,
                        toolbarDockPolicy = toolbarDockPolicy,
                        onToolbarConfigChanged = onToolbarConfigChanged,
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
                        onAddPenPreset = { brushState.addPenPreset(it) },
                        onPenPresetEdited = brushState::markPenEdited,
                        onDeletePenPreset = { brushState.deletePenPreset(it) },
                        onMovePenPreset = { id, index -> brushState.movePenPreset(id, index) },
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
                        onUndo = onUndo,
                        onRedo = {},
                        onAddPage = {},
                    )
                }
            }
        }
        return ToolbarHarness(selectedTool, lastWritingTool, activeMenuTool, brushState, quickColors, toolbarWidthState)
    }

    private fun toolbarActionTag(action: ToolbarAction): String = when (action) {
        ToolbarAction.PEN -> AutomationTags.canvasActionPen
        ToolbarAction.HIGHLIGHTER -> AutomationTags.canvasActionHighlighter
        ToolbarAction.ERASER -> AutomationTags.canvasActionEraser
        ToolbarAction.LASSO -> AutomationTags.canvasActionLasso
        ToolbarAction.ADD_PAGE -> AutomationTags.canvasActionAddPage
        ToolbarAction.PDF_IMPORT -> AutomationTags.canvasActionImportPdf
        ToolbarAction.MATH_PAGE -> AutomationTags.canvasActionMathPage
        ToolbarAction.MATH_EDITOR -> AutomationTags.canvasActionMathEditor
        ToolbarAction.SHAPES -> AutomationTags.canvasActionShapes
        ToolbarAction.UNDO -> AutomationTags.canvasActionUndo
        ToolbarAction.REDO -> AutomationTags.canvasActionRedo
        ToolbarAction.TWO_FINGER_SCROLL -> AutomationTags.canvasActionTwoFingerScroll
    }

    private fun toolbarOverflowActionTag(action: ToolbarAction): String =
        "lava-menu-item:toolbar-overflow-${action.name.lowercase()}"

    private val defaultMetrics get() = com.lavacrafter.notes.ui.toolbar.resolveToolbarMetrics(ToolbarLayoutConfig())
}
