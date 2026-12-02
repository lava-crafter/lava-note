// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfExportRasterPolicyTest {
    @Test
    fun stripHeightNeverExceedsRemainingRowsOrMemoryBudget() {
        val budget = 8L * 1024L * 1024L
        val width = 4_000

        val height = PdfExportRasterPolicy.stripHeightPx(width, remainingHeightPx = 10_000, budgetBytes = budget)

        assertTrue(height in 1..10_000)
        assertTrue(width.toLong() * height * 4L <= budget)
    }

    @Test
    fun lowMemoryDevicesUseReducedLimits() {
        assertEquals(8L * 1024L * 1024L, PdfExportRasterPolicy.stripBudgetBytes(128))
        assertEquals(8_192, PdfExportRasterPolicy.maxOutputDimension(128))
        assertEquals(16_384, PdfExportRasterPolicy.maxOutputDimension(256))
        assertEquals(8_192, PdfExportRasterPolicy.maxPdfRasterWidth(128))
        assertEquals(8_192, PdfExportRasterPolicy.maxPdfRasterWidth(256))
    }
}
