package com.lavacrafter.notes.ink.pdf

import com.lavacrafter.notes.ink.ScrollDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PdfDirectionalHighPrefetchPolicyTest {
    private val page = PdfPageTileRect(0f, 0f, 1000f, 2000f)
    private val visible = PdfPageTileRect(100f, 500f, 900f, 1000f)

    @Test
    fun downScrollPrefetchesBandAfterVisibleRegion() {
        assertEquals(
            PdfPageTileRect(100f, 1000f, 900f, 1250f),
            PdfDirectionalHighPrefetchPolicy.resolveBand(visible, page, ScrollDirection.Down),
        )
    }

    @Test
    fun upScrollPrefetchesBandBeforeVisibleRegion() {
        assertEquals(
            PdfPageTileRect(100f, 250f, 900f, 500f),
            PdfDirectionalHighPrefetchPolicy.resolveBand(visible, page, ScrollDirection.Up),
        )
    }

    @Test
    fun noDirectionProducesNoPrefetchBand() {
        assertNull(PdfDirectionalHighPrefetchPolicy.resolveBand(visible, page, ScrollDirection.None))
    }
}
