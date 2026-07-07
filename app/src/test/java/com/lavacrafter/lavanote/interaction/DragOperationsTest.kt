package com.lavacrafter.notes.interaction

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetFrameHandle
import com.lavacrafter.notes.math.MathWidgetInteractionMode
import com.lavacrafter.notes.math.MathWidgetStorageRole
import org.junit.Assert.assertEquals
import org.junit.Test

class DragOperationsTest {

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
}
