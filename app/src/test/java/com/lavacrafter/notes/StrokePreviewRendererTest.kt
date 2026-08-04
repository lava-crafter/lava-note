package com.lavacrafter.notes

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StrokePreviewRendererTest {
    @Test
    fun cachedMeshIsSkippedForHardwareAcceleratedSelectionOverlay() {
        assertFalse(StrokePreviewRenderer.shouldDrawCachedMesh(isHardwareAccelerated = true))
        assertTrue(StrokePreviewRenderer.shouldDrawCachedMesh(isHardwareAccelerated = false))
    }
}
