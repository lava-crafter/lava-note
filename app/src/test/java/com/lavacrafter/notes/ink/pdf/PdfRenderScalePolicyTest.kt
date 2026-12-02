// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfRenderScalePolicyTest {
    @Test
    fun targetScaleNeverFallsBelowDisplayScale() {
        listOf(0.5f, 1f, 1.5f, 2f, 2.5f, 3f, 4f).forEach { displayScale ->
            val targetScale = PdfRenderScalePolicy.targetScale(displayScale)

            assertTrue(targetScale >= displayScale)
        }
    }

    @Test
    fun targetScaleUsesQuarterStepBucketsWithoutTwoToThreeTimesDowngrade() {
        assertEquals(2f, PdfRenderScalePolicy.targetScale(2f), 0f)
        assertEquals(2.25f, PdfRenderScalePolicy.targetScale(2.1f), 0f)
        assertEquals(2.5f, PdfRenderScalePolicy.targetScale(2.5f), 0f)
        assertEquals(3f, PdfRenderScalePolicy.targetScale(2.99f), 0f)
    }

    @Test
    fun targetScaleKeepsOneTimesFloorForZoomedOutPages() {
        assertEquals(1f, PdfRenderScalePolicy.targetScale(0.5f), 0f)
    }

    @Test
    fun wholePageSizeIsReducedProportionallyBelowBackendLimit() {
        val result = PdfRenderScalePolicy.fitWholePage(
            pageWidthPoints = 12_000f,
            pageHeightPoints = 6_000f,
            requestedScale = 1f,
        )

        assertEquals(8192, result.widthPx)
        assertEquals(4096, result.heightPx)
        assertEquals(8192f / 12_000f, result.scale, 0.0001f)
    }
}
