// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import com.lavacrafter.notes.model.CanvasViewportTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SelectionOverlayViewTest {
    @Test fun cropShadesOnlyDiscardedSourceAndHasNoRotationHandle() {
        val view = SelectionOverlayView(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 400, 400)
        view.setImageCrop(SelectionBounds(100f, 100f, 300f, 300f), com.lavacrafter.notes.data.ImageCropRect(0.25f, 0.25f, 0.75f, 0.75f))
        val bitmap = android.graphics.Bitmap.createBitmap(400, 400, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.WHITE)
        view.draw(android.graphics.Canvas(bitmap))
        assertEquals(android.graphics.Color.WHITE, bitmap.getPixel(200, 200))
        assertEquals(android.graphics.Color.WHITE, bitmap.getPixel(50, 200))
        org.junit.Assert.assertTrue(android.graphics.Color.red(bitmap.getPixel(125, 200)) in 126..128)
        assertNull(view.selectionHandleScreenPoint(SelectionHandle.ROTATE))
        assertNotNull(view.selectionHandleScreenPoint(SelectionHandle.LEFT_CENTER))
        view.clearSelection()
        assertNull(view.selectionHandleScreenPoint(SelectionHandle.LEFT_CENTER))
        bitmap.recycle()
    }

    @Test
    fun proportionalOnlySelectionExposesCornersButNotEdgeHandles() {
        val view = SelectionOverlayView(RuntimeEnvironment.getApplication())
        view.updateSelection(
            SelectionOverlayState(
                bounds = SelectionBounds(100f, 200f, 300f, 320f),
                edgeResizeEnabled = false,
            ),
        )

        assertNull(view.selectionHandleScreenPoint(SelectionHandle.RIGHT_CENTER))
        assertNotNull(view.selectionHandleScreenPoint(SelectionHandle.BOTTOM_RIGHT))
    }

    @Test
    fun presentationTransformMatchesRetainedDocumentLayerMotion() {
        val view = SelectionOverlayView(RuntimeEnvironment.getApplication())
        val base = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f)
        val presented = CanvasViewportTransform(scale = 2f, offsetX = -120f, offsetY = -80f)

        view.setViewportTransform(base)
        view.setViewportTransformPresentation(presented)

        assertEquals(2f, view.scaleX, 0.001f)
        assertEquals(2f, view.scaleY, 0.001f)
        assertEquals(-120f, view.translationX, 0.001f)
        assertEquals(-80f, view.translationY, 0.001f)

        view.setViewportTransformPresentation(null)
        assertEquals(1f, view.scaleX, 0.001f)
        assertEquals(1f, view.scaleY, 0.001f)
        assertEquals(0f, view.translationX, 0.001f)
        assertEquals(0f, view.translationY, 0.001f)
    }
}
