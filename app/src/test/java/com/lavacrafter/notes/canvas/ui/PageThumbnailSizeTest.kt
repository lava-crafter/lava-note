// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PageThumbnailSizeTest {
    @Test
    fun usesRequestedPixelWidthAndPreservesPageAspectRatio() {
        val size = resolvePageThumbnailSize(
            thumbnailWidthPx = 360,
            pageWidthPx = 612f,
            pageHeightPx = 792f,
        )

        assertEquals(360, size.width)
        assertEquals(465, size.height)
    }

    @Test
    fun clampsInvalidDimensionsToOnePixel() {
        val size = resolvePageThumbnailSize(
            thumbnailWidthPx = 0,
            pageWidthPx = 0f,
            pageHeightPx = 0f,
        )

        assertEquals(1, size.width)
        assertEquals(1, size.height)
    }
}
