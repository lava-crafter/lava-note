// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HomeSidebarComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun expandedLayoutShowsAPermanentFolderPaneWithTheLibraryPlaces() {
        var selectedFolderId: Long? = 42L

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Sidebar(
                    folders = testFolders,
                    selectedFolderId = selectedFolderId,
                    windowClass = LavaWindowClass(LavaWindowWidthClass.EXPANDED),
                    onFolderSelected = { selectedFolderId = it },
                ) {
                    Text("Library content")
                }
            }
        }

        // All Notes is listed only when its setting is on.
        composeRule.onAllNodesWithTag(AutomationTags.homeAllNotes).assertCountEquals(0)
        clickTaggedAction(AutomationTags.folderItem(7L))
        composeRule.onNodeWithTag("home-scope-trash").assertIsDisplayed()
        // Settings, Tasks and Recent belong to the app's navigation, outside this screen.
        composeRule.onAllNodesWithText(composeRule.activity.getString(R.string.settings_title)).assertCountEquals(0)
        composeRule.onAllNodesWithText(composeRule.activity.getString(R.string.home_recent)).assertCountEquals(0)

        composeRule.runOnIdle { assertEquals(7L, selectedFolderId) }
    }

    @Test
    fun paneShowsHomeFolderSelected() {
        var selectedFolderId: Long? = null

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Sidebar(
                    folders = testFolders,
                    selectedFolderId = HOME_FOLDER_ID,
                    windowClass = LavaWindowClass(LavaWindowWidthClass.EXPANDED),
                    onFolderSelected = { selectedFolderId = it },
                ) {
                    Text("Library content")
                }
            }
        }

        composeRule.onNodeWithTag(AutomationTags.homeFolder)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        clickTaggedAction(AutomationTags.homeFolder)
        composeRule.runOnIdle { assertEquals(HOME_FOLDER_ID, selectedFolderId) }
    }

    @Test
    fun mediumLayoutTogglesAFloatingFolderPane() {
        var selectedFolderId: Long? = null

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(
                    modifier = Modifier
                        .requiredWidth(500.dp)
                        .height(400.dp)
                        .testTag("medium-sidebar-host"),
                ) {
                    Sidebar(
                        folders = testFolders,
                        selectedFolderId = null,
                        windowClass = LavaWindowClass(LavaWindowWidthClass.MEDIUM),
                    onFolderSelected = { selectedFolderId = it },
                    ) { onToggleFolderPane ->
                        Button(onClick = { onToggleFolderPane?.invoke() }) {
                            Text("Toggle folders")
                        }
                    }
                }
            }
        }

        composeRule.onAllNodesWithText("Root").assertCountEquals(0)
        composeRule.onAllNodesWithTag(AutomationTags.homeFolder).assertCountEquals(0)

        composeRule.onNodeWithText("Toggle folders").performClick()
        clickTaggedAction(AutomationTags.homeFolder)
        composeRule.runOnIdle { assertEquals(HOME_FOLDER_ID, selectedFolderId) }
        composeRule.onNodeWithText("Root").assertIsDisplayed()
        composeRule.onNodeWithTag("home-folder-pane-scrim").assertIsDisplayed()
        val paneBounds = composeRule.onNodeWithTag("home-folder-pane").getUnclippedBoundsInRoot()
        val hostBounds = composeRule.onNodeWithTag("medium-sidebar-host").getUnclippedBoundsInRoot()
        assertTrue("folder pane must stay within available content", paneBounds.right <= hostBounds.right)
        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.home_collapse_folder, "Root"),
        ).performClick()
        composeRule.onAllNodesWithText("Child").assertCountEquals(0)

        composeRule.onNodeWithTag("home-folder-pane-scrim").performTouchInput {
            click(Offset(right - 4f, centerY))
        }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("home-folder-pane-scrim", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun compactLayoutPutsTheFolderPaneInADrawer() {
        var selectedFolderId: Long? = null

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Sidebar(
                    folders = testFolders,
                    selectedFolderId = selectedFolderId,
                    windowClass = LavaWindowClass(LavaWindowWidthClass.COMPACT),
                    onFolderSelected = { selectedFolderId = it },
                ) { onOpenNavigation ->
                    Button(onClick = { onOpenNavigation?.invoke() }) {
                        Text("Open navigation")
                    }
                }
            }
        }

        composeRule.onNodeWithText("Open navigation").performClick()
        composeRule.onNodeWithTag(AutomationTags.homeFolder).assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(HOME_FOLDER_ID, selectedFolderId) }

        composeRule.onNodeWithText("Open navigation").performClick()
        scrollDrawerFoldersUntilDisplayed { composeRule.onNodeWithText("Root").assertIsDisplayed() }
        clickTaggedAction(AutomationTags.folderItem(7L))
        composeRule.runOnIdle { assertEquals(7L, selectedFolderId) }
    }

    @Test
    fun compactModalDrawerKeepsFolderLongPressReachableAtSmallHeight() {
        var longPressedFolderId: Long? = null

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(
                    modifier = Modifier
                        .width(360.dp)
                        .height(332.dp),
                ) {
                    Sidebar(
                        folders = testFolders,
                        selectedFolderId = null,
                        windowClass = LavaWindowClass(LavaWindowWidthClass.COMPACT),
                        onFolderSelected = {},
                        folderActions = { folder -> listOf(LavaContextAction("rename", "Rename", { longPressedFolderId = folder.id })) },
                    ) { onOpenNavigation ->
                        Button(onClick = { onOpenNavigation?.invoke() }) {
                            Text("Open navigation")
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithText("Open navigation").performClick()
        scrollDrawerFoldersUntilDisplayed {
            composeRule.onNodeWithTag(AutomationTags.folderItem(8L)).assertIsDisplayed()
        }
        composeRule.onNodeWithTag(AutomationTags.folderItem(8L))
            .assertIsDisplayed()
            .performTouchInput { longClick() }
        composeRule.onNodeWithTag("lava-menu-item:rename").performClick()

        composeRule.runOnIdle { assertEquals(8L, longPressedFolderId) }
    }

    /** The sidebar with the tree's state held here, as the view model holds it; Root starts expanded. */
    @androidx.compose.runtime.Composable
    private fun Sidebar(
        folders: List<FolderEntity>,
        selectedFolderId: Long?,
        windowClass: LavaWindowClass,
        onFolderSelected: (Long?) -> Unit,
        folderActions: @androidx.compose.runtime.Composable (FolderEntity) -> List<LavaContextAction> = { emptyList() },
        content: @androidx.compose.runtime.Composable (onToggleSidebar: (() -> Unit)?) -> Unit,
    ) {
        val expanded = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(setOf(7L)) }
        val shown = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(true) }
        HomeSidebar(
            folders = folders,
            selectedFolderId = selectedFolderId,
            windowClass = windowClass,
            expandedFolderIds = expanded.value,
            onFolderExpandedChange = { id, open -> expanded.value = if (open) expanded.value + id else expanded.value - id },
            paneShown = shown.value,
            onPaneShownChange = { shown.value = it },
            onFolderSelected = onFolderSelected,
            folderActions = folderActions,
            content = content,
        )
    }

    private fun scrollDrawerFoldersUntilDisplayed(assertTarget: () -> Unit) {
        val folderScroll = composeRule.onNodeWithTag(
            AutomationTags.homeFolderList,
            useUnmergedTree = true,
        )
        val distancePx = with(composeRule.density) { 48.dp.toPx() }
        for (step in 0 until 8) {
            try {
                assertTarget()
                return
            } catch (_: AssertionError) {
                folderScroll.performSemanticsAction(SemanticsActions.ScrollBy) { action ->
                    action(0f, distancePx)
                }
                composeRule.waitForIdle()
            }
        }
        assertTarget()
    }

    private fun clickTaggedAction(tag: String) {
        composeRule.onNodeWithTag(tag)
            .assertHasClickAction()
            .performSemanticsAction(SemanticsActions.OnClick) { action ->
                assertTrue("$tag should invoke its click action", action())
            }
        composeRule.waitForIdle()
    }

    private companion object {
        val testFolders = listOf(
            FolderEntity(id = 7L, name = "Root"),
            FolderEntity(id = 8L, name = "Child", parentId = 7L),
        )
    }
}
