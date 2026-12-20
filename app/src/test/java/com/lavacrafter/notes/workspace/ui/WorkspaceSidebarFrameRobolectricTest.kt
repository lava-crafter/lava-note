// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.canvas.CanvasToolState
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.tools.CanvasBrushState
import com.lavacrafter.notes.canvas.ui.CanvasSidebarHostState
import com.lavacrafter.notes.canvas.ui.CanvasSidebarMode
import com.lavacrafter.notes.canvas.ui.rememberCanvasSidebarHostState
import com.lavacrafter.notes.canvas.ui.CanvasSidebarToggle
import com.lavacrafter.notes.canvas.ui.CanvasToolbarRouteBindings
import com.lavacrafter.notes.canvas.ui.SidebarCloseReason
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** How the editor sidebar opens and closes in the workspace frame. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1000dp-h800dp")
class WorkspaceSidebarFrameRobolectricTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val sidebar = AutomationTags.canvasSidebar

    @Test
    fun backClosesOnlyTheSidebar() {
        val state = CanvasSidebarHostState()
        val outerBackCalls = mutableStateOf(0)
        setHost(state, onOuterBack = { outerBackCalls.value += 1 })
        composeRule.runOnIdle { state.open() }
        composeRule.onNodeWithTag(sidebar).assertExists()

        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.runOnIdle {
            assertFalse(state.visible)
            assertEquals(0, outerBackCalls.value)
        }
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.runOnIdle { assertEquals(1, outerBackCalls.value) }
    }

    @Test
    fun aTouchOnThePageRemovesTheSidebarInTheFirstFrame() {
        val state = CanvasSidebarHostState()
        setHost(state)
        composeRule.runOnIdle { state.open() }
        composeRule.onNodeWithTag(sidebar).assertExists()

        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread {
            state.close(SidebarCloseReason.PaperTouch)
            Snapshot.sendApplyNotifications()
        }
        composeRule.mainClock.advanceTimeByFrame()
        // Gone in the first frame: a sidebar sliding out would cover the stroke the touch draws.
        composeRule.onAllNodesWithTag(sidebar).assertCountEquals(0)
        composeRule.mainClock.autoAdvance = true
    }

    @Test
    fun otherClosesSlideOut() {
        val state = CanvasSidebarHostState()
        setHost(state)
        composeRule.runOnIdle { state.open() }
        composeRule.onNodeWithTag(sidebar).assertExists()

        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread {
            state.close(SidebarCloseReason.Back)
            Snapshot.sendApplyNotifications()
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onAllNodesWithTag(sidebar).assertCountEquals(1)
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.onAllNodesWithTag(sidebar).assertCountEquals(0)
        composeRule.mainClock.autoAdvance = true
    }

    @Test
    fun touchingThePageClosesTheToolPanelAndTheSidebar() {
        val state = CanvasSidebarHostState()
        val bindings = CanvasToolbarRouteBindings.from(
            CanvasToolState(CanvasUiState(initialSavedCanvasPageHeight = null)),
            CanvasBrushState(),
        )
        state.open()
        bindings.selectedToolType = ToolType.PEN
        bindings.activeMenuTool = ToolType.PEN

        bindings.dismissPanelsOnPaperTouch(state)

        assertNull(bindings.activeMenuTool)
        assertFalse(state.visible)
        assertTrue(state.closedWithoutAnimation)
    }

    @Test
    fun theSidebarButtonStaysAndTogglesTheSidebar() {
        val state = CanvasSidebarHostState()
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    CanvasSidebarToggle(
                        sidebarVisible = state.visible,
                        onSidebarVisibleChange = { if (it) state.open() else state.close(SidebarCloseReason.Toggle) },
                    )
                }
            }
        }
        val toggle = composeRule.onNodeWithTag(AutomationTags.canvasActionToggleSidebar)

        toggle.assertIsNotSelected().performClick()
        composeRule.runOnIdle { assertTrue(state.visible) }
        toggle.assertIsSelected().performClick()
        composeRule.runOnIdle { assertFalse(state.visible) }
    }

    @Test
    fun backInTheBranchListClosesTheWholeSidebar() {
        val state = CanvasSidebarHostState()
        setHost(state)
        composeRule.runOnIdle {
            state.open()
            state.showingBranches = true
        }
        composeRule.waitForIdle()
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.runOnIdle { assertFalse(state.visible) }
        // Opened again, it shows the page list.
        composeRule.runOnIdle {
            state.open()
            assertFalse(state.showingBranches)
        }
    }

    @Test
    fun pagesIsTheDefaultTabAndTheLastTabIsRememberedButTheSidebarStartsClosed() {
        val restoration = StateRestorationTester(composeRule)
        var state: CanvasSidebarHostState? = null
        restoration.setContent { state = rememberCanvasSidebarHostState() }
        composeRule.runOnIdle {
            val first = requireNotNull(state)
            assertEquals(CanvasSidebarMode.Pages, first.mode)
            first.open()
            first.mode = CanvasSidebarMode.Tasks
            first.close(SidebarCloseReason.Toggle)
            first.open()
            assertEquals(CanvasSidebarMode.Tasks, first.mode)
        }

        restoration.emulateSavedInstanceStateRestore()

        composeRule.runOnIdle {
            val restored = requireNotNull(state)
            assertEquals(CanvasSidebarMode.Tasks, restored.mode)
            assertFalse(restored.visible)
        }
    }

    @Test
    fun swipingTheCardPastAThirdOfItsWidthTowardTheStartClosesIt() {
        val state = CanvasSidebarHostState()
        setHost(state)
        composeRule.runOnIdle { state.open() }
        composeRule.onNodeWithTag(sidebar).performTouchInput {
            swipe(center, Offset(centerX - 200.dp.toPx(), centerY), durationMillis = 1_000)
        }
        composeRule.runOnIdle { assertFalse(state.visible) }
    }

    @Test
    fun aShortSwipeLetsTheCardSpringBack() {
        val state = CanvasSidebarHostState()
        setHost(state)
        composeRule.runOnIdle { state.open() }
        val before = composeRule.onNodeWithTag(sidebar).getBoundsInRoot()
        composeRule.onNodeWithTag(sidebar).performTouchInput {
            swipe(center, Offset(centerX - 60.dp.toPx(), centerY), durationMillis = 1_000)
        }
        composeRule.runOnIdle { assertTrue(state.visible) }
        assertEquals(before, composeRule.onNodeWithTag(sidebar).getBoundsInRoot())
    }

    private fun setHost(state: CanvasSidebarHostState, onOuterBack: () -> Unit = {}) {
        composeRule.setContent {
            // Stands for the workspace's own back handling, registered before the sidebar's.
            BackHandler { onOuterBack() }
            LavaNoteTheme(SettingsUiState()) {
                WorkspaceChromeHost(
                    sidebarContent = { Box(Modifier.fillMaxSize().testTag("sidebar-content")) },
                    chromeContent = null,
                    sidebarState = state,
                    modifier = Modifier.fillMaxSize(),
                    content = { Box(Modifier.fillMaxSize()) },
                )
            }
        }
    }
}
