package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import com.lavacrafter.notes.ink.ScrollDirection

class PdfRenderRetryPolicyTest {
    @Test
    fun ordinaryErrorsUseBoundedExponentialBackoff() {
        assertEquals(PdfRenderRetryDirective.RetryAfter(2_000L), PdfRenderRetryPolicy.directive(PdfRenderFailureReason.RENDER_ERROR, 0))
        assertEquals(PdfRenderRetryDirective.RetryAfter(4_000L), PdfRenderRetryPolicy.directive(PdfRenderFailureReason.RENDER_ERROR, 1))
        assertEquals(PdfRenderRetryDirective.RetryAfter(30_000L), PdfRenderRetryPolicy.directive(PdfRenderFailureReason.RENDER_ERROR, 99))
    }

    @Test
    fun invalidStaleAndSpeculativeFailuresAreNotRetried() {
        assertEquals(PdfRenderRetryDirective.DoNotRetry, PdfRenderRetryPolicy.directive(PdfRenderFailureReason.INVALID_SOURCE_OR_PAGE, 0))
        assertEquals(PdfRenderRetryDirective.DoNotRetry, PdfRenderRetryPolicy.directive(PdfRenderFailureReason.STALE_OR_CANCELED, 0))
        assertEquals(PdfRenderRetryDirective.DoNotRetry, PdfRenderRetryPolicy.directive(PdfRenderFailureReason.CACHE_SPECULATIVE_NO_SPACE, 0))
    }

    @Test
    fun oomSplitsTileWithoutLoweringRequiredScale() {
        val request = request(width = 512, height = 384, actualScale = 4f, requiredScale = 4f)

        val children = PdfRenderRetryPolicy.splitForRetry(request)

        assertEquals(4, children.size)
        assertTrue(children.all { it.widthPx <= 256 && it.heightPx <= 192 })
        assertTrue(children.all { it.actualScaleBucket == 4f && it.requiredScaleBucket == 4f })
        assertEquals(request.widthPx * request.heightPx, children.sumOf { it.widthPx * it.heightPx })
        assertEquals(256, PdfRenderRetryPolicy.tileSizeCeilingFor(children))
    }

    @Test
    fun protectedBudgetRequestsImmediateWorkingSetRecompute() {
        assertEquals(
            PdfRenderRetryDirective.RecomputeWorkingSetNow,
            PdfRenderRetryPolicy.directive(PdfRenderFailureReason.CACHE_PROTECTED_BUDGET, 0),
        )
    }

    @Test
    fun requestRejectionPolicyRetriesQueuePressureButNotPermanentOversize() {
        assertEquals(
            PdfRenderRetryDirective.RetryAfter(2_000L),
            PdfRenderRetryPolicy.directive(PdfSnapshotRejectionReason.QUEUE_PRUNED, 0),
        )
        assertEquals(
            PdfRenderRetryDirective.DoNotRetry,
            PdfRenderRetryPolicy.directive(PdfSnapshotRejectionReason.BITMAP_TOO_LARGE, 0),
        )
        assertTrue(PdfRenderRetryPolicy.isExhausted(5))
    }

    @Test
    fun viewportGenerationChangeCancelsRetryEligibility() {
        val request = request(width = 256, height = 256, actualScale = 4f, requiredScale = 4f)
            .copy(viewportId = 8L)
        val current = PdfViewportContext(1L, 0, ScrollDirection.None, false, false, 4f, 11L, 0L)
        val moved = current.copy(generation = 12L)

        assertTrue(PdfRenderRetryDemandPolicy.isCurrentVisibleDemand(request, 11L, current))
        assertTrue(!PdfRenderRetryDemandPolicy.isCurrentVisibleDemand(request, 11L, moved))
    }

    private fun request(width: Int, height: Int, actualScale: Float, requiredScale: Float) = PdfRenderRequest(
        identity = PdfPageIdentity(1L, "/tmp/doc.pdf", 0),
        sourceFile = File("/tmp/doc.pdf"),
        widthPx = width,
        heightPx = height,
        quality = PdfRenderQuality.HIGH,
        scaleBucket = actualScale,
        requiredScaleBucket = requiredScale,
        visible = true,
        nearVisible = true,
    )
}
