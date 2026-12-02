// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.lavacrafter.notes.canvas.tools.CanvasBrushState
import com.lavacrafter.notes.canvas.ui.CanvasToolbarRouteBindings
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test

class CanvasToolbarActionsComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun hostedAddPageActionDelegatesToAuthoritativePageGate() {
        val loading = mutableStateOf(true)
        var addPageCalls = 0
        val toastMessages = mutableListOf<String>()
        var firstActions: CanvasToolbarActions? = null
        lateinit var latestActions: CanvasToolbarActions

        composeRule.setContent {
            val uiState = remember { CanvasUiState(initialSavedCanvasPageHeight = null) }
            val bindings = remember {
                CanvasToolbarRouteBindings.from(
                    toolState = CanvasToolState(uiState),
                    brushState = CanvasBrushState(),
                )
            }
            latestActions = rememberCanvasToolbarActions(
                toolbarConfig = ToolbarLayoutConfig(),
                onToolbarConfigChange = {},
                onToolbarBoundsChange = {},
                routeBindings = bindings,
                onUndo = {},
                onRedo = {},
                onAddPage = { addPageCalls += 1 },
                documentMutationBlocked = loading.value,
                documentMutationBlockedMessage = "loading",
                showToast =(toastMessages::add),
            )
            if (firstActions == null) firstActions = latestActions
        }

        composeRule.runOnIdle {
            latestActions.onAddPage()
            assertEquals(1, addPageCalls)
            assertEquals(emptyList<String>(), toastMessages)
            loading.value = false
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertSame(firstActions, latestActions)
            latestActions.onAddPage()
            assertEquals(2, addPageCalls)
            assertEquals(emptyList<String>(), toastMessages)
        }
    }

    @Test
    fun toolMenuStaysBoundToSelectedToolAndClosesOnToolChange() {
        lateinit var bindings: CanvasToolbarRouteBindings
        lateinit var actions: CanvasToolbarActions

        composeRule.setContent {
            val uiState = remember { CanvasUiState(initialSavedCanvasPageHeight = null) }
            bindings = remember {
                CanvasToolbarRouteBindings.from(
                    toolState = CanvasToolState(uiState),
                    brushState = CanvasBrushState(),
                )
            }
            actions = rememberCanvasToolbarActions(
                toolbarConfig = ToolbarLayoutConfig(),
                onToolbarConfigChange = {},
                onToolbarBoundsChange = {},
                routeBindings = bindings,
                onUndo = {},
                onRedo = {},
                onAddPage = {},
                documentMutationBlockedMessage = "loading",
            )
        }

        composeRule.runOnIdle {
            actions.onActiveMenuToolChange(ToolType.HIGHLIGHTER)
            assertEquals(null, bindings.activeMenuTool)

            actions.onActiveMenuToolChange(ToolType.PEN)
            assertEquals(ToolType.PEN, bindings.activeMenuTool)

            actions.onSelectedToolTypeChange(ToolType.HIGHLIGHTER)
            assertEquals(ToolType.HIGHLIGHTER, bindings.selectedToolType)
            assertEquals(null, bindings.activeMenuTool)
        }
    }
}
