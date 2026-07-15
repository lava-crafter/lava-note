package com.lavacrafter.notes.canvas.ui

import com.lavacrafter.notes.model.CanvasViewportTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CanvasHistoryPresentationPolicyTest {
    @Test
    fun transformingUsesSuppliedSharedPresentationViewport() {
        val live = CanvasViewportTransform(scale = 2f, offsetX = -20f, offsetY = -30f)
        val presented = CanvasViewportTransform(scale = 1.5f, offsetX = -15f, offsetY = -25f)

        assertEquals(
            presented,
            CanvasHistoryPresentationPolicy.resolve(
                isTransforming = true,
                viewportTransform = live,
                historyPresentationTransform = presented,
            ),
        )
    }

    @Test
    fun transformingFallsBackToCurrentViewportAndClearsAfterward() {
        val live = CanvasViewportTransform(scale = 2f, offsetX = -20f, offsetY = -30f)

        assertEquals(
            live,
            CanvasHistoryPresentationPolicy.resolve(
                isTransforming = true,
                viewportTransform = live,
                historyPresentationTransform = null,
            ),
        )
        assertNull(
            CanvasHistoryPresentationPolicy.resolve(
                isTransforming = false,
                viewportTransform = live,
                historyPresentationTransform = live,
            ),
        )
    }
}
