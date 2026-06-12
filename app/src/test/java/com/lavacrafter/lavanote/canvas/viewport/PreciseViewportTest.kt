package com.lavacrafter.notes.canvas.viewport

import com.lavacrafter.notes.model.CanvasViewportTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import kotlin.math.roundToInt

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

    @Test
    fun relativeScreenDeltaPreservesLatePagePrecisionLostByRoundedOffsets() {
        val current = PreciseViewportPosition(
            scale = 4f,
            screenOriginDocumentX = 0.0,
            screenOriginDocumentY = 100_000_000.125,
        )

        val next = PreciseViewport.translateByScreenDelta(
            current = current,
            deltaX = 0f,
            deltaY = 1f,
        )
        val legacyNext = PreciseViewport.fromOffsets(
            scale = current.scale,
            offsetX = PreciseViewport.offsetX(current).roundToInt().toFloat(),
            offsetY = PreciseViewport.offsetY(current).roundToInt().toFloat() + 1f,
        )

        assertEquals(99_999_999.875, next.screenOriginDocumentY, 0.0)
        assertNotEquals(legacyNext.screenOriginDocumentY, next.screenOriginDocumentY)
    }
}
