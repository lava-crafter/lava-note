// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design.component

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.ui.design.LavaInteraction
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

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
    fun disabledIconButtonDimsItsContent() {
        var themeColor = Color.Unspecified
        var enabledColor = Color.Unspecified
        var disabledColor = Color.Unspecified

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                themeColor = MaterialTheme.colorScheme.onSurface
                Row {
                    LavaIconButton(onClick = {}, contentDescription = "Undo") {
                        enabledColor = LocalContentColor.current
                    }
                    LavaIconButton(onClick = {}, contentDescription = "Redo", enabled = false) {
                        disabledColor = LocalContentColor.current
                    }
                }
            }
        }

        composeRule.onNodeWithContentDescription("Redo").assertIsNotEnabled()
        composeRule.runOnIdle {
            assertEquals(themeColor, enabledColor)
            assertEquals(themeColor.copy(alpha = LavaInteraction.defaults.disabledContentAlpha), disabledColor)
        }
    }

    @Test
    fun lavaButtonClickInvokesCallback() {
        var clicks = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                LavaButton(onClick = { clicks++ }) { Text("Save") }
            }
        }

        composeRule.onNodeWithText("Save").assertIsEnabled().performClick()

        composeRule.runOnIdle { assertEquals(1, clicks) }
    }

    @Test
    fun disabledLavaButtonIgnoresClicksAndDimsItsContent() {
        var clicks = 0
        var themeColor = Color.Unspecified
        var disabledColor = Color.Unspecified

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                themeColor = MaterialTheme.colorScheme.onSurface
                LavaButton(onClick = { clicks++ }, enabled = false) {
                    disabledColor = LocalContentColor.current
                    Text("Save")
                }
            }
        }

        composeRule.onNodeWithText("Save").assertIsNotEnabled().performClick()

        composeRule.runOnIdle {
            assertEquals(0, clicks)
            assertEquals(themeColor.copy(alpha = LavaInteraction.defaults.disabledContentAlpha), disabledColor)
        }
    }

    @Test
    fun destructiveLavaButtonUsesErrorColours() {
        var onError = Color.Unspecified
        var error = Color.Unspecified
        val contentColors = mutableMapOf<LavaButtonStyle, Color>()

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                onError = MaterialTheme.colorScheme.onError
                error = MaterialTheme.colorScheme.error
                Row {
                    LavaButtonStyle.entries.forEach { style ->
                        LavaButton(onClick = {}, style = style, destructive = true) {
                            contentColors[style] = LocalContentColor.current
                            Text(style.name)
                        }
                    }
                }
            }
        }

        composeRule.runOnIdle {
            assertEquals(onError, contentColors[LavaButtonStyle.Filled])
            assertEquals(error, contentColors[LavaButtonStyle.Tonal])
            assertEquals(error, contentColors[LavaButtonStyle.Outlined])
            assertEquals(error, contentColors[LavaButtonStyle.Text])
        }
    }

    @Test
    fun everyLavaButtonStyleIsAButtonNamedByItsText() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Row {
                    LavaButtonStyle.entries.forEach { style ->
                        LavaButton(onClick = {}, style = style) { Text(style.name) }
                    }
                }
            }
        }

        LavaButtonStyle.entries.forEach { style ->
            composeRule.onNodeWithText(style.name)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assertHasClickAction()
        }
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

    @Test
    fun selectableSubmenuChildPublishesSelection() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.size(320.dp)) {
                    LavaMenu(
                        expanded = true,
                        onDismissRequest = {},
                        actions = listOf(
                            LavaContextAction(
                                id = "grouped",
                                label = "Grouped",
                                onClick = {},
                                children = listOf(
                                    LavaContextAction("a", "A", onClick = {}, selectable = true, selected = true),
                                    LavaContextAction("b", "B", onClick = {}, selectable = true),
                                ),
                            ),
                        ),
                    )
                }
            }
        }

        composeRule.onNodeWithTag("lava-menu-item:grouped").performClick()
        composeRule.onNodeWithTag("lava-menu-item:a").assertIsSelected()
        composeRule.onNodeWithTag("lava-menu-item:b").assertIsNotSelected()
    }

    @Test
    fun backClosesOnlyTheSubmenuThenTheMenu() {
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

        composeRule.onNodeWithTag("lava-menu-item:add").performClick()
        pressBackInWindowOf("lava-menu-item:child")
        composeRule.onNodeWithTag("lava-menu-item:child").assertDoesNotExist()
        composeRule.onNodeWithTag("lava-menu-item:add").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(true, expanded) }

        pressBackInWindowOf("lava-menu-item:add")
        composeRule.runOnIdle { assertEquals(false, expanded) }
    }

    @Test
    fun tapOutsideSubmenuClosesTheWholeMenu() {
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

        composeRule.onNodeWithTag("lava-menu-item:add").performClick()
        val root = composeRule.onNodeWithTag("lava-menu-item:child").fetchSemanticsNode().root as ViewRootForTest
        fun touchOutside(action: Int) {
            composeRule.runOnIdle {
                val event = MotionEvent.obtain(0L, 0L, action, -10f, -10f, 0)
                root.view.rootView.dispatchTouchEvent(event)
                event.recycle()
            }
        }

        // A back swipe starts as an outside touch that the system then cancels.
        touchOutside(MotionEvent.ACTION_DOWN)
        touchOutside(MotionEvent.ACTION_CANCEL)
        composeRule.onNodeWithTag("lava-menu-item:child").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(true, expanded) }

        touchOutside(MotionEvent.ACTION_DOWN)
        touchOutside(MotionEvent.ACTION_UP)
        composeRule.runOnIdle { assertEquals(false, expanded) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun plainAndSelectableRowsShareABackground() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.size(320.dp)) {
                    LavaMenu(
                        expanded = true,
                        onDismissRequest = {},
                        actions = listOf(
                            LavaContextAction("first", "A", onClick = {}, selectable = true, selected = true),
                            LavaContextAction("selectable", "B", onClick = {}, selectable = true),
                            LavaContextAction("plain", "C", onClick = {}),
                            LavaContextAction("last", "D", onClick = {}),
                        ),
                    )
                }
            }
        }

        // Draw the popup window itself: rows can be transparent over the menu surface.
        fun background(tag: String): Int {
            val node = composeRule.onNodeWithTag(tag).fetchSemanticsNode()
            return composeRule.runOnIdle {
                val view = (node.root as ViewRootForTest).view
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bitmap))
                val bounds = node.boundsInRoot
                bitmap.getPixel((bounds.left + bounds.width * 0.75f).toInt(), bounds.center.y.toInt())
            }
        }
        assertEquals(background("lava-menu-item:selectable"), background("lava-menu-item:plain"))
    }

    /** Sends Back to the window that shows [tag], as the system does for the focused popup. */
    private fun pressBackInWindowOf(tag: String) {
        val root = composeRule.onNodeWithTag(tag).fetchSemanticsNode().root as ViewRootForTest
        composeRule.runOnIdle {
            val window = root.view.rootView
            window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        }
        composeRule.waitForIdle()
    }
}
