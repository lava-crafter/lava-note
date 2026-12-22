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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.requiredSize
import com.lavacrafter.notes.canvas.ui.SidebarSheetHeight
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.app.LocalBottomNoticeClearance
import com.lavacrafter.notes.app.BottomNoticeClearance
import androidx.compose.runtime.CompositionLocalProvider
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.canvas.CanvasToolState
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.tools.CanvasBrushState
import com.lavacrafter.notes.canvas.ui.CanvasSidebarHostState
import com.lavacrafter.notes.canvas.ui.CanvasHostedChromeContent
import com.lavacrafter.notes.canvas.ui.CanvasSidebarMode
import com.lavacrafter.notes.canvas.ui.rememberCanvasSidebarHostState
import com.lavacrafter.notes.canvas.ui.CanvasSidebarToggle
import com.lavacrafter.notes.canvas.ui.CanvasToolbarRouteBindings
import com.lavacrafter.notes.canvas.ui.SidebarCloseReason
import com.lavacrafter.notes.model.ToolType
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import com.lavacrafter.notes.R
import com.lavacrafter.notes.canvas.ui.CanvasSidebar
import com.lavacrafter.notes.canvas.ui.CanvasSidebarContent
import com.lavacrafter.notes.ui.toolbar.ToolbarColors
import com.lavacrafter.notes.ui.toolbar.ToolbarDockEdge
import com.lavacrafter.notes.data.ColorFamily
import com.lavacrafter.notes.data.ThemeMode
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

    /** The card lies over the floating button and has its own in the same place; only one of them is ever there to press. */
    @Test
    fun theCardShowsTheFloatingButtonInTheSamePlaceAndOnlyOneIsExposed() {
        val state = CanvasSidebarHostState()
        val width = mutableStateOf(1000.dp)
        val dock = mutableStateOf(ToolbarDockEdge.NONE)
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                WorkspaceChromeHost(
                    sidebarContent = {
                        CanvasSidebar(
                            mode = CanvasSidebarMode.Pages,
                            onModeChange = {},
                            notesContent = {},
                            pagesContent = {},
                            branchesContent = {},
                            showingBranches = false,
                            onShowingBranchesChange = {},
                            toggle = if (state.holdsToggle) {
                                {
                                    CanvasSidebarToggle(
                                        sidebarVisible = state.visible,
                                        onSidebarVisibleChange = { state.close(SidebarCloseReason.Toggle) },
                                        embedded = true,
                                        inUse = state.visible,
                                    )
                                }
                            } else {
                                null
                            },
                        )
                    },
                    chromeContent = CanvasHostedChromeContent(
                        dockEdge = dock.value,
                        toolbarContent = {},
                        overlayContent = {
                            CanvasSidebarToggle(
                                sidebarVisible = state.visible,
                                onSidebarVisibleChange = { if (it) state.open() else state.close(SidebarCloseReason.Toggle) },
                                inUse = !(state.visible && state.holdsToggle),
                            )
                        },
                    ),
                    sidebarState = state,
                    modifier = Modifier.requiredSize(width.value, 800.dp),
                )
            }
        }
        val toggle = AutomationTags.canvasActionToggleSidebar
        for (edge in listOf(ToolbarDockEdge.NONE, ToolbarDockEdge.LEFT, ToolbarDockEdge.RIGHT)) {
            composeRule.runOnIdle { dock.value = edge }
            val floating = composeRule.onNodeWithTag(toggle).assertIsNotSelected().getBoundsInRoot()
            composeRule.onNodeWithTag(toggle).performClick()
            composeRule.waitForIdle()
            composeRule.runOnIdle { assertTrue(state.visible && state.holdsToggle) }
            val inCard = composeRule.onNodeWithTag(toggle).assertIsSelected().getBoundsInRoot()
            assertEquals("$edge", floating.left.value, inCard.left.value, 0.5f)
            assertEquals("$edge", floating.top.value, inCard.top.value, 0.5f)
            assertEquals("$edge", floating.right.value, inCard.right.value, 0.5f)

            // Sliding out, the card still has its button, but the floating one takes over at once.
            composeRule.mainClock.autoAdvance = false
            composeRule.onNodeWithTag(toggle).performClick()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onAllNodesWithTag(sidebar).assertCountEquals(1)
            composeRule.onAllNodesWithTag(toggle).assertCountEquals(1)
            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()
            composeRule.runOnIdle { assertFalse(state.visible) }
            composeRule.onNodeWithTag(toggle).assertIsNotSelected()
        }

        // The sheet leaves the floating button in view and has none.
        composeRule.runOnIdle {
            dock.value = ToolbarDockEdge.NONE
            width.value = 390.dp
        }
        composeRule.onNodeWithTag(toggle).performClick()
        composeRule.runOnIdle { assertTrue(state.visible && !state.holdsToggle) }
        composeRule.onNodeWithTag(toggle).assertIsSelected().performClick()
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

    @Test
    fun belowSixHundredDpTheSidebarIsAHalfHeightSheetAndFromSixHundredACard() {
        val state = CanvasSidebarHostState()
        val width = mutableStateOf(599.dp)
        setHost(state, width = { width.value })
        composeRule.runOnIdle { state.open() }
        val host = composeRule.onNodeWithTag("sidebar-host").getBoundsInRoot()
        val sheet = composeRule.onNodeWithTag(sidebar).getBoundsInRoot()
        assertEquals(host.bottom.value, sheet.bottom.value, 1f)
        assertEquals((host.right - host.left).value, (sheet.right - sheet.left).value, 1f)
        // No toolbar: the page is the whole 800 dp.
        assertEquals(400f, (sheet.bottom - sheet.top).value, 1f)
        composeRule.onNodeWithTag(AutomationTags.canvasSidebarHandle).assertExists()

        composeRule.runOnIdle { width.value = 600.dp }
        val card = composeRule.onNodeWithTag(sidebar).getBoundsInRoot()
        assertEquals(320f, (card.right - card.left).value, 1f)
        composeRule.onAllNodesWithTag(AutomationTags.canvasSidebarHandle).assertCountEquals(0)
    }

    /** At rest the half sheet has 358 dp for its content, just below the limit; its spring goes past it. */
    @Test
    fun theHeaderKeepsItsRowsWhileTheSheetSpringsOpen() {
        val state = CanvasSidebarHostState()
        val compactSeen = mutableListOf<Boolean>()
        val heights = mutableListOf<Float>()
        setHost(state, width = { 360.dp }, height = 780.dp) {
            CanvasSidebar(
                mode = CanvasSidebarMode.Pages,
                onModeChange = {},
                notesContent = {},
                pagesContent = {},
                branchesContent = {},
                showingBranches = false,
                onShowingBranchesChange = {},
                header = { compact -> androidx.compose.runtime.SideEffect { compactSeen += compact } },
            )
        }
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread {
            state.open()
            Snapshot.sendApplyNotifications()
        }
        repeat(90) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onAllNodesWithTag(sidebar).fetchSemanticsNodes().firstOrNull()?.let { heights += it.size.height.toFloat() }
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertTrue("the spring does not pass the limit: ${heights.max()}", heights.max() > 392f)
        assertEquals(setOf(true), compactSeen.toSet())

        // At full height there is room for every row.
        composeRule.runOnIdle { state.sheetHeight = SidebarSheetHeight.Full }
        composeRule.waitForIdle()
        assertEquals(false, compactSeen.last())
    }

    @Test
    fun turningTheSheetIntoACardAndBackKeepsWhatIsTypedInIt() {
        val state = CanvasSidebarHostState()
        val width = mutableStateOf(390.dp)
        setHost(state, width = { width.value }, sidebarContent = {
            // Plain remember: kept only while the content itself stays in the composition.
            var search by remember { mutableStateOf("") }
            BasicTextField(search, { search = it }, Modifier.testTag("sidebar-search"))
        })
        composeRule.runOnIdle { state.open() }
        composeRule.onNodeWithTag("sidebar-search").performTextInput("physics")

        composeRule.runOnIdle { width.value = 1000.dp }
        composeRule.onAllNodesWithTag(AutomationTags.canvasSidebarHandle).assertCountEquals(0)
        composeRule.onNodeWithTag("sidebar-search").assertTextEquals("physics")

        composeRule.runOnIdle { width.value = 390.dp }
        composeRule.onNodeWithTag(AutomationTags.canvasSidebarHandle).assertExists()
        composeRule.onNodeWithTag("sidebar-search").assertTextEquals("physics")
    }

    @Test
    fun theSelectedTabIsReadableInEveryTheme() {
        val settings = mutableStateOf(SettingsUiState())
        var expected = Color.Unspecified
        composeRule.setContent {
            LavaNoteTheme(settings.value) {
                expected = ToolbarColors.content
                CanvasSidebar(
                    mode = CanvasSidebarMode.Notes,
                    onModeChange = {},
                    notesContent = {},
                    pagesContent = {},
                    branchesContent = {},
                    showingBranches = false,
                    onShowingBranchesChange = {},
                )
            }
        }
        val label = composeRule.activity.getString(R.string.canvas_sidebar_notes)
        for (family in ColorFamily.entries) for (mode in listOf(ThemeMode.LIGHT, ThemeMode.DARK)) {
            composeRule.runOnIdle { settings.value = SettingsUiState(colorFamily = family, themeMode = mode) }
            composeRule.waitForIdle()
            val layouts = mutableListOf<TextLayoutResult>()
            composeRule.onNodeWithText(label, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertEquals("$family $mode", expected, layouts.single().layoutInput.style.color)
        }
    }

    @Test
    fun theSheetHandleDragsToFullHeightAndDownToClose() {
        val state = CanvasSidebarHostState()
        setHost(state, width = { 390.dp })
        composeRule.runOnIdle { state.open() }
        val handle = composeRule.onNodeWithTag(AutomationTags.canvasSidebarHandle)

        handle.performTouchInput { swipe(center, Offset(centerX, centerY - 300.dp.toPx()), durationMillis = 1_000) }
        composeRule.runOnIdle { assertEquals(SidebarSheetHeight.Full, state.sheetHeight) }
        val host = composeRule.onNodeWithTag("sidebar-host").getBoundsInRoot()
        val full = composeRule.onNodeWithTag(sidebar).getBoundsInRoot()
        // Below the floating sidebar button: 12 dp in, 48 dp tall, 8 dp gap.
        assertEquals(host.top.value + 68f, full.top.value, 1f)

        handle.performTouchInput { swipe(center, Offset(centerX, centerY + 600.dp.toPx()), durationMillis = 1_000) }
        composeRule.runOnIdle { assertFalse(state.visible) }
    }

    @Test
    fun anOpenSheetKeepsTheAppNoticesAboveItsTopEdge() {
        val state = CanvasSidebarHostState()
        val clearance = BottomNoticeClearance()
        val width = mutableStateOf(390.dp)
        setHost(state, width = { width.value }, clearance = clearance)
        composeRule.runOnIdle { assertNull(clearance.sheetTopInWindow) }

        composeRule.runOnIdle { state.open() }
        composeRule.waitForIdle()
        val top = composeRule.onNodeWithTag(sidebar).fetchSemanticsNode().boundsInWindow.top
        composeRule.runOnIdle { assertEquals(top, requireNotNull(clearance.sheetTopInWindow).invoke(), 1f) }

        // A card at the side leaves the notices where they are.
        composeRule.runOnIdle { width.value = 600.dp }
        composeRule.runOnIdle { assertNull(clearance.sheetTopInWindow) }
        composeRule.runOnIdle { width.value = 390.dp }
        composeRule.runOnIdle { assertTrue(clearance.sheetTopInWindow != null) }

        composeRule.runOnIdle { state.close(SidebarCloseReason.Toggle) }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertNull(clearance.sheetTopInWindow) }
    }

    @Test
    fun aSheetWithNoRoomForTwoHeightsReturnsToItsRestingPlace() {
        val state = CanvasSidebarHostState()
        // As above a keyboard: half height is limited to full height.
        setHost(state, width = { 390.dp }, height = 130.dp)
        composeRule.runOnIdle { state.open() }
        composeRule.runOnIdle { state.sheetHeight = SidebarSheetHeight.Full }
        val handle = composeRule.onNodeWithTag(AutomationTags.canvasSidebarHandle)
        val before = handle.getBoundsInRoot().top.value

        handle.performTouchInput {
            down(center)
            moveBy(Offset(0f, viewConfiguration.touchSlop + 1f))
            repeat(4) { moveBy(Offset(0f, 2.dp.toPx()), delayMillis = 100) }
        }
        assertTrue(handle.getBoundsInRoot().top.value > before + 5f)
        handle.performTouchInput {
            advanceEventTime(200)
            up()
        }

        composeRule.runOnIdle { assertTrue(state.visible) }
        assertEquals(before, handle.getBoundsInRoot().top.value, 1f)
    }

    @Test
    fun closingTheCardDuringASwipeRemovesIt() = closingDuringADragRemovesTheSidebar(1000.dp, sidebar, Offset(-60f, 0f))

    @Test
    fun closingTheSheetDuringADragRemovesIt() =
        closingDuringADragRemovesTheSidebar(390.dp, AutomationTags.canvasSidebarHandle, Offset(0f, 40f))

    private fun closingDuringADragRemovesTheSidebar(width: Dp, dragged: String, distance: Offset) {
        val state = CanvasSidebarHostState()
        setHost(state, width = { width })
        composeRule.runOnIdle { state.open() }
        composeRule.onNodeWithTag(dragged).performTouchInput {
            down(center)
            repeat(4) { moveBy(distance * density / 4f) }
        }

        composeRule.runOnIdle { state.close(SidebarCloseReason.Toggle) }

        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag(sidebar).assertCountEquals(0)
    }

    private fun setHost(
        state: CanvasSidebarHostState,
        onOuterBack: () -> Unit = {},
        width: () -> Dp = { 1000.dp },
        height: Dp = 800.dp,
        clearance: BottomNoticeClearance? = null,
        sidebarContent: CanvasSidebarContent = { Box(Modifier.fillMaxSize().testTag("sidebar-content")) },
    ) {
        composeRule.setContent {
            // Stands for the workspace's own back handling, registered before the sidebar's.
            BackHandler { onOuterBack() }
            LavaNoteTheme(SettingsUiState()) {
                CompositionLocalProvider(LocalBottomNoticeClearance provides clearance) {
                    WorkspaceChromeHost(
                        sidebarContent = sidebarContent,
                        chromeContent = null,
                        sidebarState = state,
                        modifier = Modifier.requiredSize(width(), height).testTag("sidebar-host"),
                        content = { Box(Modifier.fillMaxSize()) },
                    )
                }
            }
        }
    }
}
