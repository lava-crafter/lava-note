// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.rightClick
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a tap does in the folder tree, and which rows it shows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1200dp-h800dp-mdpi")
class FolderPaneRobolectricTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var selected by mutableStateOf<Long?>(HOME_FOLDER_ID)
    private var expanded by mutableStateOf<Set<Long>?>(emptySet())
    private val opened = mutableListOf<Long?>()
    private val renamed = mutableListOf<Long>()
    private val tree = listOf(
        FolderEntity(id = 1, name = "Root A"),
        FolderEntity(id = 2, name = "Child", parentId = 1),
        FolderEntity(id = 3, name = "Root B"),
    )

    @Test
    fun aTapOpensAndExpandsAndASecondTapOnlyCollapses() {
        showPane(tree)
        assertListed(1, 3)

        row(1).performClick()
        assertListed(1, 2, 3)
        assertEquals(listOf<Long?>(1L), opened)

        row(1).performClick()
        assertListed(1, 3)
        row(1).performClick()
        assertListed(1, 2, 3)
        assertEquals("the open folder is not opened again", listOf<Long?>(1L), opened)
    }

    @Test
    fun openingAnExpandedFolderLeavesItExpanded() {
        expanded = setOf(1)
        showPane(tree)
        row(1).performClick()
        assertListed(1, 2, 3)
    }

    @Test
    fun theArrowOnlyExpandsAndALongPressOnlyAsksForTheActions() {
        showPane(tree)
        compose.onNodeWithContentDescription("Expand Root A").performClick()
        assertListed(1, 2, 3)
        row(3).performTouchInput { longClick() }
        compose.waitForIdle()
        assertEquals(emptyList<Long?>(), opened)
        compose.onNodeWithTag("lava-menu-header", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("lava-menu-item:rename").performClick()
        assertEquals(listOf(3L), renamed)
        val arrow = compose.onNodeWithContentDescription("Collapse Root A").getUnclippedBoundsInRoot()
        assertTrue("$arrow", arrow.right - arrow.left >= 48.dp && arrow.bottom - arrow.top >= 48.dp)
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test
    fun theMenuOpensWithoutTouchToo() {
        showPane(tree)
        fun closeMenu() {
            compose.onNodeWithTag("lava-menu-item:rename").performClick()
            compose.waitForIdle()
        }
        row(1).performMouseInput { rightClick() }
        closeMenu()
        row(1).requestFocus()
        row(1).performKeyInput { pressKey(Key.Menu) }
        closeMenu()
        row(1).performSemanticsAction(SemanticsActions.OnLongClick)
        closeMenu()
        assertEquals(listOf(1L, 1L, 1L), renamed)
        assertEquals(emptyList<Long?>(), opened)
    }

    @Test
    fun aFolderOpenedElsewhereIsScrolledIntoViewOnceItsRowIsThere() {
        showPane((1L..40L).map { FolderEntity(id = it, name = "Folder ${100 + it}") } + FolderEntity(id = 50, name = "Deep", parentId = 40))
        compose.onAllNodesWithTag(AutomationTags.folderItem(50)).assertCountEquals(0)

        compose.runOnIdle { selected = 50 }
        compose.waitForIdle()
        compose.runOnIdle { expanded = setOf(40) }
        compose.waitForIdle()
        row(50).assertIsDisplayed()

        // Collapsing the folder above it stays possible.
        compose.onNodeWithContentDescription("Collapse Folder 140").performClick()
        compose.onAllNodesWithTag(AutomationTags.folderItem(50)).assertCountEquals(0)
    }

    @Test
    fun theOpenFolderIsScrolledIntoViewOnlyWhenTheExpandedFoldersAreRead() {
        expanded = null
        selected = 50
        showPane(
            listOf(FolderEntity(id = 1, name = "A")) + (2L..40L).map { FolderEntity(id = it, name = "Sub ${100 + it}", parentId = 1) } +
                FolderEntity(id = 50, name = "B"),
        )
        compose.waitForIdle()
        compose.runOnIdle { expanded = setOf(1) }
        compose.waitForIdle()
        row(50).assertIsDisplayed()
    }

    @Test
    fun aTapOnTheOpenFolderWithoutSubfoldersIsReportedSoTheDrawerCanClose() {
        selected = 3
        showPane(tree)
        row(3).performClick()
        compose.runOnIdle { assertEquals(listOf<Long?>(3L), opened) }
    }

    @Test
    fun theMenuButtonShowsThePaneBeforeItsSettingIsRead() {
        val asked = mutableListOf<Boolean>()
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                HomeSidebar(
                    folders = tree, selectedFolderId = HOME_FOLDER_ID, windowClass = LavaWindowClass(LavaWindowWidthClass.EXPANDED),
                    expandedFolderIds = null, onFolderExpandedChange = { _, _ -> },
                    paneShown = null, onPaneShownChange = { asked += it },
                    onFolderSelected = {},
                ) { toggle -> Button(onClick = { toggle?.invoke() }) { Text("Toggle") } }
            }
        }
        compose.onNodeWithText("Toggle").performClick()
        compose.runOnIdle { assertEquals(listOf(true), asked) }
    }

    @Test
    fun aRowCutOffAtTheEdgeMovesOnlyIntoViewWhenItIsTapped() {
        showPane((1L..40L).map { FolderEntity(id = it, name = "Folder ${100 + it}") })
        val list = compose.onNodeWithTag(AutomationTags.homeFolderList)
        // Half a row up, so that a row is cut off at both ends.
        list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 5 * 48f + 24f) }
        compose.waitForIdle()
        val bounds = list.getUnclippedBoundsInRoot()
        fun top(id: Long) = row(id).getUnclippedBoundsInRoot().top
        val last = (1L..40L).last { id ->
            compose.onAllNodesWithTag(AutomationTags.folderItem(id)).fetchSemanticsNodes().isNotEmpty() && top(id) < bounds.bottom
        }
        val before = top(last)
        assertTrue("cut off", before + 48.dp > bounds.bottom)
        row(last).performTouchInput { click(topCenter) }
        compose.waitForIdle()
        assertEquals((bounds.bottom - 48.dp).value, top(last).value, 1f)

        row(6).performTouchInput { click(bottomCenter) }
        compose.waitForIdle()
        assertEquals(bounds.top.value, top(6).value, 1f)
    }

    @Test
    fun thePaneScrollsToAnOpenFolderOnceAndKeepsItsPlaceWhileHidden() {
        val folders = listOf(FolderEntity(id = 1, name = "A")) + (2L..40L).map { FolderEntity(id = it, name = "Sub ${100 + it}", parentId = 1) }
        var shown by mutableStateOf(true)
        var opening by mutableStateOf(1)
        expanded = setOf(1)
        selected = 40
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                HomeSidebar(
                    folders = folders, selectedFolderId = selected, windowClass = LavaWindowClass(LavaWindowWidthClass.EXPANDED),
                    expandedFolderIds = expanded, onFolderExpandedChange = { _, _ -> },
                    paneShown = shown, onPaneShownChange = {}, onFolderSelected = {},
                    opening = opening,
                ) {}
            }
        }
        fun reopen() {
            compose.runOnIdle { shown = false }
            compose.waitForIdle()
            compose.runOnIdle { shown = true }
            compose.waitForIdle()
        }
        compose.waitForIdle()
        row(40).assertIsDisplayed()
        reopen()
        row(40).assertIsDisplayed()

        // Collapsed, hidden, shown and expanded again: the list stays with the folder that was expanded.
        compose.runOnIdle { expanded = emptySet() }
        reopen()
        compose.runOnIdle { expanded = setOf(1) }
        compose.waitForIdle()
        row(1).assertIsDisplayed()

        // Opened again, even while the pane was hidden, it is scrolled to again.
        compose.runOnIdle { shown = false }
        compose.waitForIdle()
        compose.runOnIdle { opening++ }
        compose.waitForIdle()
        compose.runOnIdle { shown = true }
        compose.waitForIdle()
        row(40).assertIsDisplayed()
    }

    @Test
    fun aShorterPaneShowsTheOpenFolderAndAtItsTopThePlaces() {
        val folders = (1L..20L).map { FolderEntity(id = it, name = "Folder ${100 + it}") }
        var height by mutableStateOf(900.dp)
        var keyboard by mutableStateOf(0.dp)
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                val window = object : WindowInfo {
                    override val isWindowFocused = true
                    override val containerSize = IntSize(1200, height.value.toInt())
                }
                CompositionLocalProvider(LocalWindowInfo provides window) { Box(Modifier.requiredHeight(height - keyboard)) {
                    HomeSidebar(
                        folders = folders, selectedFolderId = selected,
                        // As a phone that is turned: a drawer, then a pane.
                        windowClass = LavaWindowClass(if (height > 480.dp) LavaWindowWidthClass.COMPACT else LavaWindowWidthClass.EXPANDED),
                        expandedFolderIds = emptySet(), onFolderExpandedChange = { _, _ -> },
                        paneShown = true, onPaneShownChange = {}, onFolderSelected = {},
                    ) {}
                } }
            }
        }
        fun turn(to: Dp) {
            compose.runOnIdle { height = to }
            compose.waitForIdle()
        }
        turn(400.dp)
        compose.onNodeWithTag(AutomationTags.homeFolder).assertIsDisplayed()
        turn(900.dp)
        compose.runOnIdle { selected = 12 }
        compose.waitForIdle()
        turn(400.dp)
        row(12).assertIsDisplayed()

        // The keyboard takes room too, but the list stays where the user scrolled it.
        compose.onNodeWithTag(AutomationTags.homeFolderList).performScrollToIndex(0)
        compose.runOnIdle { keyboard = 100.dp }
        compose.waitForIdle()
        compose.onNodeWithTag(AutomationTags.homeFolder).assertIsDisplayed()
        compose.runOnIdle { keyboard = 0.dp }
        compose.waitForIdle()
        compose.onNodeWithTag(AutomationTags.homeFolder).assertIsDisplayed()
    }

    @Test
    fun aRestoredPaneShowsTheOpenFolderOnceTheExpandedFoldersAreRead() {
        val folders = listOf(FolderEntity(id = 1, name = "A")) + (2L..40L).map { FolderEntity(id = it, name = "Sub ${100 + it}", parentId = 1) }
        expanded = setOf(1)
        selected = 40
        val restoration = StateRestorationTester(compose)
        restoration.setContent { TestPane(folders) }
        compose.waitForIdle()
        row(40).assertIsDisplayed()
        // Nothing is read yet when the process starts again.
        compose.runOnIdle { expanded = null }
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.runOnIdle { expanded = setOf(1) }
        compose.waitForIdle()
        row(40).assertIsDisplayed()
    }

    @Test
    fun aRestartWhileThePaneIsClosedForgetsWhichFolderItWasScrolledTo() {
        val folders = (1L..60L).map { FolderEntity(id = it, name = "Folder ${100 + it}") }
        var shown by mutableStateOf(true)
        selected = 50
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            LavaNoteTheme(SettingsUiState()) {
                HomeSidebar(
                    folders = folders, selectedFolderId = selected, windowClass = LavaWindowClass(LavaWindowWidthClass.EXPANDED),
                    expandedFolderIds = expanded, onFolderExpandedChange = { _, _ -> },
                    paneShown = shown, onPaneShownChange = {}, onFolderSelected = {}, opening = 1,
                ) {}
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag(AutomationTags.homeFolderList).performScrollToIndex(0)
        compose.runOnIdle { shown = false }
        compose.waitForIdle()
        compose.runOnIdle { expanded = null }
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        // The first folder opened now has the number that the one before the restart had.
        compose.runOnIdle { expanded = emptySet(); shown = true }
        compose.waitForIdle()
        row(50).assertIsDisplayed()
    }

    @Test
    fun aScrollCutShortByHidingThePaneIsMadeWhenItIsBack() {
        val folders = (1L..60L).map { FolderEntity(id = it, name = "Folder ${100 + it}") }
        var shown by mutableStateOf(true)
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                val position = rememberFolderTreePosition(true)
                if (shown) TestPane(folders, position)
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { selected = 60 }
        repeat(6) { compose.mainClock.advanceTimeByFrame() }
        compose.onAllNodesWithTag(AutomationTags.folderItem(60)).assertCountEquals(0)
        compose.runOnUiThread { shown = false }
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        compose.mainClock.autoAdvance = true
        compose.runOnIdle { shown = true }
        compose.waitForIdle()
        row(60).assertIsDisplayed()
    }

    @Test
    fun aWideWindowHidesAndShowsThePane() {
        var shown by mutableStateOf<Boolean?>(null)
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                HomeSidebar(
                    folders = tree, selectedFolderId = HOME_FOLDER_ID, windowClass = LavaWindowClass(LavaWindowWidthClass.EXPANDED),
                    expandedFolderIds = emptySet(), onFolderExpandedChange = { _, _ -> },
                    paneShown = shown, onPaneShownChange = { shown = it },
                    onFolderSelected = {},
                ) { toggle -> Button(onClick = { toggle?.invoke() }) { Text("Toggle") } }
            }
        }
        fun assertPanes(count: Int) = compose.onAllNodesWithTag("home-folder-pane").assertCountEquals(count)
        assertPanes(0)
        compose.runOnIdle { shown = true }
        assertPanes(1)
        compose.onNodeWithText("Toggle").performClick()
        assertPanes(0)
        assertEquals(false, shown)
        compose.onNodeWithText("Toggle").performClick()
        assertPanes(1)
    }

    private fun row(id: Long) = compose.onNodeWithTag(AutomationTags.folderItem(id))

    private fun assertListed(vararg ids: Long) {
        compose.waitForIdle()
        tree.forEach { compose.onAllNodesWithTag(AutomationTags.folderItem(it.id)).assertCountEquals(if (it.id in ids) 1 else 0) }
    }

    private fun showPane(folders: List<FolderEntity>) = compose.setContent { LavaNoteTheme(SettingsUiState()) { TestPane(folders) } }

    @Composable
    private fun TestPane(folders: List<FolderEntity>, position: FolderTreePosition = rememberFolderTreePosition(expanded != null)) = Box(Modifier.fillMaxSize()) {
        FolderPane(
            folders = folders,
            selectedFolderId = selected,
            expandedFolderIds = expanded,
            onFolderExpandedChange = { id, open -> expanded = expanded.orEmpty().let { if (open) it + id else it - id } },
            onFolderSelected = { opened += it; selected = it },
            folderActions = { folder -> listOf(LavaContextAction("rename", "Rename", { renamed += folder.id })) },
            modifier = Modifier.width(260.dp).height(600.dp),
            position = position,
        )
    }
}
