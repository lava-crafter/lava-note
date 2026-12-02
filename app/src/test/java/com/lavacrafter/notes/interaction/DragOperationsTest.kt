// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.interaction

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetFrameHandle
import com.lavacrafter.notes.math.MathWidgetInteractionMode
import com.lavacrafter.notes.math.MathWidgetStorageRole
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DragOperationsTest {

    @Test
    fun mathEmbedFrameOnlyAcceptsCornerResizeHandles() {
        val widget = MathWidget(
            bounds = RectF(100f, 200f, 300f, 320f),
            interactionMode = MathWidgetInteractionMode.EMBED,
            storageRole = MathWidgetStorageRole.EMBED,
        )
        val positions = widget.frameHandlePositions(rotationHandleOffset = 40f)

        assertEquals(
            MathWidgetFrameHandle.NONE,
            widget.hitTestFrameHandle(positions.rightCenter, handleRadiusPx = 10f, rotationHandleOffset = 40f),
        )
        assertEquals(
            MathWidgetFrameHandle.BOTTOM_RIGHT,
            widget.hitTestFrameHandle(positions.bottomRight, handleRadiusPx = 10f, rotationHandleOffset = 40f),
        )
    }

    @Test
    fun resizeMathWidgetFrame_keepsEmbedAspectRatioWhenDraggingCorner() {
        val startBounds = RectF().apply {
            left = 100f
            top = 200f
            right = 300f
            bottom = 300f
        }
        val widget = MathWidget(
            bounds = RectF().apply {
                left = startBounds.left
                top = startBounds.top
                right = startBounds.right
                bottom = startBounds.bottom
            },
            interactionMode = MathWidgetInteractionMode.EMBED,
            storageRole = MathWidgetStorageRole.EMBED,
        )

        val resized = resizeMathWidgetFrame(
            widget = widget,
            handle = MathWidgetFrameHandle.BOTTOM_RIGHT,
            startBounds = startBounds,
            currentPointer = Offset(420f, 380f),
        )

        val startAspectRatio = (startBounds.right - startBounds.left) / (startBounds.bottom - startBounds.top)
        val resizedAspectRatio = (resized.bounds.right - resized.bounds.left) / (resized.bounds.bottom - resized.bounds.top)
        assertEquals(startAspectRatio, resizedAspectRatio, 0.001f)
        assertEquals(startBounds.left, resized.bounds.left, 0.001f)
        assertEquals(startBounds.top, resized.bounds.top, 0.001f)
        assertEquals(460f, resized.bounds.right, 0.001f)
        assertEquals(380f, resized.bounds.bottom, 0.001f)
    }

    @Test
    fun resizeMathWidgetFrame_usesRotatedEmbedLocalAxes() {
        val startBounds = RectF(100f, 200f, 300f, 300f)
        val widget = MathWidget(
            bounds = RectF(startBounds),
            interactionMode = MathWidgetInteractionMode.EMBED,
            storageRole = MathWidgetStorageRole.EMBED,
            rotationDegrees = 90f,
        )

        val resized = resizeMathWidgetFrame(
            widget = widget,
            handle = MathWidgetFrameHandle.BOTTOM_RIGHT,
            startBounds = startBounds,
            currentPointer = Offset(70f, 470f),
        )

        assertEquals(100f, resized.bounds.left, 0.001f)
        assertEquals(200f, resized.bounds.top, 0.001f)
        assertEquals(460f, resized.bounds.right, 0.001f)
        assertEquals(380f, resized.bounds.bottom, 0.001f)
        assertEquals(90f, resized.rotationDegrees, 0.001f)
    }
}
