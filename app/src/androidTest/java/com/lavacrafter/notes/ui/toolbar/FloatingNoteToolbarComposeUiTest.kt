package com.lavacrafter.notes.ui.toolbar

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.ToolbarDockPolicy
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class FloatingNoteToolbarComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun dragCommitsPositionOnlyOnceAtGestureEnd() {
        var commitCount = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    FloatingNoteToolbar(
                        config = ToolbarLayoutConfig(
                            visibleActions = listOf(ToolbarAction.PEN),
                            position = ToolbarPosition(x = 0f, y = 0f),
                        ),
                        dockPolicy = ToolbarDockPolicy.DISABLED,
                        onConfigChanged = { commitCount += 1 },
                        moveToolbarContentDescription = "Move toolbar",
                        modifier = Modifier.testTag("floating-toolbar"),
                    ) {
                        Box(Modifier.size(48.dp))
                    }
                }
            }
        }

        composeRule.onNodeWithTag("floating-toolbar").performTouchInput {
            down(center)
            moveBy(Offset(240f, 0f), delayMillis = 300L)
            up()
        }

        composeRule.runOnIdle { assertEquals(1, commitCount) }
    }

    @Test
    fun dockedToolbarExposesMoveActionAndEdgeDrivenOrientation() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    FloatingNoteToolbar(
                        config = ToolbarLayoutConfig(
                            orientation = ToolbarOrientation.HORIZONTAL,
                            visibleActions = listOf(ToolbarAction.PEN),
                            dockEdge = ToolbarDockEdge.LEFT,
                        ),
                        dockPolicy = ToolbarDockPolicy.AUTO_EDGE,
                        onConfigChanged = {},
                        moveToolbarContentDescription = "Move toolbar",
                        modifier = Modifier.testTag("docked-toolbar"),
                    ) {
                        Box(Modifier.size(48.dp))
                    }
                }
            }
        }

        composeRule.onNodeWithContentDescription("Move toolbar").assertExists()
        val semantics = composeRule.onNodeWithTag("docked-toolbar").fetchSemanticsNode().config
        assertEquals(ToolbarDockEdge.LEFT.name, semantics[ToolbarDockEdgeSemanticsKey])
        assertEquals(ToolbarOrientation.VERTICAL.name, semantics[ToolbarOrientationSemanticsKey])
    }

    @Test
    fun inwardToolbarDragUndocksAndRestoresFloatingOrientation() {
        var committed: ToolbarLayoutConfig? = null
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    FloatingNoteToolbar(
                        config = ToolbarLayoutConfig(
                            orientation = ToolbarOrientation.VERTICAL,
                            visibleActions = listOf(ToolbarAction.PEN),
                            dockEdge = ToolbarDockEdge.TOP,
                        ),
                        dockPolicy = ToolbarDockPolicy.AUTO_EDGE,
                        onConfigChanged = { committed = it },
                        moveToolbarContentDescription = "Move toolbar",
                        modifier = Modifier.testTag("docked-toolbar"),
                    ) {
                        Box(Modifier.size(48.dp))
                    }
                }
            }
        }

        composeRule.onNodeWithTag("docked-toolbar").performTouchInput {
            down(center)
            moveBy(Offset(0f, 240f), delayMillis = 300L)
            up()
        }

        composeRule.runOnIdle {
            assertEquals(ToolbarDockEdge.NONE, committed?.dockEdge)
            assertEquals(ToolbarOrientation.VERTICAL, committed?.orientation)
        }
    }

    @Test
    fun toolbarSurfaceIsFocusableAndKeyboardReachable() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    FloatingNoteToolbar(
                        config = ToolbarLayoutConfig(
                            visibleActions = listOf(ToolbarAction.PEN),
                            position = ToolbarPosition(x = 0.5f, y = 0.5f),
                        ),
                        dockPolicy = ToolbarDockPolicy.DISABLED,
                        onConfigChanged = {},
                        moveToolbarContentDescription = "Move toolbar",
                        modifier = Modifier.testTag("floating-toolbar"),
                    ) {
                        Box(Modifier.size(48.dp))
                    }
                }
            }
        }

        composeRule.onNodeWithTag("floating-toolbar")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Focused))
            .assertExists()
    }

    @Test
    fun directDragFromPenAndUndoCancelsClickButTapAndTinyMovementClickOnce() {
        var penClickCount = 0
        var undoClickCount = 0
        var configCommitCount = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    FloatingNoteToolbar(
                        config = ToolbarLayoutConfig(
                            visibleActions = listOf(ToolbarAction.PEN, ToolbarAction.UNDO),
                            position = ToolbarPosition(x = 0f, y = 0f),
                        ),
                        dockPolicy = ToolbarDockPolicy.DISABLED,
                        onConfigChanged = { configCommitCount += 1 },
                        moveToolbarContentDescription = "Move toolbar",
                        modifier = Modifier.testTag("floating-toolbar"),
                    ) { action ->
                        Box(
                            Modifier
                                .size(48.dp)
                                .testTag("toolbar-action-${action.name}")
                                .clickable {
                                    when (action) {
                                        ToolbarAction.PEN -> penClickCount += 1
                                        ToolbarAction.UNDO -> undoClickCount += 1
                                        else -> error("Unexpected test action: $action")
                                    }
                                },
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("toolbar-action-PEN").performTouchInput {
            down(center)
            moveBy(Offset(1f, 1f))
            up()
        }
        composeRule.runOnIdle { assertEquals(1, penClickCount) }

        composeRule.onNodeWithTag("toolbar-action-PEN").performTouchInput {
            down(center)
            moveBy(Offset(240f, 0f), delayMillis = 300L)
            up()
        }
        composeRule.runOnIdle {
            assertEquals(1, penClickCount)
            assertEquals(1, configCommitCount)
        }

        composeRule.onNodeWithTag("toolbar-action-UNDO").performTouchInput {
            down(center)
            up()
        }
        composeRule.runOnIdle { assertEquals(1, undoClickCount) }

        composeRule.onNodeWithTag("toolbar-action-UNDO").performTouchInput {
            down(center)
            moveBy(Offset(240f, 0f), delayMillis = 300L)
            up()
        }
        composeRule.runOnIdle {
            assertEquals(1, undoClickCount)
            assertEquals(2, configCommitCount)
        }
    }
}
