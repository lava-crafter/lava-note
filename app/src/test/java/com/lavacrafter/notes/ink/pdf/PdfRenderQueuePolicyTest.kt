package com.lavacrafter.notes.ink.pdf

import com.lavacrafter.notes.ink.ScrollDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

class PdfRenderQueuePolicyTest {
    @Test
    fun comparatorUsesPriorityThenGenerationThenDistanceThenDirection() {
        val jobs = listOf(job(priority = 10, generation = 1, distance = 2f, directionBias = 0), job(priority = 10, generation = 2, distance = 9f, directionBias = -1), job(priority = 10, generation = 2, distance = 1f, directionBias = 1))
        assertEquals(1f, jobs.sortedWith(PdfRenderQueuePolicy.comparator).first().distanceToViewport)
    }

    @Test
    fun policyDropsStaleHighAndFarMediumWork() {
        val context = PdfViewportContext(1L, 2, ScrollDirection.None, false, false, 1f, 4L, 0L)
        assertEquals("stale_generation", PdfRenderQueuePolicy.dropReason(job(PdfRenderQuality.HIGH, generation = 3), context))
        assertEquals("medium_too_far(distance=5.0,max=4.0)", PdfRenderQueuePolicy.dropReason(job(PdfRenderQuality.MEDIUM, distance = 5f), context))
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

    private fun job(quality: PdfRenderQuality = PdfRenderQuality.LOW, priority: Int = 1, generation: Long = 0, distance: Float = 0f, directionBias: Int = 0) = PdfRenderJob(
        PdfRenderRequest(PdfPageIdentity(1L, "doc.pdf", 0), File("/tmp/doc.pdf"), canvasPageIndex = 0, widthPx = 1, heightPx = 1, quality = quality, scaleBucket = 1f, visible = true, nearVisible = true),
        priority, generation, distance, directionBias, 0L,
    )
}
