package com.lavacrafter.notes.ink

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageBackgroundRendererNearHighPresentationTest {
    @Test
    fun nearHighPresentationStartsAsSoonAsAnyCoverageIsAvailable() {
        assertFalse(shouldPresentNearHighCoverage(coveredRegionCount = 0))
        assertTrue(shouldPresentNearHighCoverage(coveredRegionCount = 1))
        assertTrue(shouldPresentNearHighCoverage(coveredRegionCount = 4))
    }
}
