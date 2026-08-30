package com.lavacrafter.notes.workspace.ui

import android.view.MotionEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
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
    fun splitResizeClaimsOnlyTouchOrMouseInThe24PxBoundaryBand() {
        assertTrue(
            isWorkspaceSplitResizeStart(
                pointerType = PointerType.Touch,
                position = Offset(324f, 20f),
                horizontal = true,
                boundaryPx = 300f,
                hitHalfExtentPx = 24f,
                rawToolType = MotionEvent.TOOL_TYPE_FINGER,
            ),
        )
        assertTrue(
            isWorkspaceSplitResizeStart(
                pointerType = PointerType.Mouse,
                position = Offset(280f, 20f),
                horizontal = true,
                boundaryPx = 300f,
                hitHalfExtentPx = 24f,
                rawToolType = MotionEvent.TOOL_TYPE_MOUSE,
            ),
        )
        assertFalse(
            isWorkspaceSplitResizeStart(
                pointerType = PointerType.Touch,
                position = Offset(324.1f, 20f),
                horizontal = true,
                boundaryPx = 300f,
                hitHalfExtentPx = 24f,
                rawToolType = MotionEvent.TOOL_TYPE_FINGER,
            ),
        )
    }

    @Test
    fun rawStylusEraserAndUnknownPointersRemainUnclaimed() {
        listOf(
            MotionEvent.TOOL_TYPE_STYLUS,
            MotionEvent.TOOL_TYPE_ERASER,
            MotionEvent.TOOL_TYPE_UNKNOWN,
        ).forEach { rawToolType ->
            assertFalse(
                rawToolType.toString(),
                isWorkspaceSplitResizeStart(
                    pointerType = PointerType.Touch,
                    position = Offset(300f, 20f),
                    horizontal = true,
                    boundaryPx = 300f,
                    hitHalfExtentPx = 24f,
                    rawToolType = rawToolType,
                ),
            )
        }
    }

    @Test
    fun stylusEraserAndUnknownPointersRemainUnclaimed() {
        listOf(PointerType.Stylus, PointerType.Eraser, PointerType.Unknown).forEach { pointerType ->
            assertFalse(
                pointerType.toString(),
                isWorkspaceSplitResizeStart(
                    pointerType = pointerType,
                    position = Offset(300f, 20f),
                    horizontal = true,
                    boundaryPx = 300f,
                    hitHalfExtentPx = 24f,
                ),
            )
        }
    }
}
