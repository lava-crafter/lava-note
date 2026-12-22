// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.FolderEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class FolderDialogsComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun folderAppearancePickerUsesAdaptiveIconGrid() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(modifier = Modifier.width(320.dp)) {
                    FolderAppearancePicker(
                        selectedIconName = "folder",
                        selectedIconColor = "#1976D2",
                        onIconSelected = {},
                        onColorSelected = {},
                    )
                }
            }
        }

        val folderBounds = composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(
                R.string.home_folder_icon_description,
                composeRule.activity.getString(R.string.home_folder_icon_folder),
            ),
        ).getUnclippedBoundsInRoot()
        val schoolBounds = composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(
                R.string.home_folder_icon_description,
                composeRule.activity.getString(R.string.home_folder_icon_school),
            ),
        ).getUnclippedBoundsInRoot()

        assertEquals(folderBounds.top.value, schoolBounds.top.value, 0.5f)
    }

    @Test
    fun sidebarLongPressShowsAllFolderActions() {
        var folderForOptions by mutableStateOf<FolderEntity?>(null)
        var folderForRename by mutableStateOf<FolderEntity?>(null)

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(modifier = Modifier.width(320.dp).fillMaxHeight()) {
                    FolderPane(
                        folders = basicFolders,
                        selectedFolderId = null,
                        collapsedFolderIds = emptySet(),
                        onCollapsedFolderIdsChange = {},
                        onFolderSelected = {},
                        onAddFolder = { _, _, _, _ -> },
                        onFolderLongClick = { folderForOptions = it },
                    )
                    folderForOptions?.let { folder ->
                        FolderOptionsDialog(
                            folder = folder,
                            duplicateInProgress = false,
                            onDismiss = { folderForOptions = null },
                            onRename = {
                                folderForRename = folder
                                folderForOptions = null
                            },
                            onChangeAppearance = {},
                            onMove = {},
                            onDuplicate = {},
                            onDelete = {},
                        )
                    }
                    folderForRename?.let { folder ->
                        FolderNameDialog(
                            folder = folder,
                            onDismiss = { folderForRename = null },
                            onConfirm = {},
                        )
                    }
                }
            }
        }

        scrollSidebarFoldersUntilDisplayed {
            composeRule.onNodeWithTag("folder-item:1").assertIsDisplayed()
        }
        composeRule.onNodeWithTag("folder-item:1").performTouchInput { longClick() }

        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_folder_options)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_rename))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_change_icon_color))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_move))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_duplicate))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_delete))
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_rename))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_rename_folder)).assertIsDisplayed()
    }

    @Test
    fun renameRequiresChangedValidFolderName() {
        var renamedTo: String? = null

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                FolderNameDialog(
                    folder = FolderEntity(id = 1, name = "Original"),
                    onDismiss = {},
                    onConfirm = { renamedTo = it },
                )
            }
        }

        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_rename)).assertIsNotEnabled()
        composeRule.onNodeWithText("Original").performTextReplacement("x".repeat(31))
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_name_code_points, 31, 30)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_rename)).assertIsNotEnabled()
        composeRule.onNodeWithText("x".repeat(31)).performTextReplacement("Renamed")
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_rename)).assertIsEnabled().performClick()

        composeRule.runOnIdle { assertEquals("Renamed", renamedTo) }
    }

    @Test
    fun appearanceDialogReturnsSelectedIconAndColor() {
        var result: Pair<String, String>? = null

        composeRule.setContent {
            val compactConfiguration = Configuration(LocalConfiguration.current).apply {
                screenHeightDp = 332
            }
            CompositionLocalProvider(LocalConfiguration provides compactConfiguration) {
                LavaNoteTheme(SettingsUiState()) {
                    FolderAppearanceDialog(
                        folder = FolderEntity(id = 1, name = "Folder"),
                        onDismiss = {},
                        onConfirm = { iconName, iconColor -> result = iconName to iconColor },
                    )
                }
            }
        }

        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(
                R.string.home_folder_icon_description,
                composeRule.activity.getString(R.string.home_folder_icon_psychology),
            ),
        ).performScrollTo().performClick()
        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.home_folder_color_description, "#7B1FA2"),
        ).performScrollTo().performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.common_save)).performClick()

        composeRule.runOnIdle { assertEquals("psychology" to "#7B1FA2", result) }
    }

    @Test
    fun compactFolderOptionsScrollsToDeleteAndKeepsBusyDuplicateDisabled() {
        var deleted = false

        composeRule.setContent {
            val compactConfiguration = Configuration(LocalConfiguration.current).apply {
                screenHeightDp = 332
            }
            CompositionLocalProvider(LocalConfiguration provides compactConfiguration) {
                LavaNoteTheme(SettingsUiState()) {
                    FolderOptionsDialog(
                        folder = FolderEntity(id = 1, name = "Folder"),
                        duplicateInProgress = true,
                        onDismiss = {},
                        onRename = {},
                        onChangeAppearance = {},
                        onMove = {},
                        onDuplicate = {},
                        onDelete = { deleted = true },
                    )
                }
            }
        }

        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_in_progress))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_duplicate))
            .performScrollTo()
            .assertIsNotEnabled()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_delete))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()

        composeRule.runOnIdle { assertTrue(deleted) }
    }

    @Test
    fun compactAddFolderDialogScrollsToAppearanceControlsAndCreatesFolder() {
        var addedName: String? = null
        var addedParentId: Long? = null
        var addedIconName: String? = null
        var addedIconColor: String? = null

        composeRule.setContent {
            val compactConfiguration = Configuration(LocalConfiguration.current).apply {
                screenHeightDp = 332
            }
            CompositionLocalProvider(LocalConfiguration provides compactConfiguration) {
                LavaNoteTheme(SettingsUiState()) {
                    Box(
                        modifier = Modifier
                            .width(320.dp)
                            .height(332.dp),
                    ) {
                        FolderPane(
                            folders = emptyList(),
                            selectedFolderId = null,
                            collapsedFolderIds = emptySet(),
                            onCollapsedFolderIdsChange = {},
                            onFolderSelected = {},
                            onAddFolder = { name, parentId, iconName, iconColor ->
                                addedName = name
                                addedParentId = parentId
                                addedIconName = iconName
                                addedIconColor = iconColor
                            },
                            onFolderLongClick = {},
                        )
                    }
                }
            }
        }

        // The compact folder pane owns a LazyColumn; its header is not composed
        // until that list scrolls. performScrollTo() cannot discover an absent lazy item.
        val addFolder = composeRule.activity.getString(R.string.home_add_folder)
        composeRule.onNodeWithTag(com.lavacrafter.notes.automation.AutomationTags.homeFolderList)
            .performScrollToNode(hasContentDescription(addFolder))
        composeRule.onNodeWithContentDescription(addFolder).performClick()
        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.home_folder_color_description, "#7B1FA2"),
        ).performScrollTo().performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_folder_name))
            .performScrollTo()
            .performTextInput("Added")
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_create))
            .assertIsDisplayed()
            .performClick()

        composeRule.runOnIdle {
            assertEquals("Added", addedName)
            assertEquals(null, addedParentId)
            assertEquals("folder", addedIconName)
            assertEquals("#7B1FA2", addedIconColor)
        }
    }

    @Test
    fun moveDialogOnlyShowsLegalTargets() {
        var movedTo: Long? = -1L
        var moveConfirmed = false
        val folders = deepMoveFolders()
        val source = folders.single { it.id == 10L }

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                MoveFolderDialog(
                    folder = source,
                    folders = folders,
                    onDismiss = {},
                    onConfirm = {
                        movedTo = it
                        moveConfirmed = true
                    },
                )
            }
        }

        composeRule.onAllNodesWithText("Source").assertCountEquals(0)
        composeRule.onAllNodesWithText("Source Child").assertCountEquals(0)
        composeRule.onNodeWithText("Allowed").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText("Allowed").performScrollTo().performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_move)).performClick()

        composeRule.runOnIdle {
            assertTrue(moveConfirmed)
            assertEquals(20L, movedTo)
        }
    }

    @Test
    fun duplicateActionIsDisabledWhileRunning() {
        var duplicateTriggered = false

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                FolderOptionsDialog(
                    folder = FolderEntity(id = 1, name = "Folder"),
                    duplicateInProgress = true,
                    onDismiss = {},
                    onRename = {},
                    onChangeAppearance = {},
                    onMove = {},
                    onDuplicate = { duplicateTriggered = true },
                    onDelete = {},
                )
            }
        }

        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_in_progress))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(
                R.string.home_action_description,
                composeRule.activity.getString(R.string.home_duplicate),
            ),
        ).performScrollTo().assertIsNotEnabled()
        composeRule.runOnIdle { assertFalse(duplicateTriggered) }
    }

    @Test
    fun deleteConfirmationExplainsRecursiveTrashBehavior() {
        var deleted = false

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                DeleteFolderConfirmationDialog(
                    folder = FolderEntity(id = 1, name = "Projects"),
                    onDismiss = {},
                    onConfirm = { deleted = true },
                )
            }
        }

        composeRule.onNodeWithText(
            composeRule.activity.getString(R.string.home_delete_folder_message),
        ).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_delete)).performClick()

        composeRule.runOnIdle { assertTrue(deleted) }
    }

    private fun deepMoveFolders(): List<FolderEntity> = buildList {
        add(FolderEntity(id = 10, name = "Source"))
        add(FolderEntity(id = 11, name = "Source Child", parentId = 10))
        add(FolderEntity(id = 20, name = "Allowed"))
        var parentId = 30L
        add(FolderEntity(id = parentId, name = "Deep 1"))
        for (level in 2..9) {
            val id = 29L + level
            add(FolderEntity(id = id, name = "Deep $level", parentId = parentId))
            parentId = id
        }
    }

    private fun scrollSidebarFoldersUntilDisplayed(assertTarget: () -> Unit) {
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

    private companion object {
        val basicFolders = listOf(
            FolderEntity(id = 1, name = "Root"),
            FolderEntity(id = 2, name = "Child", parentId = 1),
        )
    }
}
