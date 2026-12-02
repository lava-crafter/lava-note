// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LavaComponentsRobolectricTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun iconButton_clickInvokesCallbackUnderRobolectric() {
        var clicks = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                LavaIconButton(
                    onClick = { clicks++ },
                    contentDescription = "Add note",
                ) {}
            }
        }

        composeRule.onNodeWithContentDescription("Add note").performClick()

        composeRule.runOnIdle { assertEquals(1, clicks) }
    }

    @Test
    fun leafActionInvokesOnceAndDismisses() {
        var expanded by mutableStateOf(true)
        var clicks = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.size(320.dp)) {
                    LavaMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                        actions = listOf(
                            LavaContextAction("leaf", "Leaf", onClick = { clicks++ }),
                        ),
                    )
                }
            }
        }

        composeRule.onNodeWithTag("lava-menu-item:leaf", useUnmergedTree = true)
            .assertHasClickAction()
            .performClick()

        composeRule.runOnIdle {
            assertEquals(1, clicks)
            assertEquals(false, expanded)
        }
    }

    @Test
    fun submenuParentOpensChildWithoutInvokingParentAction() {
        var expanded by mutableStateOf(true)
        var parentClicks = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.size(320.dp)) {
                    LavaMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                        actions = listOf(
                            LavaContextAction(
                                id = "add",
                                label = "Add",
                                onClick = { parentClicks++ },
                                children = listOf(
                                    LavaContextAction("child", "Child", onClick = {}),
                                ),
                            ),
                        ),
                    )
                }
            }
        }

        composeRule.onNodeWithTag("lava-menu-item:add").performClick()
        composeRule.onNodeWithTag("lava-menu-item:add").assertIsDisplayed()
        composeRule.onNodeWithTag("lava-menu-item:child").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(0, parentClicks) }
    }

    @Test
    fun childSelectionInvokesOnceAndDismissesBothMenus() {
        var expanded by mutableStateOf(true)
        var childClicks = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.size(320.dp)) {
                    LavaMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                        actions = listOf(
                            LavaContextAction(
                                id = "add",
                                label = "Add",
                                onClick = {},
                                children = listOf(
                                    LavaContextAction("child", "Child", onClick = { childClicks++ }),
                                ),
                            ),
                        ),
                    )
                }
            }
        }

        composeRule.onNodeWithTag("lava-menu-item:add").performClick()
        composeRule.onNodeWithTag("lava-menu-item:child").performClick()

        composeRule.runOnIdle {
            assertEquals(1, childClicks)
            assertEquals(false, expanded)
        }
    }

    @Test
    fun destructiveWithoutConfirmationInvokesDirectly() {
        var expanded by mutableStateOf(true)
        var clicks = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.size(320.dp)) {
                    LavaMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                        actions = listOf(
                            LavaContextAction(
                                id = "delete",
                                label = "Delete",
                                onClick = { clicks++ },
                                destructive = true,
                                confirmation = null,
                            ),
                        ),
                    )
                }
            }
        }

        composeRule.onNodeWithTag("lava-menu-item:delete").performClick()
        composeRule.runOnIdle {
            assertEquals(1, clicks)
            assertEquals(false, expanded)
        }
    }

    @Test
    fun explicitConfirmationInvokesOnlyAfterConfirmAndOnlyOnce() {
        var expanded by mutableStateOf(true)
        var clicks = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.size(320.dp)) {
                    LavaMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                        actions = listOf(
                            LavaContextAction(
                                id = "delete",
                                label = "Delete",
                                onClick = { clicks++ },
                                destructive = true,
                                confirmation = LavaActionConfirmation(
                                    title = "Delete permanently?",
                                    message = "This cannot be undone.",
                                    confirmLabel = "Delete forever",
                                ),
                            ),
                        ),
                    )
                }
            }
        }

        composeRule.onNodeWithTag("lava-menu-item:delete").performClick()
        composeRule.onNodeWithText("Delete permanently?").assertIsDisplayed()
        composeRule.onNodeWithText("This cannot be undone.").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(0, clicks)
            assertEquals(false, expanded)
        }

        composeRule.onNodeWithText("Delete forever").performClick()
        composeRule.runOnIdle { assertEquals(1, clicks) }
    }

    @Test
    fun explicitConfirmationDismissDoesNotInvoke() {
        var expanded by mutableStateOf(true)
        var clicks = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.size(320.dp)) {
                    LavaMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                        actions = listOf(
                            LavaContextAction(
                                id = "delete",
                                label = "Delete",
                                onClick = { clicks++ },
                                confirmation = LavaActionConfirmation(
                                    title = "Delete permanently?",
                                    message = "This cannot be undone.",
                                    confirmLabel = "Delete forever",
                                ),
                            ),
                        ),
                    )
                }
            }
        }

        composeRule.onNodeWithTag("lava-menu-item:delete").performClick()
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.runOnIdle { assertEquals(0, clicks) }
    }

    @Test
    fun disabledItemHasNoEnabledClickAction() {
        var expanded by mutableStateOf(true)

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.size(320.dp)) {
                    LavaMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                        actions = listOf(
                            LavaContextAction(
                                id = "disabled",
                                label = "Disabled",
                                onClick = {},
                                enabled = false,
                            ),
                        ),
                    )
                }
            }
        }

        composeRule.onNodeWithTag("lava-menu-item:disabled", useUnmergedTree = true).assertIsNotEnabled()
    }

    @Test
    fun selectableItemKeepsSelectedSemanticsOnActionOwner() {
        var expanded by mutableStateOf(true)

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.size(320.dp)) {
                    LavaMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                        actions = listOf(
                            LavaContextAction(
                                id = "selected",
                                label = "Selected",
                                onClick = {},
                                selectable = true,
                                selected = true,
                            ),
                        ),
                    )
                }
            }
        }

        composeRule.onNodeWithTag("lava-menu-item:selected", useUnmergedTree = true)
            .assertIsSelected()
            .assertHasClickAction()
    }

    @Test
    fun submenuPublishesStableHookAndExpandedState() {
        var expanded by mutableStateOf(true)

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.size(320.dp)) {
                    LavaMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                        actions = listOf(
                            LavaContextAction(
                                id = "add",
                                label = "Add",
                                onClick = {},
                                children = listOf(LavaContextAction("child", "Child", onClick = {})),
                            ),
                        ),
                    )
                }
            }
        }

        composeRule.onNodeWithTag("lava-menu-item:add")
            .assert(
                SemanticsMatcher("has stable submenu hook") { node ->
                    node.config.contains(LavaSubmenuIdKey) &&
                    node.config[LavaSubmenuIdKey] == "lava-submenu:add"
                },
            )
            .assert(
                SemanticsMatcher("has localized collapsed state") { node ->
                        node.config.contains(SemanticsProperties.StateDescription) &&
                        node.config[SemanticsProperties.StateDescription] ==
                        RuntimeEnvironment.getApplication().getString(R.string.lava_menu_submenu_collapsed)
                },
            )
        composeRule.onAllNodesWithTag("lava-menu-item:add", useUnmergedTree = true).assertCountEquals(1)
        composeRule.onAllNodes(
            SemanticsMatcher("submenu parent has one actionable owner") { node ->
                node.config.contains(LavaMenuItemIdKey) &&
                    node.config[LavaMenuItemIdKey] == "lava-menu-item:add" &&
                    node.config.contains(SemanticsActions.OnClick)
            },
            useUnmergedTree = true,
        ).assertCountEquals(1)

        composeRule.onNodeWithTag("lava-menu-item:add", useUnmergedTree = true)
            .assertHasClickAction()
            .performClick()
        composeRule.onNodeWithTag("lava-menu-item:add", useUnmergedTree = true)
            .assert(
                SemanticsMatcher("has localized expanded state") { node ->
                    node.config[SemanticsProperties.StateDescription] ==
                        RuntimeEnvironment.getApplication().getString(R.string.lava_menu_submenu_expanded)
                },
            )
        composeRule.onAllNodesWithTag("lava-menu-item:child", useUnmergedTree = true).assertCountEquals(1)
        composeRule.onNodeWithTag("lava-menu-item:child", useUnmergedTree = true).assertHasClickAction()
        composeRule.onAllNodes(
            SemanticsMatcher("submenu child has one actionable owner") { node ->
                node.config.contains(LavaMenuItemIdKey) &&
                    node.config[LavaMenuItemIdKey] == "lava-menu-item:child" &&
                    node.config.contains(SemanticsActions.OnClick)
            },
            useUnmergedTree = true,
        ).assertCountEquals(1)
    }
}
