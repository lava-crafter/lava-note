// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design.component

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.ColorFamily
import com.lavacrafter.notes.data.UiShapeProfile
import com.lavacrafter.notes.ui.design.LavaTheme
import com.lavacrafter.notes.ui.design.lavaColorScheme
import com.lavacrafter.notes.ui.design.lavaThemeProfile
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class LavaComponentsComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun iconButtonExposesDescriptionAndClickAction() {
        var clicks = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                LavaIconButton(
                    onClick = { clicks++ },
                    contentDescription = "Add note",
                ) {
                    androidx.compose.material3.Icon(Icons.Default.Add, contentDescription = null)
                }
            }
        }

        composeRule.onNodeWithContentDescription("Add note")
            .assertHasClickAction()
            .performClick()

        composeRule.runOnIdle { assertEquals(1, clicks) }
    }

    @Test
    fun selectedIconButtonExposesSelectedSemanticsAndContainerState() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                LavaSelectableIconButton(
                    selected = true,
                    onClick = {},
                    contentDescription = "Selected tool",
                ) {
                    androidx.compose.material3.Icon(Icons.Default.Check, contentDescription = null)
                }
            }
        }

        composeRule.onNodeWithContentDescription("Selected tool")
            .assertIsSelected()
            .assertHasClickAction()
    }

    @Test
    fun selectedIconButtonKeepsItsHitTargetWhenItsVisualsAreInset() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                    LavaSelectableIconButton(
                        selected = true,
                        onClick = {},
                        contentDescription = "Inset selected tool",
                        minimumSize = 48.dp,
                        visualInset = 6.dp,
                ) {
                    androidx.compose.material3.Icon(
                        Icons.Default.Check,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp).testTag("inset-selected-icon"),
                    )
                }
            }
        }

        val buttonBounds = composeRule.onNodeWithContentDescription("Inset selected tool")
            .assertIsSelected()
            .getUnclippedBoundsInRoot()
        val iconBounds = composeRule.onNodeWithTag("inset-selected-icon", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()

        assertEquals(48f, (buttonBounds.right - buttonBounds.left).value, 0.5f)
        assertEquals(48f, (buttonBounds.bottom - buttonBounds.top).value, 0.5f)
        assertEquals(20f, (iconBounds.right - iconBounds.left).value, 0.5f)
        assertEquals(20f, (iconBounds.bottom - iconBounds.top).value, 0.5f)
    }

    @Test
    fun overflowAndLongClickUseTheSameContextActionModel() {
        var archiveCount = 0
        val actions = listOf(
            LavaContextAction(
                id = "archive",
                label = "Archive",
                onClick = { archiveCount++ },
            ),
        )

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                LavaContextActions(
                    actions = actions,
                    modifier = Modifier
                        .width(240.dp)
                        .height(80.dp)
                        .testTag("context-host"),
                ) {
                    androidx.compose.material3.Text("Entry")
                }
            }
        }

        composeRule.onNodeWithContentDescription("More actions").performClick()
        composeRule.onNodeWithTag("lava-context-menu-overflow").assertIsDisplayed()
        composeRule.onNodeWithText("Archive").assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(1, archiveCount) }

        composeRule.onNodeWithTag("context-host").performTouchInput { longClick() }
        composeRule.onNodeWithTag("lava-context-menu-long-press").assertIsDisplayed()
        composeRule.onNodeWithText("Archive").assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(2, archiveCount) }
    }

    @Test
    fun outsideClickDismissesSubmenuHierarchy() {
        var expanded by mutableStateOf(true)

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .testTag("outside")
                            .clickable {},
                    )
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
                                        LavaContextAction("child", "Child", onClick = {}),
                                    ),
                                ),
                            ),
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("lava-menu-item:add").performClick()
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        // Keep the tap in the app content area; the display's final pixels can belong to the
        // navigation bar and therefore never reach the popup window.
        device.click(device.displayWidth - 8, device.displayHeight / 2)
        composeRule.waitForIdle()

        composeRule.runOnIdle { assertEquals(false, expanded) }
    }

    @Test
    fun tooltipPublishesStableAnchorSemantics() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                LavaTooltip(text = "Add note", modifier = Modifier.testTag("tooltip-anchor")) {
                    LavaIconButton(
                        onClick = {},
                        contentDescription = "Add note",
                    ) {
                        androidx.compose.material3.Icon(Icons.Default.Add, contentDescription = null)
                    }
                }
            }
        }

        composeRule.onNodeWithTag("tooltip-anchor")
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher("has Lava tooltip text") { node ->
                    node.config.contains(LavaTooltipTextKey) &&
                        node.config[LavaTooltipTextKey] == "Add note"
                },
            )
        composeRule.onNodeWithContentDescription("Add note").assertHasClickAction()
    }

    @Test
    fun segmentedSelectorExposesSelectionAndUpdatesIt() {
        var selected by mutableStateOf("grid")

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                LavaSegmentedSelector(
                    options = listOf(
                        LavaSegment(value = "grid", label = "Grid"),
                        LavaSegment(value = "details", label = "Details"),
                    ),
                    selected = selected,
                    onSelectionChange = { selected = it },
                )
            }
        }

        composeRule.onNodeWithContentDescription("Grid").assertIsSelected()
        composeRule.onNodeWithContentDescription("Details")
            .assertIsNotSelected()
            .performClick()

        composeRule.runOnIdle {
            assertEquals("details", selected)
        }
        composeRule.onNodeWithContentDescription("Details").assertIsSelected()
    }

    @Test
    fun segmentedSelectorOptionModifierTargetsTheActionOwner() {
        var selected by mutableStateOf("expressive")

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                LavaSegmentedSelector(
                    options = listOf(
                        LavaSegment(value = "expressive", label = "Expressive"),
                        LavaSegment(value = "square", label = "Square"),
                    ),
                    selected = selected,
                    onSelectionChange = { selected = it },
                    optionModifier = { value -> Modifier.testTag("settings-option-$value") },
                )
            }
        }

        composeRule.onNodeWithTag("settings-option-square")
            .performClick()

        composeRule.runOnIdle { assertEquals("square", selected) }
    }

    @Test
    fun expressiveAndSquareProfilesKeepActionsReachable() {
        var profile by mutableStateOf(UiShapeProfile.EXPRESSIVE)
        var clicks = 0

        composeRule.setContent {
            LavaTheme(
                colorScheme = lavaColorScheme(isDark = false, family = ColorFamily.ORANGE),
                profile = lavaThemeProfile(profile),
            ) {
                LavaSelectableIconButton(
                    selected = true,
                    onClick = { clicks++ },
                    contentDescription = "View mode",
                ) {
                    androidx.compose.material3.Icon(Icons.Default.Check, contentDescription = null)
                }
            }
        }

        composeRule.onNodeWithContentDescription("View mode").performClick()
        composeRule.runOnIdle { profile = UiShapeProfile.SQUARE }
        composeRule.onNodeWithContentDescription("View mode")
            .assertIsSelected()
            .performClick()

        composeRule.runOnIdle { assertEquals(2, clicks) }
    }

    @Test
    fun navigationItemIsASelectableTabWithItsLabelAndA48dpTarget() {
        var selected by mutableStateOf(false)
        var clicks = 0
        composeRule.setContent {
            LavaTheme(
                colorScheme = lavaColorScheme(isDark = false, family = ColorFamily.ORANGE),
                profile = lavaThemeProfile(UiShapeProfile.SQUARE),
            ) {
                LavaNavigationItem(
                    selected = selected,
                    onClick = { clicks++; selected = true },
                    icon = Icons.Default.Check,
                    label = "Tasks",
                    modifier = Modifier.testTag("nav-item"),
                )
            }
        }
        val item = composeRule.onNodeWithTag("nav-item")
            .assertIsNotSelected()
            .assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab))
            .assert(androidx.compose.ui.test.hasText("Tasks"))
        val bounds = item.getUnclippedBoundsInRoot()
        assertEquals(true, bounds.bottom - bounds.top >= 48.dp && bounds.right - bounds.left >= 48.dp)
        item.performClick()
        composeRule.onNodeWithTag("nav-item").assertIsSelected()
        composeRule.runOnIdle { assertEquals(1, clicks) }
    }
}
