package com.lavacrafter.notes.ink

import org.junit.Assert.assertEquals
import org.junit.Test

class InkPipelineTest {
    @Test
    fun resolveHistoryTilePresentationModeTargetsObservedAffectedSamsungPublicDeviceFamilies() {
        listOf(
            "SM-X730", // Galaxy Tab S11
            "SM-X736B", // Galaxy Tab S11 cellular variant
            "SM-X930", // Galaxy Tab S11 Ultra
            "SM-X936B", // Galaxy Tab S11 Ultra cellular variant
            "SM-X820", // Galaxy Tab S10+ Wi-Fi variant
            "SM-X826B", // Galaxy Tab S10+ cellular variant
            "SM-X920", // Galaxy Tab S10 Ultra
            "SM-X926B", // Galaxy Tab S10 Ultra cellular variant
            "SM-X620", // Galaxy Tab S10 FE+
            "SM-X626B", // Galaxy Tab S10 FE+ cellular variant
        ).forEach { model ->
            assertEquals(
                model,
                TiledInkHistoryRenderer.PresentationMode.SAMSUNG_SAFE,
                InkBackendFactory.resolveHistoryTilePresentationMode(
                    manufacturer = "Samsung",
                    model = model,
                ),
            )
        }

        assertEquals(
            TiledInkHistoryRenderer.PresentationMode.SAMSUNG_SAFE,
            InkBackendFactory.resolveHistoryTilePresentationMode(
                manufacturer = " samsung ",
                model = " sm-x730 ",
            ),
        )
    }

    @Test
    fun resolveHistoryTilePresentationModeKeepsUnaffectedSamsungDevicesOnLegacy() {
        listOf(
            "SM-X916B", // Galaxy Tab S9 Ultra
            "SM-X906B", // Galaxy Tab S8 Ultra
            "SM-X516N", // Galaxy Tab S9 FE
            "SM-X520", // Galaxy Tab S10 FE
            "SM-X406B",
            "SM-X135F",
        ).forEach { model ->
            assertEquals(
                model,
                TiledInkHistoryRenderer.PresentationMode.LEGACY,
                InkBackendFactory.resolveHistoryTilePresentationMode(
                    manufacturer = "Samsung",
                    model = model,
                ),
            )
        }
    }

    @Test
    fun resolveHistoryTilePresentationModeRequiresSamsungManufacturer() {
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
