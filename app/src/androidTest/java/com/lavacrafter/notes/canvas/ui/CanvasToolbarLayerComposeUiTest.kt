package com.lavacrafter.notes.canvas.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.canvas.tools.CanvasBrushState
import com.lavacrafter.notes.data.ToolbarDockPolicy
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.shape.ShapeToolMode
import com.lavacrafter.notes.ui.toolbar.ToolbarAction
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CanvasToolbarLayerComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun firstTapOnUnselectedBrushSelectsItAndOpensSettingsWithoutDragging() {
        lateinit var brushState: CanvasBrushState
        var selectedTool by mutableStateOf(ToolType.PEN)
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
                        activeMenuTool = activeMenuTool,
                        onActiveMenuToolChange = { tool ->
                            activeMenuTool = tool?.takeIf { it == selectedTool }
                        },
                        onSelectedToolTypeChange = { tool ->
                            if (selectedTool != tool) {
                                activeMenuTool = null
                                selectedTool = tool
                            }
                        },
                        onShapesModeEnabled = {},
                        selectedPenPresetId = brushState.selectedPenPresetId,
                        onSelectedPenPresetIdChange = { brushState.selectedPenPresetId = it },
                        selectedHighlighterPresetId = brushState.selectedHighlighterPresetId,
                        onSelectedHighlighterPresetIdChange = { brushState.selectedHighlighterPresetId = it },
                        penPresets = brushState.penPresets,
                        highlighterPresets = brushState.highlighterPresets,
                        onAddPenPreset = {},
                        onDeletePenPreset = {},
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

        highlighter.performClick()

        composeRule.runOnIdle {
            assertEquals(ToolType.HIGHLIGHTER, selectedTool)
            assertEquals(ToolType.HIGHLIGHTER, activeMenuTool)
        }
        composeRule.onNodeWithText(
            composeRule.activity.getString(R.string.canvas_highlighter_settings),
        ).assertIsDisplayed()
    }
}
