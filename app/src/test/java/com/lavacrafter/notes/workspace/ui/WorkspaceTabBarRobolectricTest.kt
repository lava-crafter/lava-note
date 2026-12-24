// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.workspace.ROOT_PANE_ID
import com.lavacrafter.notes.workspace.TabId
import com.lavacrafter.notes.workspace.WorkspaceDocument
import com.lavacrafter.notes.workspace.WorkspaceId
import com.lavacrafter.notes.workspace.WorkspaceManagerState
import com.lavacrafter.notes.workspace.WorkspacePaneState
import com.lavacrafter.notes.workspace.WorkspaceState
import com.lavacrafter.notes.workspace.WorkspaceTabState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The tab bar over the editor: switching, its menu, moving tabs, and the collapsed button. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1200dp-h800dp-mdpi")
class WorkspaceTabBarRobolectricTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var current by mutableStateOf("a1")
    private var collapsed by mutableStateOf(false)
    private var twoWorkspaces by mutableStateOf(false)
    private val events = mutableListOf<String>()

    private fun workspace(id: String, activeTab: String, vararg titles: Pair<String, String>): WorkspaceState {
        val noteIds = titles.withIndex().associate { (index, tab) -> TabId(tab.first) to id.hashCode() * 100L + index }
        return WorkspaceState(
            workspaceId = WorkspaceId(id),
            tabs = titles.associate { (tab, title) -> TabId(tab) to WorkspaceTabState(TabId(tab), noteIds.getValue(TabId(tab)), title) },
            documents = titles.associate { (tab, title) -> noteIds.getValue(TabId(tab)).let { it to WorkspaceDocument(it, title) } },
            panes = mapOf(ROOT_PANE_ID to WorkspacePaneState(ROOT_PANE_ID, titles.map { TabId(it.first) }, TabId(activeTab))),
        )
    }

    private fun show() = compose.setContent {
        LavaNoteTheme(SettingsUiState()) {
            Box(Modifier.fillMaxSize()) {
                val state = workspace("a", current, "a1" to "Waves", "a2" to "Optics", "a3" to "Heat")
                val other = workspace("b", "b1", "b1" to "History")
                WorkspaceTabBar(
                    state = state,
                    managerState = WorkspaceManagerState(state.workspaceId, listOfNotNull(state, other.takeIf { twoWorkspaces }).associateBy { it.workspaceId }),
                    collapsed = collapsed,
                    onActivate = { events += "open ${it.tabId.value}"; if (it.workspaceId == state.workspaceId) current = it.tabId.value },
                    onClose = { events += "close ${it.tabId.value}" },
                    onDuplicate = { events += "duplicate ${it.tabId.value}" },
                    onTabReorder = { tab, index -> events += "move ${tab.tabId.value} to $index" },
                    onTabDragStart = { tab, title, _ -> events += "drag ${tab.tabId.value} $title" },
                    onTabDrag = {},
                    onTabDragEnd = { events += "drop" },
                    onTabDragCancel = { events += "cancel" },
                    onCollapsedChange = { collapsed = it },
                    onSetPinned = { id, pinned -> events += "pin ${id.value} $pinned" },
                    modifier = Modifier.align(Alignment.TopEnd),
                )
            }
        }
    }

    @Test
    fun aTapSwitchesAndTheMenuHasTheRest() {
        show()
        tab("a1").assertIsSelected()
        tab("a2").performClick()
        tab("a2").assertIsSelected()
        listOf("Close tab" to "close a3", "Pin workspace" to "pin a true").forEach { (label, event) ->
            tab("a3").performTouchInput { longClick() }
            compose.waitForIdle()
            compose.onNodeWithTag("workspace-tab-long-press-menu:a3").assertIsDisplayed()
            compose.onNodeWithText(label).performClick()
            compose.waitForIdle()
            assertEquals(event, events.last())
        }
        assertEquals("a long press does not switch", listOf("open a2", "close a3", "pin a true"), events)
    }

    @Test
    fun aDragMovesATabAndTakesOneOfAnotherWorkspaceToThePage() {
        twoWorkspaces = true
        show()
        drag("a1", bounds("a3").center + Offset(20f, 0f))
        drag("b1", Offset(300f, 500f))
        assertEquals(listOf("move a1 to 2", "drag b1 History", "drop"), events)
        assertTrue("the workspaces stand apart", bounds("b1").left - bounds("a3").right >= 12f)
    }

    @Test
    fun theCollapsedButtonShowsTheNumberExpandsAndSwitches() {
        collapsed = true
        show()
        compose.onAllNodesWithTag(AutomationTags.workspaceTab("a1")).assertCountEquals(0)
        val button = compose.onNodeWithTag(AutomationTags.workspaceActionExpandTabs)
        compose.onNodeWithText("3", useUnmergedTree = true).assertIsDisplayed()
        button.performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals("nothing before the first", emptyList<String>(), events)
        button.performTouchInput { swipeLeft() }
        compose.waitForIdle()
        button.performTouchInput { swipeLeft() }
        compose.waitForIdle()
        button.performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals(listOf("open a2", "open a3", "open a2"), events)
        assertTrue(collapsed)
        val next = button.fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == "Next tab" }
        compose.runOnIdle { next.action() }
        assertEquals("open a3", events.last())

        button.performClick()
        assertEquals(false, collapsed)
        tab("a1").assertIsDisplayed()
        compose.onNodeWithTag(AutomationTags.workspaceActionCollapseTabs).performClick()
        assertEquals(true, collapsed)
    }

    /** With real text widths. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test
    fun titlesAreShortenedOnlyWhereTheyDoNotFit() {
        var barWidth by mutableStateOf(480.dp)
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                val state = workspace("a", "a1", "a1" to "Lecture on waves 10", "a2" to "Lecture on waves 12")
                WorkspaceTabBar(
                    state = state, managerState = WorkspaceManagerState(state.workspaceId, mapOf(state.workspaceId to state)), collapsed = false,
                    onActivate = {}, onClose = {}, onDuplicate = {}, onTabDragStart = { _, _, _ -> }, onTabDrag = {}, onTabDragEnd = {},
                    onTabDragCancel = {}, onCollapsedChange = {}, maxWidth = barWidth,
                )
            }
        }
        compose.onNodeWithText("Lecture on waves 10", useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle { barWidth = 200.dp }
        compose.onNodeWithText("…10", useUnmergedTree = true).assertIsDisplayed()
    }

    /** The page keeps its place with the tabs shown, collapsed and gone; only another kind of page gives them a row. */
    @Test
    fun theTabsDoNotMoveThePage() {
        var tabsShown by mutableStateOf(true)
        var ownRow by mutableStateOf(false)
        var tabsBounds: Rect? = null
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                WorkspaceChromeHost(
                    sidebarContent = null, chromeContent = null,
                    workspaceTabsContent = if (tabsShown) ({ Box(Modifier.testTag("tabs")) { androidx.compose.material3.Text("Tabs") } }) else null,
                    tabsNeedOwnRow = ownRow,
                    onWorkspaceTabsBoundsChanged = { tabsBounds = it },
                ) { Box(Modifier.fillMaxSize().testTag("page")) }
            }
        }
        fun pageTop() = compose.onNodeWithTag("page").getUnclippedBoundsInRoot().top
        assertEquals(0.dp, pageTop())
        assertEquals(compose.onNodeWithTag("tabs").fetchSemanticsNode().boundsInRoot, tabsBounds)
        compose.runOnIdle { ownRow = true }
        assertTrue(pageTop() >= compose.onNodeWithTag("tabs").getUnclippedBoundsInRoot().bottom)
        compose.runOnIdle { tabsShown = false }
        assertEquals(0.dp, pageTop())
        assertEquals(null, tabsBounds)
    }

    private fun tab(id: String) = compose.onNodeWithTag(AutomationTags.workspaceTab(id))
    private fun bounds(id: String) = tab(id).fetchSemanticsNode().boundsInRoot

    private fun drag(id: String, to: Offset) {
        val tab = bounds(id)
        tab(id).performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 200)
            repeat(10) { moveBy((to - tab.center) / 10f); advanceEventTime(16) }
            up()
        }
        compose.waitForIdle()
    }
}
