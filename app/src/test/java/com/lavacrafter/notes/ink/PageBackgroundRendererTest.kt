package com.lavacrafter.notes.ink

import com.lavacrafter.notes.ink.pdf.PdfBaseKey
import com.lavacrafter.notes.ink.pdf.PdfPageIdentity
import com.lavacrafter.notes.ink.pdf.PdfRasterRequest
import com.lavacrafter.notes.ink.pdf.PdfScaleBucketId
import com.lavacrafter.notes.ink.pdf.PdfScaleBucketPolicy
import com.lavacrafter.notes.ink.pdf.PdfSourceRevision
import com.lavacrafter.notes.ink.pdf.PdfStableScaleBucket
import com.lavacrafter.notes.ink.pdf.PdfViewportMotionState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageBackgroundRendererTest {
    @Test
    fun subTileViewportSamplesDoNotChangePdfRasterWork() {
        val source = File("/notes/7/pdf/document.pdf")
        val revision = PdfSourceRevision(source.absolutePath, 1_024L, 200L)
        val request = PdfRasterRequest.base(
            PdfBaseKey(PdfPageIdentity(7L, "pdf/document.pdf", 3), revision),
            source,
            1_000f,
            1_400f,
        )
        val signature = PageBackgroundRenderer.PdfDemandSignature(
            viewportId = 8L,
            viewportGeneration = 12L,
            motionState = PdfViewportMotionState.SETTLED,
            selectedBucket = PdfScaleBucketId(2_000),
            visibleBase = listOf(request),
            visibleHigh = emptyList(),
            guardHigh = emptyList(),
            nearPageBase = emptyList(),
        )

        assertTrue(signature.sameRasterWorkAs(signature.copy(viewportGeneration = 13L)))
        assertFalse(signature.sameRasterWorkAs(signature.copy(viewportId = 9L)))
        assertFalse(signature.sameRasterWorkAs(signature.copy(selectedBucket = PdfScaleBucketId(1_600))))
        assertFalse(signature.sameRasterWorkAs(signature.copy(visibleBase = emptyList())))
    }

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

    @Test
    fun bucketChangePromotesPreviousTargetToPresentationFallback() {
        val previousTarget = PdfScaleBucketId(3_810)
        val newTarget = PdfScaleBucketId(4_760)

        assertEquals(
            previousTarget,
            pdfPresentationFallbackForTargetTransition(previousTarget, newTarget, null),
        )
    }

    @Test
    fun sameBucketDoesNotCreateOrReplacePresentationFallback() {
        val target = PdfScaleBucketId(4_760)
        val existingFallback = PdfScaleBucketId(3_810)

        assertEquals(
            existingFallback,
            pdfPresentationFallbackForTargetTransition(target, target, existingFallback),
        )
    }

    @Test
    fun secondBucketChangeReplacesOlderPresentationFallback() {
        val previousTarget = PdfScaleBucketId(4_760)
        val newTarget = PdfScaleBucketId(5_950)
        val olderFallback = PdfScaleBucketId(3_810)

        assertEquals(
            previousTarget,
            pdfPresentationFallbackForTargetTransition(previousTarget, newTarget, olderFallback),
        )
    }

    @Test
    fun presentationDrawOrderPlacesFallbackBeforeTarget() {
        val fallback = PdfScaleBucketId(3_810)
        val target = PdfScaleBucketId(4_760)

        assertEquals(listOf(target), pdfPresentationDrawBuckets(target, null))
        assertEquals(listOf(fallback, target), pdfPresentationDrawBuckets(target, fallback))
        assertEquals(listOf(target), pdfPresentationDrawBuckets(target, target))
    }

    @Test
    fun pressureReplanPromotesFailedTargetToPresentationFallback() {
        val failedTarget = PdfScaleBucketId(4_760)
        val pressureTarget = PdfScaleBucketId(3_810)

        assertEquals(
            failedTarget,
            pdfPresentationFallbackForTargetTransition(failedTarget, pressureTarget, null),
        )
    }

    private fun lowerBucket(bucket: PdfScaleBucketId): PdfScaleBucketId {
        return PdfScaleBucketPolicy.DEFAULT_BUCKETS
            .last { it < bucket }
    }
}
