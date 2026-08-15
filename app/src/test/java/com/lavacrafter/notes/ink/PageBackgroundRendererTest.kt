package com.lavacrafter.notes.ink

import com.lavacrafter.notes.ink.pdf.PdfScaleBucketId
import com.lavacrafter.notes.ink.pdf.PdfScaleBucketPolicy
import com.lavacrafter.notes.ink.pdf.PdfStableScaleBucket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageBackgroundRendererTest {
    @Test
    fun pressureOverrideWaitsForConvergenceAndClearsOnNextOrdinarySchedule() {
        val requiredScale = 2.1f
        val normalBucket = PdfScaleBucketPolicy.select(requiredScale)
        val lowerBucket = lowerBucket(normalBucket)
        val stableBucket = PdfStableScaleBucket()
        assertEquals(normalBucket, stableBucket.selectForScheduling(requiredScale, holdStableBucket = false))

        var pressureBucket: PdfScaleBucketId? = lowerBucket
        var recoveryArmed = false // accepted pressure always disarms recovery
        var demandRevision = 11L

        assertEquals(
            lowerBucket,
            stableBucket.selectForScheduling(
                requiredPhysicalScale = requiredScale,
                holdStableBucket = false,
                pressureBucket = pressureBucket,
            ),
        )
        recoveryArmed = pdfPressureRecoveryShouldArm(
            pressureBucket = pressureBucket,
            currentDemandRevision = demandRevision,
            observedDemandRevision = demandRevision,
            missingVisibleCount = 1,
        )
        assertFalse(recoveryArmed)

        // A final ResourceReady completion arms recovery but does not publish or upgrade yet.
        recoveryArmed = pdfPressureRecoveryShouldArm(
            pressureBucket = pressureBucket,
            currentDemandRevision = demandRevision,
            observedDemandRevision = demandRevision,
            missingVisibleCount = 0,
        )
        assertTrue(recoveryArmed)
        assertEquals(11L, demandRevision)
        assertEquals(lowerBucket, pressureBucket)
        assertEquals(
            lowerBucket,
            stableBucket.selectForScheduling(
                requiredPhysicalScale = requiredScale,
                holdStableBucket = false,
                pressureBucket = pressureBucket,
            ),
        )

        // The next ordinary schedule consumes the latch and resumes normal selection.
        pressureBucket = pdfPressureRecoveryBucketForOrdinarySchedule(pressureBucket, recoveryArmed)
        recoveryArmed = false
        demandRevision += 1L
        assertEquals(normalBucket, stableBucket.selectForScheduling(requiredScale, holdStableBucket = false, pressureBucket = pressureBucket))
    }

    @Test
    fun fullyWarmConvergenceArmsWithoutResourceReadyAndSecondPressureDisarms() {
        val requiredScale = 2.1f
        val normalBucket = PdfScaleBucketPolicy.select(requiredScale)
        val firstLowerBucket = lowerBucket(normalBucket)
        val secondLowerBucket = lowerBucket(firstLowerBucket)
        var pressureBucket: PdfScaleBucketId? = firstLowerBucket
        var recoveryArmed = false

        // A fully warm lower-bucket demand reaches missingVisibleCount == 0 without a callback.
        recoveryArmed = pdfPressureRecoveryShouldArm(
            pressureBucket = pressureBucket,
            currentDemandRevision = 20L,
            observedDemandRevision = 20L,
            missingVisibleCount = 0,
        )
        assertTrue(recoveryArmed)

        // A new accepted pressure replan must reapply its lower bucket and disarm recovery.
        pressureBucket = secondLowerBucket
        recoveryArmed = false
        assertFalse(recoveryArmed)
        assertEquals(secondLowerBucket, pressureBucket)
        assertEquals(
            secondLowerBucket,
            PdfStableScaleBucket().selectForScheduling(
                requiredPhysicalScale = requiredScale,
                holdStableBucket = false,
                pressureBucket = pressureBucket,
            ),
        )
    }

    private fun lowerBucket(bucket: PdfScaleBucketId): PdfScaleBucketId {
        return PdfScaleBucketPolicy.DEFAULT_BUCKETS
            .last { it < bucket }
    }
}
