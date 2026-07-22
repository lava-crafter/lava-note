package com.lavacrafter.notes.canvas.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasFastScrollInteractionTest {
    @Test
    fun trackMatchesTheVisibleIndicatorBounds() {
        val track = canvasFastScrollTrack(viewportWidth = 300f, viewportHeight = 500f, density = Density(1f))

        assertEquals(242f, track.left)
        assertEquals(290f, track.right)
        assertEquals(12f, track.top)
        assertEquals(488f, track.bottom)
        assertTrue(track.contains(Offset(250f, 20f)))
        assertFalse(track.contains(Offset(295f, 20f)))
        assertFalse(track.contains(Offset(250f, 10f)))
    }

    @Test
    fun startUsesCurrentProgressAndMoveUsesOnlyCapturedPointer() {
        val interaction = CanvasFastScrollInteraction()
        val track = CanvasFastScrollTrack(left = 100f, top = 12f, right = 148f, bottom = 288f, thumbHeight = 42f)

        assertEquals(0.75f, interaction.start(4, Offset(120f, 200f), track, 0.75f))
        assertEquals(4, interaction.activePointerId())
        assertEquals(null, interaction.move(5, Offset(120f, 250f), track))
        assertEquals(1f, interaction.move(4, Offset(120f, 275f), track))
    }

    @Test
    fun finishOnlyReleasesTheCapturedPointer() {
        val interaction = CanvasFastScrollInteraction()
        val track = CanvasFastScrollTrack(left = 100f, top = 12f, right = 148f, bottom = 288f, thumbHeight = 42f)
        interaction.start(4, Offset(120f, 100f), track, 0.25f)

        assertFalse(interaction.finish(5))
        assertEquals(4, interaction.activePointerId())
        assertTrue(interaction.finish(4))
        assertEquals(null, interaction.activePointerId())
    }
}
