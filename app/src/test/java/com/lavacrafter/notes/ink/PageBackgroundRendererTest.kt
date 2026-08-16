package com.lavacrafter.notes.ink

import com.lavacrafter.notes.ink.pdf.PdfScaleBucketId
import com.lavacrafter.notes.ink.pdf.PdfScaleBucketPolicy
import com.lavacrafter.notes.ink.pdf.PdfStableScaleBucket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PageBackgroundRendererTest {
    @Test
    fun pressureOverridePersistsAcrossOrdinarySchedulesAtSameNormalBucket() {
        val requiredScale = 2.1f
        val normalBucket = PdfScaleBucketPolicy.select(requiredScale)
        val lowerBucket = lowerBucket(normalBucket)
        val stableBucket = PdfStableScaleBucket()
        assertEquals(normalBucket, stableBucket.selectForScheduling(requiredScale, holdStableBucket = false))

        val pressureBucket: PdfScaleBucketId? = lowerBucket

        assertEquals(
            lowerBucket,
            stableBucket.selectForScheduling(
                requiredPhysicalScale = requiredScale,
                holdStableBucket = false,
                pressureBucket = pressureBucket,
            ),
        )
        // Convergence does not change the fallback; later ordinary schedules retain it.
        assertEquals(
            lowerBucket,
            pdfPressureOverrideForNormalBucket(pressureBucket, normalBucket, normalBucket),
        )
        assertEquals(
            lowerBucket,
            pdfPressureOverrideForNormalBucket(pressureBucket, normalBucket, normalBucket),
        )
    }

    @Test
    fun pressureOverrideClearsWhenNormalBucketChanges() {
        val requiredScale = 2.1f
        val normalBucket = PdfScaleBucketPolicy.select(requiredScale)
        val lowerBucket = lowerBucket(normalBucket)
        val newNormalBucket = PdfScaleBucketPolicy.DEFAULT_BUCKETS.first { it > normalBucket }

        assertNull(pdfPressureOverrideForNormalBucket(lowerBucket, normalBucket, newNormalBucket))
        assertEquals(newNormalBucket, PdfStableScaleBucket().selectForScheduling(
            requiredPhysicalScale = newNormalBucket.rasterScale,
            holdStableBucket = false,
        ))
    }

    @Test
    fun secondPressureAtSameOriginLowersFallbackWithoutChangingOrigin() {
        val origin = PdfScaleBucketId(4_760)
        val firstFallback = PdfScaleBucketId(3_810)
        val secondFallback = PdfScaleBucketId(3_050)

        assertEquals(
            origin,
            pdfPressureOriginBucketForReplan(firstFallback, origin, secondFallback),
        )
        assertEquals(
            secondFallback,
            pdfPressureOverrideForNormalBucket(secondFallback, origin, origin),
        )
    }

    @Test
    fun zoomUnsettledDoesNotPrematurelyClearPressureOrigin() {
        val stableBucket = PdfStableScaleBucket()
        val origin = PdfScaleBucketId(4_760)
        val fallback = PdfScaleBucketId(3_810)
        assertEquals(origin, stableBucket.selectForScheduling(origin.rasterScale, holdStableBucket = false))

        val normalBucket = stableBucket.selectForScheduling(
            requiredPhysicalScale = PdfScaleBucketId(6_750).rasterScale,
            holdStableBucket = true,
        )
        assertEquals(origin, normalBucket)
        assertEquals(fallback, pdfPressureOverrideForNormalBucket(fallback, origin, normalBucket))
    }

    private fun lowerBucket(bucket: PdfScaleBucketId): PdfScaleBucketId {
        return PdfScaleBucketPolicy.DEFAULT_BUCKETS
            .last { it < bucket }
    }
}
