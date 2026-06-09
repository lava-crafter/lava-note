package com.lavacrafter.notes.canvas.viewport

import com.lavacrafter.notes.model.CanvasViewportTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PreciseViewportTest {
    @Test
    fun latePageSmallPanChangesPreciseViewportEvenWhenFloatOffsetRoundsAway() {
        val current = PreciseViewportPosition(
            scale = 4f,
            screenOriginDocumentX = 0.0,
            screenOriginDocumentY = 100_000_000.0,
        )

        val next = PreciseViewport.applyGesture(
            current = current,
            centroid = androidx.compose.ui.geometry.Offset(100f, 100f),
            pan = androidx.compose.ui.geometry.Offset(0f, 0.5f),
            nextScale = 4f,
        )

        assertNotEquals(current.screenOriginDocumentY, next.screenOriginDocumentY)
        assertEquals(PreciseViewport.offsetY(current), PreciseViewport.offsetY(next))
    }

    @Test
    fun viewportTransformUsesPreciseDocumentOriginForScreenMapping() {
        val current = PreciseViewportPosition(
            scale = 4f,
            screenOriginDocumentX = 0.0,
            screenOriginDocumentY = 100_000_000.0,
        )
        val next = current.copy(screenOriginDocumentY = current.screenOriginDocumentY + 0.125)

        assertEquals(PreciseViewport.offsetY(current), PreciseViewport.offsetY(next))

        val transform = CanvasViewportTransform(
            scale = next.scale,
            offsetX = PreciseViewport.offsetX(next),
            offsetY = PreciseViewport.offsetY(next),
            screenOriginDocumentX = next.screenOriginDocumentX,
            screenOriginDocumentY = next.screenOriginDocumentY,
        )

        val mappedDocumentPoint = transform.screenToDocument(androidx.compose.ui.geometry.Offset.Zero)

        assertEquals(100_000_000.125f, mappedDocumentPoint.y, 0.0001f)
    }
}
