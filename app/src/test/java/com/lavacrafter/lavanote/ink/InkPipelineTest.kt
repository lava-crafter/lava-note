package com.lavacrafter.notes.ink

import org.junit.Assert.assertEquals
import org.junit.Test

class InkPipelineTest {
    @Test
    fun resolveHistoryTilePresentationModeTargetsSamsungSmX730Only() {
        assertEquals(
            TiledInkHistoryRenderer.PresentationMode.SAMSUNG_SAFE,
            InkBackendFactory.resolveHistoryTilePresentationMode(
                manufacturer = "Samsung",
                model = "SM-X730",
            ),
        )
        assertEquals(
            TiledInkHistoryRenderer.PresentationMode.SAMSUNG_SAFE,
            InkBackendFactory.resolveHistoryTilePresentationMode(
                manufacturer = " samsung ",
                model = " sm-x730 ",
            ),
        )
        assertEquals(
            TiledInkHistoryRenderer.PresentationMode.LEGACY,
            InkBackendFactory.resolveHistoryTilePresentationMode(
                manufacturer = "Samsung",
                model = "SM-X736B",
            ),
        )
        assertEquals(
            TiledInkHistoryRenderer.PresentationMode.LEGACY,
            InkBackendFactory.resolveHistoryTilePresentationMode(
                manufacturer = "Google",
                model = "SM-X730",
            ),
        )
        assertEquals(
            TiledInkHistoryRenderer.PresentationMode.LEGACY,
            InkBackendFactory.resolveHistoryTilePresentationMode(
                manufacturer = null,
                model = null,
            ),
        )
    }
}
