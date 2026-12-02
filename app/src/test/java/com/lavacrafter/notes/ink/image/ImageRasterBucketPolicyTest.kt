// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageRasterBucketPolicyTest {
    @Test
    fun stablePhysicalRequirementUsesOneCanonicalBucket() {
        val first = ImageRasterBucketPolicy.bucketFor(500f, 300f, 1f)
        val nearby = ImageRasterBucketPolicy.bucketFor(505f, 300f, 1f)

        assertEquals(first, nearby)
    }

    @Test
    fun requirementPastBoundaryPromotesToNextBucket() {
        val lower = ImageRasterBucketPolicy.bucketForRequiredMaxDimension(600f)
        val promoted = ImageRasterBucketPolicy.bucketForRequiredMaxDimension(614f)

        assertTrue(promoted.maxDimensionPx > lower.maxDimensionPx)
    }

    @Test
    fun budgetAndDimensionLimitBoundTheTarget() {
        val bucket = ImageRasterBucketPolicy.bucketForRequiredMaxDimension(
            requiredMaxDimensionPx = 10_000f,
            cacheBudgetBytes = 1_024L * 1_024L,
            maxRasterDimensionPx = 4_096,
        )

        assertTrue(bucket.maxDimensionPx <= 256)
    }
}
