// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.toolbar

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Brush
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.ToolbarDockPolicy
import com.lavacrafter.notes.canvas.ui.ToolButtonWithMenu
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class FloatingNoteToolbarComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun longPressDragCommitsPositionOnlyOnceAtGestureEnd() {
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
            advanceEventTime(700L)
            moveBy(Offset(240f, 0f))
            up()
        }

        composeRule.runOnIdle { assertEquals(1, commitCount) }
    }

    @Test
    fun tapDoesNotEnterDragging() {
        var clickCount = 0
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    FloatingNoteToolbar(
                        config = ToolbarLayoutConfig(visibleActions = listOf(ToolbarAction.PEN)),
                        dockPolicy = ToolbarDockPolicy.DISABLED,
                        onConfigChanged = {},
                        moveToolbarContentDescription = "Move toolbar",
                        modifier = Modifier.testTag("floating-toolbar"),
                    ) {
                        Box(
                            Modifier
                                .size(48.dp)
                                .testTag("toolbar-action-PEN")
                                .clickable { clickCount += 1 },
                        )
                    }
                }
            }
        }

        val toolbar = composeRule.onNodeWithTag("floating-toolbar")
        composeRule.onNodeWithTag("toolbar-action-PEN").performClick()

        composeRule.runOnIdle { assertEquals(1, clickCount) }
        assertFalse(toolbar.fetchSemanticsNode().config[ToolbarDraggingSemanticsKey])
    }

    @Test
    fun longPressTransitionsToDraggingAndEndRestoresIdle() {
        var dragStartCount = 0
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    FloatingNoteToolbar(
                        config = ToolbarLayoutConfig(visibleActions = listOf(ToolbarAction.PEN)),
                        dockPolicy = ToolbarDockPolicy.DISABLED,
                        onConfigChanged = {},
                        moveToolbarContentDescription = "Move toolbar",
                        onDragStarted = { dragStartCount += 1 },
                        modifier = Modifier.testTag("floating-toolbar"),
                    ) {
                        Box(
                            Modifier
                                .size(48.dp)
                                .testTag("toolbar-action-PEN"),
                        )
                    }
                }
            }
        }

        val toolbar = composeRule.onNodeWithTag("floating-toolbar")
        composeRule.onNodeWithTag("toolbar-action-PEN").performTouchInput {
            down(center)
            advanceEventTime(700L)
            moveBy(Offset(120f, 0f))
            up()
        }

        composeRule.runOnIdle {
            assertEquals(1, dragStartCount)
        }
        assertFalse(toolbar.fetchSemanticsNode().config[ToolbarDraggingSemanticsKey])
    }

    @Test
    fun dragCancelRestoresIdle() {
        var dragStartCount = 0
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    FloatingNoteToolbar(
                        config = ToolbarLayoutConfig(visibleActions = listOf(ToolbarAction.PEN)),
                        dockPolicy = ToolbarDockPolicy.DISABLED,
                        onConfigChanged = {},
                        moveToolbarContentDescription = "Move toolbar",
                        onDragStarted = { dragStartCount += 1 },
                        modifier = Modifier.testTag("floating-toolbar"),
                    ) {
                        Box(
                            Modifier
                                .size(48.dp)
                                .testTag("toolbar-action-PEN"),
                        )
                    }
                }
            }
        }

        val toolbar = composeRule.onNodeWithTag("floating-toolbar")
        composeRule.onNodeWithTag("toolbar-action-PEN").performTouchInput {
            down(center)
            advanceEventTime(700L)
            moveBy(Offset(120f, 0f))
            cancel()
        }

        composeRule.runOnIdle {
            assertEquals(1, dragStartCount)
        }
        assertFalse(toolbar.fetchSemanticsNode().config[ToolbarDraggingSemanticsKey])
    }

    @Test
    fun longPressDragCancelsChildAction() {
        var clickCount = 0
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    FloatingNoteToolbar(
                        config = ToolbarLayoutConfig(visibleActions = listOf(ToolbarAction.PEN)),
                        dockPolicy = ToolbarDockPolicy.DISABLED,
                        onConfigChanged = {},
                        moveToolbarContentDescription = "Move toolbar",
                        modifier = Modifier.testTag("floating-toolbar"),
                    ) {
                        Box(
                            Modifier
                                .size(48.dp)
                                .testTag("toolbar-action-PEN")
                                .clickable { clickCount += 1 },
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("toolbar-action-PEN").performTouchInput {
            down(center)
            advanceEventTime(700L)
            moveBy(Offset(120f, 0f))
            up()
        }

        composeRule.runOnIdle { assertEquals(0, clickCount) }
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
    fun dockedToolbarUsesTheSharedFortyEightDpCrossAxis() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    FloatingNoteToolbar(
                        config = ToolbarLayoutConfig(
                            visibleActions = listOf(ToolbarAction.PEN),
                            dockEdge = ToolbarDockEdge.TOP,
                        ),
                        dockPolicy = ToolbarDockPolicy.AUTO_EDGE,
                        onConfigChanged = {},
                        moveToolbarContentDescription = "Move toolbar",
                        modifier = Modifier.testTag("docked-toolbar"),
                    ) {
                        Box(Modifier.size(36.dp))
                    }
                }
            }
        }

        val bounds = composeRule.onNodeWithTag("docked-toolbar").getUnclippedBoundsInRoot()
        assertEquals(
            resolveToolbarMetrics(ToolbarLayoutConfig()).dockedRegionThickness.value,
            bounds.bottom.value - bounds.top.value,
            0.5f,
        )
    }

    @Test
    fun horizontalDockReservesBothEdgeControlRegions() {
        var toolbarBounds: androidx.compose.ui.geometry.Rect? = null

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.requiredWidth(320.dp).fillMaxHeight()) {
                    FloatingNoteToolbar(
                        config = ToolbarLayoutConfig(
                            visibleActions = listOf(ToolbarAction.PEN),
                            dockEdge = ToolbarDockEdge.TOP,
                        ),
                        dockPolicy = ToolbarDockPolicy.AUTO_EDGE,
                        onConfigChanged = {},
                        moveToolbarContentDescription = "Move toolbar",
                        horizontalDockLeadingInset = 48.dp,
                        horizontalDockTrailingInset = 48.dp,
                        onBoundsChanged = { toolbarBounds = it },
                        modifier = Modifier.testTag("docked-toolbar"),
                    ) {
                        Row {
                            repeat(5) { index ->
                                Box(
                                    Modifier
                                        .size(metrics.actionSlotSize)
                                        .testTag("docked-action-$index"),
                                )
                            }
                        }
                    }
                    Box(Modifier.align(Alignment.TopStart).size(48.dp).testTag("sidebar-toggle"))
                    Box(Modifier.align(Alignment.TopEnd).size(48.dp).testTag("more-menu"))
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.runOnIdle { requireNotNull(toolbarBounds) }
        val toolbar = requireNotNull(toolbarBounds)
        val toolbarLeft = with(composeRule.density) { toolbar.left.toDp().value }
        val toolbarRight = with(composeRule.density) { toolbar.right.toDp().value }
        val sidebar = composeRule.onNodeWithTag("sidebar-toggle").getUnclippedBoundsInRoot()
        val more = composeRule.onNodeWithTag("more-menu").getUnclippedBoundsInRoot()

        assertTrue(
            "toolbar left=$toolbarLeft, sidebar right=${sidebar.right.value}",
            toolbarLeft >= sidebar.right.value,
        )
        assertTrue(
            "toolbar right=$toolbarRight, more left=${more.left.value}",
            toolbarRight <= more.left.value,
        )
    }

    @Test
    fun dockedInwardLongPressDragUndocksAndCommitsOnce() {
        var committed: ToolbarLayoutConfig? = null
        var commitCount = 0
        var dragStartCount = 0
        var toolbarBounds: androidx.compose.ui.geometry.Rect? = null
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
                        onConfigChanged = {
                            committed = it
                            commitCount += 1
                        },
                        onDragStarted = { dragStartCount += 1 },
                        onBoundsChanged = { toolbarBounds = it },
                        moveToolbarContentDescription = "Move toolbar",
                        modifier = Modifier.testTag("docked-toolbar"),
                    ) {
                        Box(Modifier.size(48.dp))
                    }
                }
            }
        }

        var dragStart = Offset.Zero
        composeRule.runOnIdle { dragStart = requireNotNull(toolbarBounds).center }
        composeRule.onRoot().performTouchInput {
            down(dragStart)
            advanceEventTime(700L)
            moveBy(Offset(0f, 200.dp.toPx()))
            advanceEventTime(32L)
            moveBy(Offset(60.dp.toPx(), 100.dp.toPx()))
            up()
        }

        composeRule.runOnIdle {
            assertEquals(1, dragStartCount)
            assertEquals(1, commitCount)
            assertEquals(ToolbarDockEdge.NONE, committed?.dockEdge)
            assertEquals(ToolbarOrientation.VERTICAL, committed?.orientation)
        }
        val semantics = composeRule.onNodeWithTag("docked-toolbar").fetchSemanticsNode().config
        assertEquals(ToolbarDockEdge.NONE.name, semantics[ToolbarDockEdgeSemanticsKey])
    }

    @Test
    fun childActionRemainsFocusableAndClickable() {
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
                        Box(
                            Modifier
                                .size(48.dp)
                                .testTag("toolbar-action-PEN")
                                .clickable {},
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("toolbar-action-PEN")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Focused))
            .assertHasClickAction()
            .assertExists()
    }

    @Test
    fun tapAndTinyMovementClickOnceWithoutMovingToolbar() {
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
                    ) {
                        Row {
                            Box(
                                Modifier
                                    .size(48.dp)
                                    .testTag("toolbar-action-PEN")
                                    .clickable { penClickCount += 1 },
                            )
                            Box(
                                Modifier
                                    .size(48.dp)
                                    .testTag("toolbar-action-UNDO")
                                    .clickable { undoClickCount += 1 },
                            )
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithTag("toolbar-action-PEN").performTouchInput {
            down(center)
            up()
        }
        composeRule.runOnIdle {
            assertEquals(1, penClickCount)
            assertEquals(0, configCommitCount)
        }

        composeRule.onNodeWithTag("toolbar-action-UNDO").performTouchInput {
            down(center)
            moveBy(Offset(1f, 1f))
            up()
        }
        composeRule.runOnIdle {
            assertEquals(1, undoClickCount)
            assertEquals(0, configCommitCount)
        }
    }

    @Test
    fun fastSwipeBeforeLongPressDoesNotMoveToolbar() {
        var penClickCount = 0
        var configCommitCount = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    FloatingNoteToolbar(
                        config = ToolbarLayoutConfig(
                            visibleActions = listOf(ToolbarAction.PEN),
                            position = ToolbarPosition(x = 0f, y = 0f),
                        ),
                        dockPolicy = ToolbarDockPolicy.DISABLED,
                        onConfigChanged = { configCommitCount += 1 },
                        moveToolbarContentDescription = "Move toolbar",
                        modifier = Modifier.testTag("floating-toolbar"),
                    ) {
                        Box(
                            Modifier
                                .size(48.dp)
                                .testTag("toolbar-action-PEN")
                                .clickable { penClickCount += 1 },
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("toolbar-action-PEN").performTouchInput {
            down(center)
            moveBy(Offset(240f, 0f))
            up()
        }
        composeRule.runOnIdle {
            assertEquals(0, penClickCount)
            assertEquals(0, configCommitCount)
        }
    }

    @Test
    fun longPressDragFromPenAndUndoCancelsActionsAndCommitsOnceEach() {
        var penClickCount = 0
        var undoClickCount = 0
        var configCommitCount = 0
        var dragStartCount = 0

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
                        onDragStarted = { dragStartCount += 1 },
                        modifier = Modifier.testTag("floating-toolbar"),
                    ) {
                        Row {
                            Box(
                                Modifier
                                    .size(48.dp)
                                    .testTag("toolbar-action-PEN")
                                    .clickable { penClickCount += 1 },
                            )
                            Box(
                                Modifier
                                    .size(48.dp)
                                    .testTag("toolbar-action-UNDO")
                                    .clickable { undoClickCount += 1 },
                            )
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithTag("toolbar-action-PEN").performTouchInput {
            down(center)
            advanceEventTime(700L)
            moveBy(Offset(120f, 0f))
            up()
        }
        composeRule.runOnIdle {
            assertEquals(0, penClickCount)
            assertEquals(1, dragStartCount)
            assertEquals(1, configCommitCount)
        }

        composeRule.onNodeWithTag("toolbar-action-UNDO").performTouchInput {
            down(center)
            advanceEventTime(700L)
            moveBy(Offset(120f, 0f))
            up()
        }
        composeRule.runOnIdle {
            assertEquals(0, undoClickCount)
            assertEquals(2, dragStartCount)
            assertEquals(2, configCommitCount)
        }
    }

    @Test
    fun dockedAlongEdgeLongPressDragDoesNotCommitOffset() {
        var commitCount = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    FloatingNoteToolbar(
                        config = ToolbarLayoutConfig(
                            visibleActions = listOf(ToolbarAction.PEN),
                            dockEdge = ToolbarDockEdge.TOP,
                            dockedOffset = 0.2f,
                        ),
                        dockPolicy = ToolbarDockPolicy.AUTO_EDGE,
                        onConfigChanged = { commitCount += 1 },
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
            advanceEventTime(700L)
            moveBy(Offset(240f, 0f))
            up()
        }

        composeRule.runOnIdle { assertEquals(0, commitCount) }
    }

    @Test
    fun openMenuDismissesAndLetsTapReachAnotherTool() {
        val selectedTool = mutableStateOf(ToolType.PEN)
        val activeMenuTool = mutableStateOf<ToolType?>(null)

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Row {
                    listOf(ToolType.PEN, ToolType.HIGHLIGHTER).forEach { tool ->
                        ToolButtonWithMenu(
                            icon = Icons.Default.Brush,
                            contentDescription = tool.name,
                            isSelected = selectedTool.value == tool,
                            onClick = {
                                if (selectedTool.value == tool) {
                                    activeMenuTool.value = tool
                                } else {
                                    activeMenuTool.value = null
                                    selectedTool.value = tool
                                }
                            },
                            showMenu = activeMenuTool.value == tool && selectedTool.value == tool,
                            onDismissMenu = { activeMenuTool.value = null },
                        ) {
                            Box(Modifier.size(48.dp).testTag("tool-menu-${tool.name}"))
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithContentDescription(ToolType.PEN.name).performClick()
        composeRule.onNodeWithTag("tool-menu-PEN").assertIsDisplayed()

        composeRule.onNodeWithContentDescription(ToolType.HIGHLIGHTER.name).performClick()
        composeRule.runOnIdle {
            assertEquals(ToolType.HIGHLIGHTER, selectedTool.value)
            assertEquals(null, activeMenuTool.value)
        }
        composeRule.onAllNodesWithTag("tool-menu-PEN").assertCountEquals(0)
    }

    @Test
    fun openMenuClosesWhenLongPressToolbarDragStarts() {
        val activeMenuTool = mutableStateOf<ToolType?>(null)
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
                        onDragStarted = { activeMenuTool.value = null },
                    ) {
                        ToolButtonWithMenu(
                            icon = Icons.Default.Brush,
                            contentDescription = "PEN",
                            isSelected = true,
                            onClick = { activeMenuTool.value = ToolType.PEN },
                            showMenu = activeMenuTool.value == ToolType.PEN,
                            onDismissMenu = { activeMenuTool.value = null },
                        ) {
                            Box(Modifier.size(48.dp).testTag("pen-menu"))
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithContentDescription("PEN").performClick()
        composeRule.onNodeWithTag("pen-menu").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("PEN").performTouchInput {
            down(center)
            advanceEventTime(700L)
            moveBy(Offset(180f, 0f))
            up()
        }

        composeRule.onAllNodesWithTag("pen-menu").assertCountEquals(0)
        composeRule.runOnIdle { assertEquals(1, commitCount) }
    }
}
