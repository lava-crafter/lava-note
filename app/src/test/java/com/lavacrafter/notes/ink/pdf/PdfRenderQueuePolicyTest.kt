package com.lavacrafter.notes.ink.pdf

import com.lavacrafter.notes.ink.ScrollDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PdfRenderQueuePolicyTest {
    @Test
    fun highSoftBudgetDoesNotSerializeAtExactBudget() {
        assertEquals(2, PdfRenderQueuePolicy.maxActiveRendersForHighBudget(2, 100L, 100))
        assertEquals(1, PdfRenderQueuePolicy.maxActiveRendersForHighBudget(2, 101L, 100))
    }

    @Test
    fun comparatorUsesPriorityThenGenerationThenDistanceThenDirection() {
        val jobs = listOf(job(priority = 10, generation = 1, distance = 2f, directionBias = 0), job(priority = 10, generation = 2, distance = 9f, directionBias = -1), job(priority = 10, generation = 2, distance = 1f, directionBias = 1))
        assertEquals(1f, jobs.sortedWith(PdfRenderQueuePolicy.comparator).first().distanceToViewport)
    }

    @Test
    fun policyDropsStaleHighAndFarMediumWork() {
        val context = PdfViewportContext(1L, 2, ScrollDirection.None, false, false, 1f, 4L, 0L, viewportId = 11L)
        assertEquals(
            "stale_generation",
            PdfRenderQueuePolicy.dropReason(
                job(
                    PdfRenderQuality.HIGH,
                    generation = 3,
                    visible = false,
                    viewportId = 11L,
                    requestClass = PdfRenderRequestClass.NEARBY_PREFETCH,
                ),
                context,
            ),
        )
        assertEquals("medium_too_far(distance=5.0,max=4.0)", PdfRenderQueuePolicy.dropReason(job(PdfRenderQuality.MEDIUM, distance = 5f), context))
    }

    @Test
    fun nearHighIsRetainedForMediumMovementButDroppedForFastOrFarMovement() {
        val moving = PdfViewportContext(1L, 2, ScrollDirection.Down, false, true, 1f, 4L, 0L)
        val fast = moving.copy(isFastScrolling = true)

        assertNull(PdfRenderQueuePolicy.dropReason(job(PdfRenderQuality.NEAR_HIGH, distance = 2f), moving))
        assertEquals("near_high_too_fast", PdfRenderQueuePolicy.dropReason(job(PdfRenderQuality.NEAR_HIGH, distance = 2f), fast))
        assertEquals(
            "near_high_too_far(distance=4.0,max=3.0)",
            PdfRenderQueuePolicy.dropReason(job(PdfRenderQuality.NEAR_HIGH, distance = 4f), moving),
        )
    }

    @Test
    fun policyRetainsFarVisibleWholePageFallbacksButDropsFarPrefetches() {
        val context = PdfViewportContext(1L, 2, ScrollDirection.None, false, false, 1f, 4L, 0L)

        assertNull(PdfRenderQueuePolicy.dropReason(job(PdfRenderQuality.MEDIUM, distance = 5f, isWholePage = true), context))
        assertNull(PdfRenderQueuePolicy.dropReason(job(PdfRenderQuality.LOW, distance = 9f, isWholePage = true), context))
        assertEquals(
            "medium_too_far(distance=5.0,max=4.0)",
            PdfRenderQueuePolicy.dropReason(job(PdfRenderQuality.MEDIUM, distance = 5f, isWholePage = true, visible = false), context),
        )
        assertEquals(
            "low_too_far(distance=9.0,max=8.0)",
            PdfRenderQueuePolicy.dropReason(job(PdfRenderQuality.LOW, distance = 9f, isWholePage = true, visible = false), context),
        )
    }

    @Test
    fun visibleIncomingRequestReplacesEquivalentNonVisibleQueuedRequest() {
        val existing = job(priority = 10, generation = 4, visible = false)
        val incoming = job(priority = 10, generation = 4, visible = true)

        assertTrue(PdfRenderQueuePolicy.shouldReplaceQueuedJob(existing, incoming))
        assertFalse(PdfRenderQueuePolicy.shouldReplaceQueuedJob(incoming, existing))
        assertFalse(PdfRenderQueuePolicy.shouldReplaceQueuedJob(existing.copy(generation = 5), incoming))
    }

    @Test
    fun visibleRequestSupersedesOnlySpeculativeOrGuardBandInFlightWork() {
        val visible = job(
            quality = PdfRenderQuality.MEDIUM,
            visible = true,
            requestClass = PdfRenderRequestClass.VISIBLE_FALLBACK,
        )
        val nearbyPrefetch = visible.copy(
            request = visible.request.copy(
                visible = false,
                requestClass = PdfRenderRequestClass.NEARBY_PREFETCH,
            ),
        )
        val guardBand = visible.copy(
            request = visible.request.copy(
                visible = false,
                requestClass = PdfRenderRequestClass.IDLE_GUARD_BAND,
            ),
        )

        assertTrue(PdfRenderQueuePolicy.shouldSupersedeInFlightJob(nearbyPrefetch, visible))
        assertTrue(PdfRenderQueuePolicy.shouldSupersedeInFlightJob(guardBand, visible))
        assertFalse(PdfRenderQueuePolicy.shouldSupersedeInFlightJob(visible, visible))
        assertFalse(PdfRenderQueuePolicy.shouldSupersedeInFlightJob(visible, nearbyPrefetch))
    }

    @Test
    fun higherPriorityOrGenerationIncomingRequestStillReplacesQueuedRequest() {
        val existing = job(priority = 10, generation = 4)

        assertTrue(PdfRenderQueuePolicy.shouldReplaceQueuedJob(existing, job(priority = 11, generation = 4, visible = false)))
        assertTrue(PdfRenderQueuePolicy.shouldReplaceQueuedJob(existing, job(priority = 10, generation = 5, visible = false)))
    }

    @Test
    fun queueTrimmingRetainsCenterAndNewestHighPriorityJobs() {
        val jobs = (0 until 14).map { index ->
            job(
                quality = PdfRenderQuality.HIGH,
                priority = if (index == 0) 100 else 90 - index,
                generation = if (index < 12) 4L else 3L,
                distance = index.toFloat(),
            )
        }

        val dropped = PdfRenderQueuePolicy.jobsToDrop(jobs, maximumRetained = 12)

        assertEquals(2, dropped.size)
        assertFalse(jobs.first() in dropped)
        assertEquals(setOf(12f, 13f), dropped.map { it.distanceToViewport }.toSet())
    }

    @Test
    fun queueTrimmingNeverPrefersSpeculativeHighOverVisibleForegroundHigh() {
        val foreground = job(
            quality = PdfRenderQuality.HIGH,
            priority = 1,
            visible = true,
            requestClass = PdfRenderRequestClass.VISIBLE_FOREGROUND,
        )
        val speculative = job(
            quality = PdfRenderQuality.HIGH,
            priority = 200,
            visible = false,
            requestClass = PdfRenderRequestClass.NEARBY_PREFETCH,
        )

        val dropped = PdfRenderQueuePolicy.jobsToDrop(listOf(foreground, speculative), maximumRetained = 1)

        assertTrue(speculative in dropped)
        assertFalse(foreground in dropped)
    }

    @Test
    fun onlyOneSpeculativeJobMayUseTheTwoRenderSlots() {
        assertTrue(PdfRenderRequestClass.IDLE_GUARD_BAND.isSpeculative)
        assertTrue(PdfRenderRequestClass.NEARBY_PREFETCH.isSpeculative)
        assertFalse(PdfRenderRequestClass.VISIBLE_FOREGROUND.isSpeculative)
        assertTrue(PdfRenderQueuePolicy.canLaunch(PdfRenderRequestClass.NEARBY_PREFETCH, activeSpeculativeCount = 0))
        assertFalse(PdfRenderQueuePolicy.canLaunch(PdfRenderRequestClass.NEARBY_PREFETCH, activeSpeculativeCount = 1))
        assertFalse(PdfRenderQueuePolicy.canLaunch(PdfRenderRequestClass.IDLE_GUARD_BAND, activeSpeculativeCount = 1))
        assertTrue(PdfRenderQueuePolicy.canLaunch(PdfRenderRequestClass.VISIBLE_FOREGROUND, activeSpeculativeCount = 1))
        assertTrue(PdfRenderQueuePolicy.canLaunch(PdfRenderRequestClass.VISIBLE_FALLBACK, activeSpeculativeCount = 1))
    }

    @Test
    fun snapshotAdmissionRejectsOversizeRequestsAndAcceptsExactBucketFit() {
        val bucketBytes = 16 * 1024 * 1024

        assertTrue(PdfRenderQueuePolicy.canAdmitSnapshot(2048, 2048, bucketBytes))
        assertFalse(PdfRenderQueuePolicy.canAdmitSnapshot(2049, 2048, bucketBytes))
        assertTrue(PdfRenderQueuePolicy.canAdmitSnapshot(bucketBytes, bucketBytes))
        assertFalse(PdfRenderQueuePolicy.canAdmitSnapshot(bucketBytes + 1, bucketBytes))
    }

    @Test
    fun speculativeLimitUsesEachQualitySoftBudgetRatherThanPhysicalCapacity() {
        PdfRenderQuality.entries.forEach { quality ->
            assertEquals(
                20L,
                PdfRenderQueuePolicy.speculativeLimitBytes(
                    quality = quality,
                    softBudgetBytes = 20,
                    physicalMaxBytes = 100,
                ),
            )
        }
        assertEquals(
            10L,
            PdfRenderQueuePolicy.speculativeLimitBytes(
                quality = PdfRenderQuality.HIGH,
                softBudgetBytes = 20,
                physicalMaxBytes = 10,
            ),
        )
    }

    @Test
    fun prefetchInsertionWithoutEvictionRespectsCapacityAndSameKeyReplacement() {
        assertTrue(
            PdfRenderQueuePolicy.canInsertWithoutEviction(
                currentBytes = 60L,
                existingBytes = 0L,
                incomingBytes = 30L,
                maxBytes = 100L,
            ),
        )
        assertTrue(
            PdfRenderQueuePolicy.canInsertWithoutEviction(
                currentBytes = 60L,
                existingBytes = 0L,
                incomingBytes = 40L,
                maxBytes = 100L,
            ),
        )
        assertFalse(
            PdfRenderQueuePolicy.canInsertWithoutEviction(
                currentBytes = 60L,
                existingBytes = 0L,
                incomingBytes = 41L,
                maxBytes = 100L,
            ),
        )
        assertTrue(
            PdfRenderQueuePolicy.canInsertWithoutEviction(
                currentBytes = 100L,
                existingBytes = 40L,
                incomingBytes = 40L,
                maxBytes = 100L,
            ),
        )
        assertFalse(
            PdfRenderQueuePolicy.canInsertWithoutEviction(
                currentBytes = Long.MAX_VALUE,
                existingBytes = 0L,
                incomingBytes = 1L,
                maxBytes = Long.MAX_VALUE,
            ),
        )
        assertEquals(Long.MAX_VALUE, PdfRenderQueuePolicy.estimatedBitmapBytes(Int.MAX_VALUE, Int.MAX_VALUE))
    }

    @Test
    fun speculativeActualAllocationIsRejectedWithoutEviction() {
        val limit = 100L
        assertTrue(
            PdfRenderQueuePolicy.canInsertWithoutEviction(
                currentBytes = 70L,
                existingBytes = 0L,
                incomingBytes = 30L,
                maxBytes = limit,
            ),
        )
        assertFalse(
            PdfRenderQueuePolicy.canInsertWithoutEviction(
                currentBytes = 70L,
                existingBytes = 0L,
                incomingBytes = 31L,
                maxBytes = limit,
            ),
        )
    }

    @Test
    fun mediumMotionFallbackAdmissionAcceptsIdleSlowViewportAndRejectsPressureOrSpeed() {
        assertTrue(
            PdfRenderQueuePolicy.shouldAdmitMediumMotionFallback(
                estimatedRenderMs = 40.0,
                queuedAndActiveCount = 0,
                pagesPerSecond = 0.5f,
            ),
        )
        assertFalse(
            PdfRenderQueuePolicy.shouldAdmitMediumMotionFallback(
                estimatedRenderMs = 80.0,
                queuedAndActiveCount = 5,
                pagesPerSecond = 0.5f,
            ),
        )
        assertFalse(
            PdfRenderQueuePolicy.shouldAdmitMediumMotionFallback(
                estimatedRenderMs = 100.0,
                queuedAndActiveCount = 0,
                pagesPerSecond = 12f,
            ),
        )
    }

    @Test
    fun viewportCancellationDoesNotAffectAnotherViewport() {
        val first = job(quality = PdfRenderQuality.HIGH, viewportId = 11L)
        val second = job(quality = PdfRenderQuality.HIGH, viewportId = 22L)

        assertTrue(PdfRenderQueuePolicy.matchesViewportCancellation(first, noteId = 1L, viewportId = 11L, includeForeground = true))
        assertFalse(PdfRenderQueuePolicy.matchesViewportCancellation(second, noteId = 1L, viewportId = 11L, includeForeground = true))
    }

    @Test
    fun speculativeOnlyCancellationIncludesIdleGuardBand() {
        val guardBand = job(
            quality = PdfRenderQuality.HIGH,
            viewportId = 11L,
            visible = false,
            requestClass = PdfRenderRequestClass.IDLE_GUARD_BAND,
        )

        assertTrue(PdfRenderQueuePolicy.matchesViewportCancellation(guardBand, 1L, 11L, includeForeground = false))
    }

    @Test
    fun prefetchOnlyCancellationKeepsForegroundWork() {
        val foreground = job(quality = PdfRenderQuality.HIGH, viewportId = 11L)
        val prefetch = job(
            quality = PdfRenderQuality.HIGH,
            viewportId = 11L,
            requestClass = PdfRenderRequestClass.NEARBY_PREFETCH,
        )

        assertFalse(PdfRenderQueuePolicy.matchesViewportCancellation(foreground, 1L, 11L, includeForeground = false))
        assertTrue(PdfRenderQueuePolicy.matchesViewportCancellation(prefetch, 1L, 11L, includeForeground = false))
    }

    @Test
    fun panGenerationRetainsRelevantVisibleHighAndDropsIrrelevantSpeculativeHigh() {
        val visible = job(
            quality = PdfRenderQuality.HIGH,
            viewportId = 11L,
            requestClass = PdfRenderRequestClass.VISIBLE_FOREGROUND,
        )
        val speculative = job(
            quality = PdfRenderQuality.HIGH,
            viewportId = 11L,
            visible = false,
            requestClass = PdfRenderRequestClass.NEARBY_PREFETCH,
        )

        val newerViewport = PdfViewportContext(1L, 2, ScrollDirection.Down, false, true, 1f, 1L, 0L, viewportId = 11L)
        assertNull(PdfRenderQueuePolicy.dropReason(visible, newerViewport))
        assertEquals("stale_generation", PdfRenderQueuePolicy.dropReason(speculative, newerViewport))
    }

    @Test
    fun visibleLeaseOutranksGuardBandAndDirectionalPrefetchRetention() {
        val visible = PdfCachedSnapshotMetadata(
            requestClass = PdfRenderRequestClass.VISIBLE_FOREGROUND,
            visible = true,
            nearVisible = true,
        )
        val guardBand = visible.copy(
            requestClass = PdfRenderRequestClass.IDLE_GUARD_BAND,
            visible = false,
        )
        val directionalPrefetch = visible.copy(
            requestClass = PdfRenderRequestClass.NEARBY_PREFETCH,
            visible = false,
        )

        assertTrue(PdfRenderMemoryPolicy.retentionRank(visible, visibleLease = true) > PdfRenderMemoryPolicy.retentionRank(guardBand, false))
        assertTrue(PdfRenderMemoryPolicy.retentionRank(guardBand, false) > PdfRenderMemoryPolicy.retentionRank(directionalPrefetch, false))
    }

    @Test
    fun protectedOldTileDoesNotBlockSmallerVisibleReplacementWithinHardCeiling() {
        val usage = PdfProcessMemoryUsage(
            pdfResidentBytes = 80L,
            inFlightBytes = 0L,
            retiredPdfBytes = 0L,
            historyBytes = 10L,
        )

        assertTrue(
            PdfRenderMemoryPolicy.canAdmitVisibleHighOverSoftBudget(
                currentHighBytes = 80L,
                incomingBytes = 10L,
                highSoftBudgetBytes = 80L,
                usageBeforeIncoming = usage,
                hardCeilingBytes = 120L,
            ),
        )
        assertFalse(
            PdfRenderMemoryPolicy.canAdmitVisibleHighOverSoftBudget(
                currentHighBytes = 80L,
                incomingBytes = 31L,
                highSoftBudgetBytes = 80L,
                usageBeforeIncoming = usage,
                hardCeilingBytes = 120L,
            ),
        )
    }

    @Test
    fun hardCeilingIncludesInFlightRetiredAndHistoryBytes() {
        val usage = PdfProcessMemoryUsage(
            pdfResidentBytes = 40L,
            inFlightBytes = 20L,
            retiredPdfBytes = 10L,
            historyBytes = 25L,
        )

        assertTrue(PdfRenderMemoryPolicy.canReserve(usage, incomingBytes = 5L, hardCeilingBytes = 100L))
        assertFalse(PdfRenderMemoryPolicy.canReserve(usage, incomingBytes = 6L, hardCeilingBytes = 100L))
        assertEquals(1, PdfRenderMemoryPolicy.maxActiveRenders(usage, hardCeilingBytes = 100L))
    }

    @Test
    fun guardBandMetadataIsSpeculativeButOutranksDirectionalPrefetchRetention() {
        val metadata = PdfCachedSnapshotMetadata(
            requestClass = PdfRenderRequestClass.IDLE_GUARD_BAND,
            visible = false,
            nearVisible = true,
        )

        assertTrue(metadata.speculative)
        assertEquals(1, PdfRenderMemoryPolicy.retentionRank(metadata, visibleLease = false))
        assertEquals(4, PdfRenderMemoryPolicy.retentionRank(metadata, visibleLease = true))
    }

    private fun job(quality: PdfRenderQuality = PdfRenderQuality.LOW, priority: Int = 1, generation: Long = 0, distance: Float = 0f, directionBias: Int = 0, isWholePage: Boolean = false, visible: Boolean = true, viewportId: Long = 0L, requestClass: PdfRenderRequestClass = PdfRenderRequestClass.VISIBLE_FOREGROUND) = PdfRenderJob(
        PdfRenderRequest(PdfPageIdentity(1L, "doc.pdf", 0), File("/tmp/doc.pdf"), canvasPageIndex = 0, widthPx = 1, heightPx = 1, quality = quality, scaleBucket = 1f, visible = visible, nearVisible = true, isWholePage = isWholePage, viewportId = viewportId, requestClass = requestClass),
        priority, generation, distance, directionBias, 0L,
    )
}
