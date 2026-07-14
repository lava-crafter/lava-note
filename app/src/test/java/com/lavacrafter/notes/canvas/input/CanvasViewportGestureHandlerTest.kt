package com.lavacrafter.notes.canvas.input

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class CanvasViewportGestureHandlerTest {
    @Test
    fun calculateViewportFlingVelocityUsesMovementSamples() {
        val stationaryVelocity = calculateViewportFlingVelocity(
            listOf(ViewportVelocitySample(uptimeMillis = 0L, position = Offset.Zero))
        )
        val flingVelocity = calculateViewportFlingVelocity(
            listOf(
                ViewportVelocitySample(uptimeMillis = 0L, position = Offset.Zero),
                ViewportVelocitySample(uptimeMillis = 16L, position = Offset(0f, 12f)),
                ViewportVelocitySample(uptimeMillis = 32L, position = Offset(0f, 28f)),
            )
        )

        assertEquals(0f, stationaryVelocity.y, 0.001f)
        assertNotEquals(0f, flingVelocity.y)
    }
}
