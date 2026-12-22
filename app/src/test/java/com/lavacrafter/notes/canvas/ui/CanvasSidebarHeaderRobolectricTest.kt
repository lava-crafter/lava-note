// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.app.LavaNoteTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1200dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // Real text widths.
class CanvasSidebarHeaderRobolectricTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()
    private var note by mutableStateOf(CanvasSidebarNote("Physics", Color.Red))
    private var pageNumber by mutableStateOf<Int?>(3)
    private var size by mutableStateOf(tablet)
    private var fontScale by mutableStateOf(1f)
    private var direction by mutableStateOf(LayoutDirection.Ltr)
    private var actions by mutableStateOf(recordingActions())
    private var withToggle by mutableStateOf(false)
    private var pageCount by mutableStateOf(24)
    private var branchName by mutableStateOf("Main")
    private val sidebar = CanvasSidebarHostState()

    @Test
    fun theHeaderNamesTheNoteThePageAndTheBranch() {
        setSidebar()
        composeRule.onNodeWithTag(AutomationTags.canvasSidebarNoteTitle).assertTextEquals("Physics")
        composeRule.onNodeWithTag(AutomationTags.canvasSidebarFolderColor).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Page 3 of 24").assertTextEquals("3 / 24")
        composeRule.onNodeWithContentDescription("Branch: Main").assertIsDisplayed()

        composeRule.runOnIdle {
            note = CanvasSidebarNote("Loose note", null)
            pageNumber = null
        }
        composeRule.onNodeWithTag(AutomationTags.canvasSidebarNoteTitle).assertTextEquals("Loose note")
        composeRule.onAllNodesWithTag(AutomationTags.canvasSidebarFolderColor).assertCountEquals(0)
        composeRule.onAllNodesWithText("3 / 24").assertCountEquals(0)
    }

    /** The name, the tabs, the page and branch, then the pages: the branch belongs to the page list. */
    @Test
    fun theBranchIsBetweenTheTabsAndThePagesAndOnlyThere() {
        setSidebar()
        fun top(tag: String) = composeRule.onNodeWithTag(tag).getBoundsInRoot().top
        val order = listOf(
            top(AutomationTags.canvasSidebarNoteTitle),
            top("canvas-sidebar-action-show-pages"),
            top(AutomationTags.canvasSidebarShowBranches),
            composeRule.onNodeWithText("pages-content").getBoundsInRoot().top,
        )
        assertEquals(order.sorted().distinct(), order)

        composeRule.onNodeWithTag(AutomationTags.canvasSidebarShowBranches).performClick()
        composeRule.onNodeWithText("branches-content").assertIsDisplayed()
        composeRule.onAllNodesWithTag(AutomationTags.canvasSidebarShowBranches).assertCountEquals(0)

        for (tab in listOf(CanvasSidebarMode.Notes, CanvasSidebarMode.Tasks)) {
            composeRule.runOnIdle {
                sidebar.mode = tab
                sidebar.showingBranches = false
            }
            composeRule.waitForIdle()
            composeRule.onAllNodesWithTag(AutomationTags.canvasSidebarShowBranches).assertCountEquals(0)
        }
    }

    /** One row holds everything there, on every tab. */
    @Test
    fun theBranchInTheCompactHeaderOpensTheBranchListFromEveryTab() {
        size = phoneSideways
        setSidebar()
        for (tab in CanvasSidebarMode.entries) {
            composeRule.runOnIdle {
                sidebar.mode = tab
                sidebar.showingBranches = false
            }
            composeRule.onNodeWithTag(AutomationTags.canvasSidebarShowBranches).performClick()
            composeRule.onNodeWithText("branches-content").assertIsDisplayed()
            composeRule.runOnIdle { assertEquals("$tab", CanvasSidebarMode.Pages, sidebar.mode) }
        }
    }

    @Test
    fun everyActionClosesTheSidebarFirstAndRunsOnce() {
        setSidebar()
        for (id in listOf("image", "pdf", "math-workspace", "export-pdf", "reading-mode")) {
            composeRule.runOnIdle { calls.clear() }
            openMenu()
            composeRule.onNodeWithTag("lava-menu-item:$id").performClick()
            composeRule.runOnIdle { assertEquals(listOf("close", id), calls) }
        }
        openMenu()
        composeRule.onAllNodesWithTag("lava-menu-item:add").assertCountEquals(0)
    }

    @Test
    fun aRunningActionShowsOnTheButtonAndCannotStartAgain() {
        actions = recordingActions().copy(pdfExportInFlight = true)
        setSidebar()
        composeRule.onNodeWithTag(AutomationTags.canvasActionMore).assert(
            SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
                composeRule.activity.getString(R.string.canvas_menu_exporting_pdf),
            ),
        )
        openMenu()
        composeRule.onNodeWithTag("lava-menu-item:export-pdf").assertIsNotEnabled()
        composeRule.onNodeWithTag("lava-menu-item:image").assertIsEnabled()
    }

    @Test
    fun renamingKeepsTheSidebarOpenAndRefusesABlankName() {
        setSidebar()
        openMenu()
        composeRule.onNodeWithTag("lava-menu-item:rename").performClick()
        val confirm = composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_rename))
        composeRule.onNode(hasSetTextAction()).performTextReplacement("  ")
        confirm.assertIsNotEnabled()
        composeRule.onNode(hasSetTextAction()).performTextReplacement(" Optics ")
        confirm.performClick()

        composeRule.runOnIdle { assertEquals(listOf("rename:Optics"), calls) }
        composeRule.onNodeWithTag(AutomationTags.canvasSidebarNoteTitle).assertTextEquals("Optics")
        composeRule.onAllNodesWithText(composeRule.activity.getString(R.string.home_rename_note)).assertCountEquals(0)
    }

    @Test
    fun theRenameDialogDoesNotComeBackAfterARestore() {
        val restoration = StateRestorationTester(composeRule)
        setSidebar(restoration::setContent)
        openMenu()
        composeRule.onNodeWithTag("lava-menu-item:rename").performClick()
        val title = composeRule.activity.getString(R.string.home_rename_note)
        composeRule.onAllNodesWithText(title).assertCountEquals(1)

        restoration.emulateSavedInstanceStateRestore()

        composeRule.onAllNodesWithText(title).assertCountEquals(0)
    }

    /** The card on a tablet, the sheet and the card on a phone; with a long name, large text and right to left. */
    @Test
    fun theHeaderFitsEverySidebarSizeAndLeavesRoomForTheList() {
        note = CanvasSidebarNote("Lecture notes on the electrodynamics of moving bodies, week 12", Color.Red)
        setSidebar()
        for ((area, toggle) in listOf(
            tablet to false, phoneSheet to false, phoneHalfSheet to false, phoneSideways to false,
            tablet to true, phoneSidewaysWithToggle to true,
        )) for (scale in listOf(1f, 1.8f)) for (layout in LayoutDirection.entries) {
            composeRule.runOnIdle {
                size = area
                withToggle = toggle
                fontScale = scale
                direction = layout
            }
            composeRule.waitForIdle()
            val case = "$area toggle $toggle font $scale $layout"
            val host = composeRule.onNodeWithTag("host").getBoundsInRoot()
            val more = composeRule.onNodeWithTag(AutomationTags.canvasActionMore).getBoundsInRoot()
            val branch = composeRule.onNodeWithTag(AutomationTags.canvasSidebarShowBranches).getBoundsInRoot()
            val title = composeRule.onNodeWithTag(AutomationTags.canvasSidebarNoteTitle).getBoundsInRoot()
            for ((name, bounds) in listOf("more" to more, "branch" to branch, "title" to title)) {
                assertTrue("$case $name leaves the sidebar", bounds.left >= host.left && bounds.right <= host.right)
            }
            assertTrue("$case more is ${more.right - more.left}", more.right - more.left >= 47.5.dp)
            assertTrue("$case the name is gone", title.right - title.left >= 40.dp)
            val oneRow = branch.top < title.bottom && branch.bottom > title.top
            val sideways = area == phoneSideways || area == phoneSidewaysWithToggle
            assertEquals(case, sideways, oneRow)
            if (toggle) {
                val button = composeRule.onNodeWithTag(AutomationTags.canvasActionToggleSidebar).getBoundsInRoot()
                assertEquals(case, 4f, (button.top - host.top).value, 0.5f)
                val inset = if (layout == LayoutDirection.Ltr) button.left - host.left else host.right - button.right
                assertEquals(case, 4f, inset.value, 0.5f)
                assertTrue("$case the name runs into the button", title.left >= button.right || title.right <= button.left)
            }
            val list = composeRule.onNodeWithText("pages-content").getBoundsInRoot()
            if (scale == 1f && sideways) assertTrue("$case list starts at ${list.top}", host.bottom - list.top >= 180.dp)
        }
    }

    /** The menu is the only way to insert, export and rename, so the page and the branch give way to it. */
    @Test
    fun theOneRowHeaderKeepsItsMenuAndTheNameWhateverTheBranchIsCalled() {
        pageNumber = 120
        pageCount = 240
        size = phoneSidewaysWithToggle
        withToggle = true
        setSidebar()
        for (branch in listOf("Main", "Worked solutions, second attempt")) for (scale in listOf(1f, 1.8f)) {
            composeRule.runOnIdle {
                branchName = branch
                fontScale = scale
            }
            composeRule.waitForIdle()
            val case = "$branch font $scale"
            val host = composeRule.onNodeWithTag("host").getBoundsInRoot()
            val more = composeRule.onNodeWithTag(AutomationTags.canvasActionMore).getBoundsInRoot()
            val title = composeRule.onNodeWithTag(AutomationTags.canvasSidebarNoteTitle).getBoundsInRoot()
            assertTrue("$case more is ${more.right - more.left}", more.right - more.left >= 47.5.dp)
            assertTrue("$case more leaves the sidebar", more.right <= host.right)
            assertTrue("$case the name has ${title.right - title.left}", title.right - title.left >= 60.dp)
            composeRule.onNodeWithTag(AutomationTags.canvasSidebarShowBranches).assertIsDisplayed()
        }
    }

    private fun openMenu() {
        composeRule.onNodeWithTag(AutomationTags.canvasActionMore).performClick()
        composeRule.waitForIdle()
    }

    private fun recordingActions() = CanvasNoteActions(
        onImportImage = { calls += "image" },
        onOpenPdfImport = { calls += "pdf" },
        onNavigateToMathPage = { calls += "math-workspace" },
        onOpenPdfExport = { calls += "export-pdf" },
        onEnterReading = { calls += "reading-mode" },
        onRename = { title ->
            calls += "rename:$title"
            note = note.copy(title = title)
        },
    )

    private fun setSidebar(setContent: (@Composable () -> Unit) -> Unit = composeRule::setContent) {
        setContent {
            LavaNoteTheme(SettingsUiState()) {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale),
                    LocalLayoutDirection provides direction,
                ) {
                    Box(Modifier.size(size).testTag("host")) {
                        CanvasSidebar(
                            mode = sidebar.mode,
                            onModeChange = { sidebar.mode = it },
                            notesContent = { Text("notes-content") },
                            pagesContent = { Text("pages-content") },
                            branchesContent = { Text("branches-content") },
                            showingBranches = sidebar.showingBranches,
                            onShowingBranchesChange = { sidebar.showingBranches = it },
                            header = { compact ->
                                CanvasSidebarHeader(
                                    note = note,
                                    currentPageNumber = pageNumber,
                                    pageCount = pageCount,
                                    branchName = branchName,
                                    onShowBranches = {
                                        sidebar.mode = CanvasSidebarMode.Pages
                                        sidebar.showingBranches = true
                                    },
                                    actions = actions,
                                    onCloseSidebar = { calls += "close" },
                                    compact = compact,
                                    besideToggle = withToggle,
                                )
                            },
                            pageRow = { CanvasSidebarPageRow(pageNumber, pageCount, branchName, onShowBranches = { sidebar.showingBranches = true }) },
                            toggle = if (withToggle) {
                                { CanvasSidebarToggle(sidebarVisible = true, onSidebarVisibleChange = {}, embedded = true) }
                            } else {
                                null
                            },
                        )
                    }
                }
            }
        }
        assertFalse(calls.contains("close"))
    }

    private companion object {
        val tablet = DpSize(320.dp, 690.dp)
        val phoneSheet = DpSize(384.dp, 748.dp)
        val phoneHalfSheet = DpSize(384.dp, 363.dp)
        val phoneSideways = DpSize(320.dp, 310.dp)

        /** The card starts 60dp higher when it holds the sidebar button. */
        val phoneSidewaysWithToggle = DpSize(320.dp, 385.dp)
    }
}
