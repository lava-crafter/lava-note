// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfSourceMetricsTest {
    @Test
    fun importFailureMetricsAreNeverAcceptedAsPdfDimensions() {
        assertFalse(PageBackgroundData(pdfSourceMetricsVersion = 0).hasVerifiedPdfSourceMetrics(612f, 792f))
    }

    @Test
    fun successfulBackfillRequiresVerifiedSourceDimensions() {
        assertTrue(metrics(612f, 792f).hasVerifiedPdfSourceMetrics(612f, 792f))
    }

    @Test
    fun failedBackfillDoesNotPromoteFallbackPageSize() {
        assertFalse(metrics(612f, 792f).hasVerifiedPdfSourceMetrics(600f, 800f))
    }

    @Test
    fun multiSizePdfPagesValidateIndependently() {
        assertTrue(metrics(612f, 792f).hasVerifiedPdfSourceMetrics(612f, 792f))
        assertTrue(metrics(842f, 595f).hasVerifiedPdfSourceMetrics(842f, 595f))
        assertFalse(metrics(612f, 792f).hasVerifiedPdfSourceMetrics(842f, 595f))
    }

    private fun metrics(width: Float, height: Float) = PageBackgroundData(
        kind = PageBackgroundKind.PDF_PAGE,
        pdfSourceWidth = width,
        pdfSourceHeight = height,
        pdfSourceMetricsVersion = 1,
    )
}
