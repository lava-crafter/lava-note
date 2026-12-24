// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.library.TRASH_FOLDER_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The home library's folder pane, the same in the drawer, the floating pane and the permanent pane. */
class FolderPaneComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun homeFolderDestinationIsSelectedAndInvokesItsSyntheticScope() {
        var selectedFolderId: Long? = null

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(modifier = Modifier.width(320.dp).fillMaxHeight()) {
                    Pane(
                        folders = emptyList(),
                        selectedFolderId = HOME_FOLDER_ID,
                        onFolderSelected = { selectedFolderId = it },
                    )
                }
            }
        }

        composeRule.onNodeWithTag(AutomationTags.homeFolder)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
            .performClick()
        composeRule.runOnIdle { assertEquals(HOME_FOLDER_ID, selectedFolderId) }
    }

    @Test
    fun expandedTreeTogglesDescendantsWithoutSelectingFolder() {
        var selectedFolderId: Long? = null

        setSidebarContent(
            onFolderSelected = { selectedFolderId = it },
        )

        scrollFoldersUntilDisplayed { composeRule.onNodeWithText("Root A").assertIsDisplayed() }
        scrollFoldersUntilDisplayed { composeRule.onNodeWithText("Child A").assertIsDisplayed() }
        scrollFoldersUntilDisplayed { composeRule.onNodeWithText("Grandchild").assertIsDisplayed() }
        scrollFoldersUntilDisplayed { composeRule.onNodeWithText("Root B").assertIsDisplayed() }

        scrollFoldersToStart()
        scrollFoldersUntilDisplayed {
            composeRule.onNodeWithContentDescription("Collapse Root A").assertIsDisplayed()
        }
        composeRule.onNodeWithContentDescription("Collapse Root A").performClick()

        composeRule.onAllNodesWithText("Child A").assertCountEquals(0)
        composeRule.onAllNodesWithText("Grandchild").assertCountEquals(0)
        scrollFoldersUntilDisplayed { composeRule.onNodeWithText("Root B").assertIsDisplayed() }
        composeRule.runOnIdle { assertNull(selectedFolderId) }

        scrollFoldersToStart()
        scrollFoldersUntilDisplayed {
            composeRule.onNodeWithContentDescription("Expand Root A").assertIsDisplayed()
        }
        composeRule.onNodeWithContentDescription("Expand Root A").performClick()
        scrollFoldersUntilDisplayed {
            composeRule.onNodeWithTag(AutomationTags.folderItem(2L)).assertIsDisplayed()
        }
        composeRule.onNodeWithTag(AutomationTags.folderItem(2L)).performClick()

        composeRule.runOnIdle { assertEquals(2L, selectedFolderId) }
    }

    @Test
    fun longPressInvokesFolderActionWithoutOrdinaryClick() {
        var selectedFolderId: Long? = null
        var longPressedFolderId: Long? = null

        setSidebarContent(
            onFolderSelected = { selectedFolderId = it },
            folderActions = { folder -> listOf(LavaContextAction("rename", "Rename", { longPressedFolderId = folder.id })) },
        )

        scrollFoldersUntilDisplayed {
            composeRule.onNodeWithTag(AutomationTags.folderItem(1L)).assertIsDisplayed()
        }
        composeRule.onNodeWithTag(AutomationTags.folderItem(1L)).performTouchInput { longClick() }
        composeRule.onNodeWithTag("lava-menu-item:rename").performClick()

        composeRule.runOnIdle {
            assertNull(selectedFolderId)
            assertEquals(1L, longPressedFolderId)
        }
    }

    @Test
    fun libraryPlacesAreInThePaneAndSelectTheirScopes() {
        var selectedFolderId: Long? = HOME_FOLDER_ID
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(modifier = Modifier.width(320.dp).fillMaxHeight()) {
                    Pane(folders = testFolders, selectedFolderId = TRASH_FOLDER_ID, onFolderSelected = { selectedFolderId = it }, showAllNotes = true)
                }
            }
        }
        composeRule.onNodeWithTag("home-scope-trash")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        composeRule.onNodeWithTag(AutomationTags.homeAllNotes).assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertNull(selectedFolderId) }
        composeRule.onNodeWithTag("home-scope-trash").performClick()
        composeRule.runOnIdle { assertEquals(TRASH_FOLDER_ID, selectedFolderId) }
        // Recent, Tasks and Settings are top-level destinations, not places in the pane.
        composeRule.onAllNodesWithText(composeRule.activity.getString(R.string.home_recent)).assertCountEquals(0)
        composeRule.onAllNodesWithText(composeRule.activity.getString(R.string.settings_title)).assertCountEquals(0)
    }

    @Test
    fun compactHeightScrollsPlacesWithTheFolders() {
        var selectedFolderId: Long? = HOME_FOLDER_ID

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(
                    modifier = Modifier
                        .width(320.dp)
                        .height(332.dp),
                ) {
                    Pane(
                        folders = compactFolders,
                        selectedFolderId = null,
                        onFolderSelected = { selectedFolderId = it },
                    )
                }
            }
        }

        val allNotes = composeRule.onNodeWithTag(AutomationTags.homeAllNotes)
        allNotes.assertIsDisplayed().assertHasClickAction()
        assertTrue(
            "Places must retain a 48dp interaction target",
            allNotes.getUnclippedBoundsInRoot().let { bounds -> bounds.bottom - bounds.top >= 48.dp },
        )
        allNotes.performClick()
        composeRule.runOnIdle { assertNull(selectedFolderId) }

        val folderScroll = composeRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
            useUnmergedTree = true,
        )
        folderScroll.performSemanticsAction(SemanticsActions.ScrollBy) { action ->
            action(0f, 10_000f)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AutomationTags.folderItem(109L))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.runOnIdle { assertEquals(109L, selectedFolderId) }
        composeRule.onNodeWithTag("home-scope-trash").performScrollTo().assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(TRASH_FOLDER_ID, selectedFolderId) }
    }

    /** The pane with its tree state held here, as HomeSidebar holds it. */
    @androidx.compose.runtime.Composable
    private fun Pane(
        folders: List<FolderEntity>,
        selectedFolderId: Long?,
        onFolderSelected: (Long?) -> Unit,
        folderActions: @androidx.compose.runtime.Composable (FolderEntity) -> List<LavaContextAction> = { emptyList() },
        showAllNotes: Boolean = false,
    ) {
        var expanded by androidx.compose.runtime.remember { mutableStateOf(folders.mapTo(hashSetOf()) { it.id }.toSet()) }
        FolderPane(
            folders = folders,
            selectedFolderId = selectedFolderId,
            expandedFolderIds = expanded,
            onFolderExpandedChange = { id, open -> expanded = if (open) expanded + id else expanded - id },
            onFolderSelected = onFolderSelected,
            folderActions = folderActions,
            showAllNotes = showAllNotes,
        )
    }

    private fun setSidebarContent(
        onFolderSelected: (Long?) -> Unit,
        folderActions: @androidx.compose.runtime.Composable (FolderEntity) -> List<LavaContextAction> = { emptyList() },
    ) {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(modifier = Modifier.width(320.dp).fillMaxHeight()) {
                    Pane(
                        folders = testFolders,
                        selectedFolderId = null,
                        onFolderSelected = onFolderSelected,
                        folderActions = folderActions,
                    )
                }
            }
        }
    }

    private fun scrollFoldersUntilDisplayed(assertTarget: () -> Unit) {
        val folderScroll = composeRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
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

    private fun scrollFoldersToStart() {
        val folderScroll = composeRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
            useUnmergedTree = true,
        )
        folderScroll.performSemanticsAction(SemanticsActions.ScrollBy) { action ->
            action(0f, -10_000f)
        }
        composeRule.waitForIdle()
    }

    private companion object {
        val testFolders = listOf(
            FolderEntity(id = 1, name = "Root A"),
            FolderEntity(id = 2, name = "Child A", parentId = 1),
            FolderEntity(id = 3, name = "Grandchild", parentId = 2),
            FolderEntity(id = 4, name = "Root B"),
        )
        val compactFolders = buildList {
            add(FolderEntity(id = 101L, name = "Compact root"))
            var parentId = 101L
            for (level in 1..8) {
                val id = 100L + level + 1L
                add(FolderEntity(id = id, name = "Deep $level", parentId = parentId))
                parentId = id
            }
        }
    }
}
