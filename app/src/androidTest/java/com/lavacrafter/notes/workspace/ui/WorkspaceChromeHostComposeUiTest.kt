// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.canvas.ui.CanvasHostedChromeContent
import com.lavacrafter.notes.canvas.ui.CanvasSidebarHostState
import com.lavacrafter.notes.data.ThemeMode
import com.lavacrafter.notes.workspace.SplitOrientation
import com.lavacrafter.notes.ui.toolbar.ToolbarDockEdge
import com.lavacrafter.notes.ui.toolbar.toolbarBandColor
import com.lavacrafter.notes.ui.toolbar.FloatingNoteToolbar
import com.lavacrafter.notes.ui.toolbar.ToolbarAction
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig
import com.lavacrafter.notes.ui.toolbar.ToolbarPosition
import com.lavacrafter.notes.ui.toolbar.resolveToolbarMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class WorkspaceChromeHostComposeUiTest {
    @org.junit.Before fun prepareOrientation() {
        com.lavacrafter.notes.prepareUiPhase2Orientation()
        com.lavacrafter.notes.assertUiPhase2Orientation()
    }
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun collapsedTabsStayAtRightEdgeAndAvoidDockedToolbars() {
        var edge by mutableStateOf(ToolbarDockEdge.NONE)
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                WorkspaceChromeHost(
                    sidebarContent = null,
                    chromeContent = CanvasHostedChromeContent(
                        dockEdge = edge, dockedRegionThickness = 64.dp,
                        toolbarContent = {
                            Box(if (edge == ToolbarDockEdge.RIGHT) {
                                Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(64.dp).testTag("phase1-docked-toolbar")
                            } else {
                                Modifier.fillMaxWidth().height(64.dp).testTag("phase1-docked-toolbar")
                            })
                        }, overlayContent = {},
                    ),
                    workspaceTabsOverlayVisible = true,
                    workspaceTabsOverlayContent = { Box(Modifier.size(48.dp).testTag("phase1-reveal")) },
                    modifier = Modifier.fillMaxSize().testTag("phase1-chrome-host"),
                    content = {},
                )
            }
        }
        for (dock in listOf(ToolbarDockEdge.NONE, ToolbarDockEdge.TOP, ToolbarDockEdge.RIGHT)) {
            composeRule.runOnIdle { edge = dock }
            val reveal = composeRule.onNodeWithTag("phase1-reveal").getUnclippedBoundsInRoot()
            val host = composeRule.onNodeWithTag("phase1-chrome-host").getUnclippedBoundsInRoot()
            assertTrue(reveal.left >= host.left && reveal.right <= host.right)
            assertTrue(reveal.top >= host.top && reveal.bottom <= host.bottom)
            assertTrue(reveal.left > host.left + (host.right - host.left) / 2)
            if (dock != ToolbarDockEdge.NONE) {
                val toolbar = composeRule.onNodeWithTag("phase1-docked-toolbar").getUnclippedBoundsInRoot()
                if (dock == ToolbarDockEdge.TOP) assertTrue(reveal.top >= toolbar.bottom)
                else assertTrue(reveal.right <= toolbar.left)
            }
        }
    }

    @Test
    fun dockedRegionIsTheToolbarBandOnEveryEdgeInBothThemes() {
        var edge by mutableStateOf(ToolbarDockEdge.TOP)
        var themeMode by mutableStateOf(ThemeMode.LIGHT)
        var expectedBand = Color.Unspecified
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState(themeMode = themeMode)) {
                expectedBand = toolbarBandColor(MaterialTheme.colorScheme)
                WorkspaceChromeHost(
                    sidebarContent = null,
                    chromeContent = CanvasHostedChromeContent(
                        dockEdge = edge, dockedRegionThickness = 64.dp, toolbarContent = {}, overlayContent = {},
                    ),
                    modifier = Modifier.size(300.dp).testTag("docked-region-host"),
                    content = {},
                )
            }
        }
        for (mode in listOf(ThemeMode.LIGHT, ThemeMode.DARK)) {
            for (dock in listOf(ToolbarDockEdge.TOP, ToolbarDockEdge.BOTTOM, ToolbarDockEdge.LEFT, ToolbarDockEdge.RIGHT)) {
                composeRule.runOnIdle {
                    themeMode = mode
                    edge = dock
                }
                val pixels = composeRule.onNodeWithTag("docked-region-host").captureToImage().toPixelMap()
                val inset = pixels.width / 20
                val (x, y) = when (dock) {
                    ToolbarDockEdge.TOP -> pixels.width / 2 to inset
                    ToolbarDockEdge.BOTTOM -> pixels.width / 2 to pixels.height - inset
                    ToolbarDockEdge.LEFT -> inset to pixels.height / 2
                    else -> pixels.width - inset to pixels.height / 2
                }
                assertEquals("$mode $dock", expectedBand.toArgb(), pixels[x, y].toArgb())
            }
        }
    }

    @Test
    fun focusChangeRebindsSingleSidebarAndChromeInstance() {
        var focusedPane by mutableStateOf("first")
        val sidebarState = CanvasSidebarHostState().apply { open() }

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    WorkspaceChromeHost(
                        sidebarContent = {
                            Text("sidebar-$focusedPane")
                        },
                        sidebarState = sidebarState,
                        chromeContent = CanvasHostedChromeContent(
                            dockEdge = ToolbarDockEdge.NONE,
                            toolbarContent = { Text("chrome-$focusedPane") },
                            overlayContent = {
                                IconButton(onClick = {}) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "More options")
                                }
                            },
                        ),
                    )
                }
            }
        }

        composeRule.onNodeWithText("sidebar-first").assertIsDisplayed()
        composeRule.onNodeWithText("chrome-first").assertIsDisplayed()
        composeRule.onAllNodesWithContentDescription("More options").assertCountEquals(1)

        composeRule.runOnIdle { focusedPane = "second" }

        composeRule.onAllNodesWithText("sidebar-first").assertCountEquals(0)
        composeRule.onAllNodesWithText("chrome-first").assertCountEquals(0)
        composeRule.onNodeWithText("sidebar-second").assertIsDisplayed()
        composeRule.onNodeWithText("chrome-second").assertIsDisplayed()
        composeRule.onAllNodesWithContentDescription("More options").assertCountEquals(1)
    }

    @Test
    fun hostedToolbarRefreshesWhenSelectedToolSnapshotChanges() {
        var selectedTool by mutableStateOf("PEN")

        composeRule.setContent {
            val chromeContents = remember { mutableStateMapOf<String, CanvasHostedChromeContent>() }
            val selectedToolSnapshot = selectedTool
            val hostedChrome = remember("pane", selectedToolSnapshot) {
                CanvasHostedChromeContent(
                    dockEdge = ToolbarDockEdge.NONE,
                    toolbarContent = { Text("selected-$selectedToolSnapshot") },
                    overlayContent = {},
                )
            }
            SideEffect { chromeContents["pane"] = hostedChrome }

            LavaNoteTheme(SettingsUiState()) {
                WorkspaceChromeHost(
                    sidebarContent = null,
                    chromeContent = chromeContents["pane"],
                )
            }
        }

        composeRule.onNodeWithText("selected-PEN").assertIsDisplayed()

        composeRule.runOnIdle { selectedTool = "HIGHLIGHTER" }

        composeRule.onAllNodesWithText("selected-PEN").assertCountEquals(0)
        composeRule.onNodeWithText("selected-HIGHLIGHTER").assertIsDisplayed()
    }

    @Test
    fun hostedToolbarWaitsForSavedConfigAndUsesItOnFirstMount() {
        var savedConfig by mutableStateOf<ToolbarLayoutConfig?>(null)
        var reportedToolbarBounds: Rect? = null

        composeRule.setContent {
            val chromeContents = remember { mutableStateMapOf<String, CanvasHostedChromeContent>() }
            val configSnapshot = savedConfig
            if (configSnapshot != null) {
                val hostedChrome = remember("pane", configSnapshot) {
                    CanvasHostedChromeContent(
                        dockEdge = configSnapshot.dockEdge,
                        toolbarContent = {
                            FloatingNoteToolbar(
                                config = configSnapshot,
                                dockPolicy = com.lavacrafter.notes.data.ToolbarDockPolicy.DISABLED,
                                onConfigChanged = {},
                                moveToolbarContentDescription = "Move toolbar",
                                onBoundsChanged = { reportedToolbarBounds = it },
                                modifier = Modifier.testTag("saved-toolbar"),
                            ) {
                                Box(Modifier.requiredSize(48.dp))
                            }
                        },
                        overlayContent = {},
                    )
                }
                SideEffect { chromeContents["pane"] = hostedChrome }
            }

            LavaNoteTheme(SettingsUiState()) {
                WorkspaceChromeHost(
                    sidebarContent = null,
                    chromeContent = chromeContents["pane"],
                    modifier = Modifier.fillMaxSize().testTag("workspace-host"),
                )
            }
        }

        composeRule.onAllNodesWithTag("saved-toolbar").assertCountEquals(0)

        composeRule.runOnIdle {
            savedConfig = ToolbarLayoutConfig(
                visibleActions = listOf(ToolbarAction.PEN),
                position = ToolbarPosition(x = 1f, y = 1f),
            )
        }
        composeRule.waitForIdle()

        val density = composeRule.activity.resources.displayMetrics.density
        composeRule.waitUntil(timeoutMillis = 5_000) {
            val hostBounds = composeRule.onNodeWithTag("workspace-host").getUnclippedBoundsInRoot()
            val toolbarBounds = reportedToolbarBounds ?: return@waitUntil false
            kotlin.math.abs(toolbarBounds.right / density - hostBounds.right.value) <= 0.5f &&
                kotlin.math.abs(toolbarBounds.bottom / density - hostBounds.bottom.value) <= 0.5f
        }

        val host = composeRule.onNodeWithTag("workspace-host").getUnclippedBoundsInRoot()
        val toolbar = requireNotNull(reportedToolbarBounds)
        assertEquals(host.right.value, toolbar.right / density, 0.5f)
        assertEquals(host.bottom.value, toolbar.bottom / density, 0.5f)
    }

    /**
     * The host fills the window, so a phone in portrait gets the bottom sheet and a tablet the card.
     * Edges are compared with a pixel of slack: the default band is 40.8 dp, not a whole number of pixels.
     */
    @Test
    fun topToolbarReservesRegionWhileSidebarOverlaysCanvas() {
        val sidebarState = CanvasSidebarHostState()
        var reportedToolbarRegion: Rect? = null
        val toolbarThickness = resolveToolbarMetrics(ToolbarLayoutConfig()).dockedRegionThickness
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                WorkspaceChromeHost(
                    sidebarContent = {
                        Box(Modifier.fillMaxSize().testTag("sidebar-region"))
                    },
                    chromeContent = CanvasHostedChromeContent(
                        dockEdge = ToolbarDockEdge.TOP,
                        dockedRegionThickness = toolbarThickness,
                        toolbarContent = {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(toolbarThickness)
                                    .testTag("toolbar-region"),
                            )
                        },
                        overlayContent = {},
                    ),
                    sidebarState = sidebarState,
                    tabBarExpanded = true,
                    workspaceTabsContent = {
                        Box(Modifier.fillMaxSize().testTag("tabs-region"))
                    },
                    onToolbarRegionBoundsChanged = { reportedToolbarRegion = it },
                    modifier = Modifier.fillMaxSize().testTag("chrome-host"),
                    content = {
                        Box(Modifier.fillMaxSize().testTag("canvas-region"))
                    },
                )
            }
        }

        val host = composeRule.onNodeWithTag("chrome-host").getUnclippedBoundsInRoot()
        val tabs = composeRule.onNodeWithTag("tabs-region").getUnclippedBoundsInRoot()
        val toolbar = composeRule.onNodeWithTag("toolbar-region").getUnclippedBoundsInRoot()
        val closedCanvas = composeRule.onNodeWithTag("canvas-region").getUnclippedBoundsInRoot()
        val density = composeRule.activity.resources.displayMetrics.density
        val pixel = 1f / density

        assertTrue(toolbar.top.value >= tabs.bottom.value - pixel)
        assertEquals(toolbarThickness.value, (toolbar.bottom - toolbar.top).value, 0.5f)
        assertEquals(tabs.bottom.value + toolbarThickness.value, closedCanvas.top.value, 1f)
        assertEquals(toolbar.top.value, requireNotNull(reportedToolbarRegion).top / density, 0.5f)

        composeRule.runOnIdle { sidebarState.open() }
        composeRule.waitForIdle()

        val sidebar = composeRule.onNodeWithTag(AutomationTags.canvasSidebar).getUnclippedBoundsInRoot()
        val openCanvas = composeRule.onNodeWithTag("canvas-region").getUnclippedBoundsInRoot()
        assertEquals(closedCanvas.left.value, openCanvas.left.value, 1f)
        assertEquals(
            (closedCanvas.right - closedCanvas.left).value,
            (openCanvas.right - openCanvas.left).value,
            1f,
        )
        assertTrue(openCanvas.top.value >= toolbar.bottom.value - pixel)
        assertTrue(sidebar.top.value >= toolbar.bottom.value - pixel)
        if ((host.right - host.left).value >= 600f) {
            // The card, 8 dp below the toolbar and from the start edge.
            assertEquals(toolbar.bottom.value + 8f, sidebar.top.value, 1f)
            assertEquals(host.left.value + 8f, sidebar.left.value, 1f)
            assertEquals(320f, (sidebar.right - sidebar.left).value, 1f)
        } else {
            // The sheet, along the bottom edge, half the page tall.
            assertEquals(host.bottom.value, sidebar.bottom.value, 1f)
            assertEquals((host.right - host.left).value, (sidebar.right - sidebar.left).value, 1f)
            assertEquals((host.bottom - closedCanvas.top).value / 2f, (sidebar.bottom - sidebar.top).value, 1f)
            composeRule.onNodeWithTag(AutomationTags.canvasSidebarHandle).assertIsDisplayed()
        }
    }

    @Test
    fun topToolbarUsesResolvedThicknessForNonDefaultScale() {
        val toolbarConfig = ToolbarLayoutConfig(toolbarScale = 1.2f)
        val toolbarThickness = resolveToolbarMetrics(toolbarConfig).dockedRegionThickness

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                WorkspaceChromeHost(
                    sidebarContent = null,
                    chromeContent = CanvasHostedChromeContent(
                        dockEdge = ToolbarDockEdge.TOP,
                        dockedRegionThickness = toolbarThickness,
                        toolbarContent = {
                            Box(
                                Modifier
                                    .requiredSize(800.dp, toolbarThickness)
                                    .testTag("scaled-toolbar"),
                            )
                        },
                        overlayContent = {},
                    ),
                    tabBarExpanded = true,
                    workspaceTabsContent = {
                        Box(Modifier.fillMaxSize().testTag("scaled-tabs"))
                    },
                    modifier = Modifier.fillMaxSize().testTag("scaled-host"),
                    content = {
                        Box(Modifier.fillMaxSize().testTag("scaled-canvas"))
                    },
                )
            }
        }

        val host = composeRule.onNodeWithTag("scaled-host").getUnclippedBoundsInRoot()
        val tabs = composeRule.onNodeWithTag("scaled-tabs").getUnclippedBoundsInRoot()
        val toolbar = composeRule.onNodeWithTag("scaled-toolbar").getUnclippedBoundsInRoot()
        val canvas = composeRule.onNodeWithTag("scaled-canvas").getUnclippedBoundsInRoot()

        assertEquals(host.top.value, tabs.top.value, 1f)
        assertEquals(tabs.bottom.value, toolbar.top.value, 1f)
        assertEquals(toolbarThickness.value, (toolbar.bottom - toolbar.top).value, 0.5f)
        assertEquals(tabs.bottom.value + toolbarThickness.value, canvas.top.value, 1f)
        assertEquals(host.bottom.value, canvas.bottom.value, 1f)
    }

    @Test
    fun defaultToolbarDockedThicknessRemains40Point8Dp() {
        assertEquals(
            40.8f,
            resolveToolbarMetrics(ToolbarLayoutConfig()).dockedRegionThickness.value,
            0.01f,
        )
    }

    @Test
    fun touchBesideTheSidebarReachesTheContentBelow() {
        val sidebarState = CanvasSidebarHostState().apply { open() }
        var contentTaps by mutableStateOf(0)
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                WorkspaceChromeHost(
                    sidebarContent = {
                        Box(Modifier.fillMaxSize().testTag("sidebar-content"))
                    },
                    chromeContent = null,
                    sidebarState = sidebarState,
                    modifier = Modifier.fillMaxSize(),
                    content = {
                        Box(Modifier.fillMaxSize().testTag("canvas-region").clickable { contentTaps += 1 })
                    },
                )
            }
        }

        val canvas = composeRule.onNodeWithTag("canvas-region").getUnclippedBoundsInRoot()
        val density = composeRule.activity.resources.displayMetrics.density
        composeRule.onRoot().performTouchInput {
            val target = Offset(
                x = canvas.right.value * density - 8f,
                // Above a phone's half-height sheet, beside a tablet's card.
                y = (canvas.top.value + (canvas.bottom - canvas.top).value * 0.25f) * density,
            )
            down(target)
            up()
        }

        // No scrim: the page gets the touch. Closing the sidebar is the canvas's job.
        composeRule.runOnIdle {
            assertEquals(1, contentTaps)
            assertTrue(sidebarState.visible)
        }

        // A touch on the sidebar's own empty space does not fall through to the page.
        composeRule.onNodeWithTag("sidebar-content").performTouchInput {
            down(center)
            up()
        }
        composeRule.runOnIdle { assertEquals(1, contentTaps) }
    }

    @Test
    fun sidebarClickDoesNotCloseSidebar() {
        val sidebarState = CanvasSidebarHostState().apply { open() }
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                WorkspaceChromeHost(
                    sidebarContent = {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .testTag("sidebar-content")
                                .clickable { },
                        )
                    },
                    chromeContent = null,
                    sidebarState = sidebarState,
                    modifier = Modifier.fillMaxSize(),
                    content = { Box(Modifier.fillMaxSize()) },
                )
            }
        }

        composeRule.onNodeWithTag("sidebar-content").performTouchInput {
            down(center)
            up()
        }

        composeRule.runOnIdle { assertTrue(sidebarState.visible) }
    }

    @Test
    fun leftDockKeepsMenuAtTopRightAndAllowsLongPressUndock() {
        var committed: ToolbarLayoutConfig? = null
        var commitCount = 0
        var toolbarBounds: Rect? = null
        var toolbarRegionBounds: Rect? = null
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                WorkspaceChromeHost(
                    sidebarContent = null,
                    chromeContent = CanvasHostedChromeContent(
                        dockEdge = ToolbarDockEdge.LEFT,
                        toolbarContent = {
                            FloatingNoteToolbar(
                                config = ToolbarLayoutConfig(
                                    visibleActions = listOf(ToolbarAction.PEN),
                                    dockEdge = ToolbarDockEdge.LEFT,
                                ),
                                dockPolicy = com.lavacrafter.notes.data.ToolbarDockPolicy.AUTO_EDGE,
                                onConfigChanged = {
                                    committed = it
                                    commitCount += 1
                                },
                                moveToolbarContentDescription = "Move toolbar",
                                onBoundsChanged = { toolbarBounds = it },
                                modifier = Modifier.testTag("hosted-toolbar"),
                            ) {
                                Box(Modifier.requiredSize(48.dp))
                            }
                        },
                        menuContent = {
                            Box(
                                Modifier
                                    .align(androidx.compose.ui.Alignment.TopEnd)
                                    .requiredSize(48.dp)
                                    .testTag("hosted-more"),
                            )
                        },
                        overlayContent = {},
                    ),
                    tabBarExpanded = true,
                    workspaceTabsContent = {
                        Box(Modifier.fillMaxSize().testTag("hosted-tabs"))
                    },
                    onToolbarRegionBoundsChanged = { toolbarRegionBounds = it },
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("workspace-chrome-host"),
                )
            }
        }

        val host = composeRule.onNodeWithTag("workspace-chrome-host").getUnclippedBoundsInRoot()
        val tabs = composeRule.onNodeWithTag("hosted-tabs").getUnclippedBoundsInRoot()
        val toolbar = composeRule.onNodeWithTag("hosted-toolbar").getUnclippedBoundsInRoot()
        val more = composeRule.onNodeWithTag("hosted-more").getUnclippedBoundsInRoot()
        assertTrue(toolbar.left < 8.dp)
        assertEquals(host.right.value, more.right.value, 1f)
        assertEquals(tabs.bottom.value, more.top.value, 1f)

        var dragStart = Offset.Zero
        composeRule.runOnIdle {
            val toolbarRegion = requireNotNull(toolbarRegionBounds)
            val toolbar = requireNotNull(toolbarBounds)
            dragStart = Offset(
                x = toolbarRegion.left + toolbar.center.x,
                y = toolbarRegion.top + toolbar.center.y,
            )
        }
        composeRule.onRoot().performTouchInput {
            down(dragStart)
            advanceEventTime(700L)
            moveBy(Offset(200f, 0f))
            advanceEventTime(32L)
            moveBy(Offset(100f, 60f))
            up()
        }

        composeRule.runOnIdle {
            assertEquals(1, commitCount)
            assertEquals(ToolbarDockEdge.NONE, committed?.dockEdge)
        }
    }

    @Test
    fun horizontalSplitUsesFullExtentAndCentersResizeTarget() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(300.dp)
                        .testTag("split-host"),
                ) {
                    WorkspaceSplitContainer(
                        orientation = SplitOrientation.Horizontal,
                        ratio = 0.5f,
                        onDeltaPx = { _, _ -> },
                        first = { Box(Modifier.fillMaxSize().testTag("split-first")) },
                        second = { Box(Modifier.fillMaxSize().testTag("split-second")) },
                    )
                }
            }
        }

        val first = composeRule.onNodeWithTag("split-first").getUnclippedBoundsInRoot()
        val second = composeRule.onNodeWithTag("split-second").getUnclippedBoundsInRoot()
        val resizeTarget = composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.workspace_resize_split),
        ).getUnclippedBoundsInRoot()
        val host = composeRule.onNodeWithTag("split-host").getUnclippedBoundsInRoot()
        val availableWidth = (host.right - host.left).value

        assertEquals(availableWidth * 0.5f, (first.right - first.left).value, 1f)
        assertEquals(availableWidth * 0.5f, (second.right - second.left).value, 1f)
        assertEquals(availableWidth, (first.right - first.left).value + (second.right - second.left).value, 1f)
        assertEquals(host.left.value, first.left.value, 1f)
        assertEquals(first.right.value, second.left.value, 1f)
        assertEquals(host.right.value, second.right.value, 1f)
        assertEquals(48f, (resizeTarget.right - resizeTarget.left).value, 1f)
        assertEquals(
            (host.left.value + host.right.value) * 0.5f,
            (resizeTarget.left.value + resizeTarget.right.value) * 0.5f,
            1f,
        )
    }

    @Test
    fun verticalSplitUsesFullExtentAndCentersResizeTarget() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.requiredSize(300.dp, 600.dp).testTag("split-host")) {
                    WorkspaceSplitContainer(
                        orientation = SplitOrientation.Vertical,
                        ratio = 0.5f,
                        onDeltaPx = { _, _ -> },
                        first = { Box(Modifier.fillMaxSize().testTag("split-top")) },
                        second = { Box(Modifier.fillMaxSize().testTag("split-bottom")) },
                    )
                }
            }
        }

        val first = composeRule.onNodeWithTag("split-top").getUnclippedBoundsInRoot()
        val second = composeRule.onNodeWithTag("split-bottom").getUnclippedBoundsInRoot()
        val resizeTarget = composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.workspace_resize_split),
        ).getUnclippedBoundsInRoot()
        val host = composeRule.onNodeWithTag("split-host").getUnclippedBoundsInRoot()
        val availableHeight = (host.bottom - host.top).value

        assertEquals(availableHeight * 0.5f, (first.bottom - first.top).value, 1f)
        assertEquals(availableHeight * 0.5f, (second.bottom - second.top).value, 1f)
        assertEquals(availableHeight, (first.bottom - first.top).value + (second.bottom - second.top).value, 1f)
        assertEquals(host.top.value, first.top.value, 1f)
        assertEquals(first.bottom.value, second.top.value, 1f)
        assertEquals(host.bottom.value, second.bottom.value, 1f)
        assertEquals(48f, (resizeTarget.bottom - resizeTarget.top).value, 1f)
        assertEquals(
            (host.top.value + host.bottom.value) * 0.5f,
            (resizeTarget.top.value + resizeTarget.bottom.value) * 0.5f,
            1f,
        )
    }
}
