// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.test.center
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.moveBy
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.workspace.SplitOrientation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WorkspaceSplitGeometryTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun splitBoundaryUsesTheFullExtentAtHalfRatio() {
        val geometry = resolveWorkspaceSplitGeometry(extentPx = 600f, ratio = 0.5f)

        assertEquals(300f, geometry.boundaryPx, 0.001f)
        assertEquals(300f, geometry.firstPaneExtentPx, 0.001f)
        assertEquals(300f, geometry.secondPaneExtentPx, 0.001f)
        assertEquals(30f, geometry.keyboardStepPx, 0.001f)
    }

    @Test
    fun splitBoundaryUsesTheFullExtentAtThirtyPercent() {
        val geometry = resolveWorkspaceSplitGeometry(extentPx = 1_000f, ratio = 0.3f)

        assertEquals(300f, geometry.boundaryPx, 0.001f)
        assertEquals(300f, geometry.firstPaneExtentPx, 0.001f)
        assertEquals(700f, geometry.secondPaneExtentPx, 0.001f)
        assertEquals(50f, geometry.keyboardStepPx, 0.001f)
    }

    @Test
    fun nestedSplitsKeepTheParentExtentAvailableToTheirChildren() {
        val parent = resolveWorkspaceSplitGeometry(extentPx = 1_000f, ratio = 0.5f)
        val nested = resolveWorkspaceSplitGeometry(parent.firstPaneExtentPx, ratio = 0.5f)

        assertEquals(500f, nested.extentPx, 0.001f)
        assertEquals(250f, nested.firstPaneExtentPx, 0.001f)
        assertEquals(250f, nested.secondPaneExtentPx, 0.001f)
        assertEquals(1_000f, nested.extentPx + parent.secondPaneExtentPx, 0.001f)
    }

    @Test
    fun overlayResizeTargetRemains48Dp() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.requiredSize(600.dp, 300.dp)) {
                    WorkspaceSplitContainer(
                        orientation = SplitOrientation.Horizontal,
                        ratio = 0.5f,
                        onDeltaPx = { _, _ -> },
                        first = { Box(Modifier.fillMaxSize()) },
                        second = { Box(Modifier.fillMaxSize()) },
                    )
                }
            }
        }

        val resizeTarget = composeRule.onNodeWithContentDescription(
            RuntimeEnvironment.getApplication().getString(R.string.workspace_resize_split),
        ).getUnclippedBoundsInRoot()

        assertEquals(48f, (resizeTarget.right - resizeTarget.left).value, 1f)
    }

    @Test
    fun splitResizeClaimsOnlyTouchOrMouse() {
        assertTrue(isWorkspaceSplitResizePointer(PointerType.Touch))
        assertTrue(isWorkspaceSplitResizePointer(PointerType.Mouse))
    }

    @Test
    fun stylusEraserAndUnknownPointersRemainUnclaimed() {
        listOf(PointerType.Stylus, PointerType.Eraser, PointerType.Unknown).forEach { pointerType ->
            assertFalse(pointerType.toString(), isWorkspaceSplitResizePointer(pointerType))
        }
    }

    @Test
    fun resizeDragOnlyStartsFromDivider() {
        var deltaPx = 0f
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.requiredSize(600.dp, 300.dp)) {
                    WorkspaceSplitContainer(
                        orientation = SplitOrientation.Horizontal,
                        ratio = 0.5f,
                        onDeltaPx = { delta, _ -> deltaPx += delta },
                        first = { Box(Modifier.fillMaxSize().testTag("split-first")) },
                        second = { Box(Modifier.fillMaxSize().testTag("split-second")) },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("split-first").performTouchInput {
            down(center)
            moveBy(Offset(20f, 0f))
            up()
        }
        composeRule.runOnIdle { assertEquals(0f, deltaPx, 0.001f) }

        composeRule.onNodeWithContentDescription(
            RuntimeEnvironment.getApplication().getString(R.string.workspace_resize_split),
        ).performTouchInput {
            down(center)
            moveBy(Offset(20f, 0f))
            up()
        }
        composeRule.runOnIdle { assertTrue(deltaPx > 0f) }
    }

    @Test
    fun horizontalResizeUsesLatestExtentAfterRecomposition() {
        assertResizeUsesLatestExtentAfterRecomposition(SplitOrientation.Horizontal)
    }

    @Test
    fun verticalResizeUsesLatestExtentAfterRecomposition() {
        assertResizeUsesLatestExtentAfterRecomposition(SplitOrientation.Vertical)
    }

    private fun assertResizeUsesLatestExtentAfterRecomposition(orientation: SplitOrientation) {
        val mainAxisExtent = mutableStateOf(600.dp)
        val callbackExtentsPx = mutableListOf<Float>()

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(
                    Modifier.requiredSize(
                        width = if (orientation == SplitOrientation.Horizontal) mainAxisExtent.value else 300.dp,
                        height = if (orientation == SplitOrientation.Horizontal) 300.dp else mainAxisExtent.value,
                    ),
                ) {
                    WorkspaceSplitContainer(
                        orientation = orientation,
                        ratio = 0.5f,
                        onDeltaPx = { _, extentPx -> callbackExtentsPx.add(extentPx) },
                        first = { Box(Modifier.fillMaxSize()) },
                        second = { Box(Modifier.fillMaxSize()) },
                    )
                }
            }
        }

        dragDivider(orientation)
        composeRule.runOnIdle {
            assertEquals(600f, callbackExtentsPx.last(), 0.001f)
            mainAxisExtent.value = 900.dp
        }
        composeRule.waitForIdle()

        dragDivider(orientation)
        composeRule.runOnIdle {
            assertEquals(900f, callbackExtentsPx.last(), 0.001f)
        }
    }

    private fun dragDivider(orientation: SplitOrientation) {
        composeRule.onNodeWithContentDescription(
            RuntimeEnvironment.getApplication().getString(R.string.workspace_resize_split),
        ).performTouchInput {
            down(center)
            moveBy(if (orientation == SplitOrientation.Horizontal) Offset(20f, 0f) else Offset(0f, 20f))
            up()
        }
    }
}
