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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SelectionOverlayViewTest {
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
