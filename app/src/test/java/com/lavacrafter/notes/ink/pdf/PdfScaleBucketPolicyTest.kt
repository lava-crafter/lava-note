// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfScaleBucketPolicyTest {
    @Test
    fun selectsCanonicalHighScaleCeilingsAndHasTenTimesBucket() {
        assertEquals(PdfScaleBucketId(6_750), PdfScaleBucketPolicy.select(6.75f))
        assertEquals(PdfScaleBucketId(8_437), PdfScaleBucketPolicy.select(6.751f))
        assertEquals(PdfScaleBucketId(10_000), PdfScaleBucketPolicy.select(8.438f))
        assertTrue(PdfScaleBucketPolicy.DEFAULT_BUCKETS.contains(PdfScaleBucketId(10_000)))
    }

    @Test
    fun adjacentBucketsStayWithinMaximumLinearOversamplingRatio() {
        assertTrue(PdfScaleBucketPolicy.DEFAULT_BUCKETS.zipWithNext().all { (lower, upper) ->
            upper.rasterScale / lower.rasterScale <= PdfScaleBucketPolicy.MAX_LINEAR_OVERSAMPLING
        })
    }
}
