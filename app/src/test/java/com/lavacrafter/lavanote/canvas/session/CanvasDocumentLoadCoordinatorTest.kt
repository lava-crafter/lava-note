package com.lavacrafter.notes.canvas.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasDocumentLoadCoordinatorTest {
    @Test fun `same loaded token is idempotent and a refresh token reloads`() {
        val coordinator = CanvasDocumentLoadCoordinator()
        assertTrue(coordinator.begin(0))
        coordinator.complete(0)
        assertFalse(coordinator.begin(0))
        assertTrue(coordinator.begin(1))
    }
}
