package com.lavacrafter.notes.ui.design.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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

        composeRule.onNodeWithTag("lava-menu-item:leaf").performClick()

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
    fun destructiveLeafStillRequiresConfirmation() {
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
                            ),
                        ),
                    )
                }
            }
        }

        composeRule.onNodeWithTag("lava-menu-item:delete").performClick()
        composeRule.onNodeWithText("Confirm action").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(0, clicks) }
        composeRule.onNodeWithText("Delete").performClick()
        composeRule.runOnIdle { assertEquals(1, clicks) }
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
    }
}
