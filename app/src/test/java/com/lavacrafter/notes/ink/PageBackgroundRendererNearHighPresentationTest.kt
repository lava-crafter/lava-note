package com.lavacrafter.notes.ink

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageBackgroundRendererNearHighPresentationTest {
    @Test
    fun nearHighPresentationWaitsForEveryVisibleTileToResolveCompletely() {
        assertFalse(
            shouldPresentNearHighCoverage(
                expectedTileCount = 4,
                resolvedTileCount = 3,
                completeTileCount = 3,
            ),
        )
        assertFalse(
            shouldPresentNearHighCoverage(
                expectedTileCount = 4,
                resolvedTileCount = 4,
                completeTileCount = 3,
            ),
        )
        assertTrue(
            shouldPresentNearHighCoverage(
                expectedTileCount = 4,
                resolvedTileCount = 4,
                completeTileCount = 4,
            ),
        )
    }
}
