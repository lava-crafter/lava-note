package com.lavacrafter.notes.ink.pdf

import com.lavacrafter.notes.ink.ScrollDirection
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PdfGenerationRelevancePolicyTest {
    private val viewport = PdfViewportContext(
        noteId = 7L,
        currentCanvasPageIndex = 10,
        scrollDirection = ScrollDirection.Down,
        isFastScrolling = false,
        isInteracting = true,
        stableRenderScale = 1f,
        generation = 9L,
        lastUpdatedUptimeMs = 0L,
        viewportId = 44L,
    )

    @Test
    fun currentGenerationIsAccepted() {
        assertTrue(PdfGenerationRelevancePolicy.accepts(request(PdfRenderQuality.HIGH, 99), 9L, viewport))
    }

    @Test
    fun staleVisibleFallbackAndRefinementRemainUsefulInVisibleNeighborhood() {
        assertTrue(PdfGenerationRelevancePolicy.accepts(request(PdfRenderQuality.LOW, 14, PdfRenderRequestClass.VISIBLE_FALLBACK), 8L, viewport))
        assertTrue(PdfGenerationRelevancePolicy.accepts(request(PdfRenderQuality.MEDIUM, 6, PdfRenderRequestClass.VISIBLE_FALLBACK), 8L, viewport))
        assertTrue(PdfGenerationRelevancePolicy.accepts(request(PdfRenderQuality.HIGH, 14), 8L, viewport))
        assertTrue(PdfGenerationRelevancePolicy.accepts(request(PdfRenderQuality.NEAR_HIGH, 6, PdfRenderRequestClass.MOTION_REFINEMENT), 8L, viewport))
    }

    @Test
    fun staleNearbyClassesUseTheirBoundedQualityDistances() {
        assertTrue(PdfGenerationRelevancePolicy.accepts(request(PdfRenderQuality.HIGH, 11, PdfRenderRequestClass.NEARBY_PREFETCH), 8L, viewport))
        assertTrue(PdfGenerationRelevancePolicy.accepts(request(PdfRenderQuality.NEAR_HIGH, 13, PdfRenderRequestClass.NEARBY_PREFETCH), 8L, viewport))
        assertTrue(PdfGenerationRelevancePolicy.accepts(request(PdfRenderQuality.MEDIUM, 14, PdfRenderRequestClass.NEARBY_PREFETCH), 8L, viewport))
        assertTrue(PdfGenerationRelevancePolicy.accepts(request(PdfRenderQuality.LOW, 2, PdfRenderRequestClass.NEARBY_PREFETCH), 8L, viewport))
        assertTrue(PdfGenerationRelevancePolicy.accepts(
            request(PdfRenderQuality.MEDIUM, 18, PdfRenderRequestClass.NEARBY_PREFETCH),
            8L,
            viewport.copy(isFastScrolling = true),
        ))
    }

    @Test
    fun staleWorkRejectsWhenFarOrViewportContextDoesNotMatch() {
        assertFalse(PdfGenerationRelevancePolicy.accepts(request(PdfRenderQuality.LOW, 15, PdfRenderRequestClass.VISIBLE_FALLBACK), 8L, viewport))
        assertFalse(PdfGenerationRelevancePolicy.accepts(request(PdfRenderQuality.LOW, 19, PdfRenderRequestClass.NEARBY_PREFETCH), 8L, viewport))
        assertFalse(PdfGenerationRelevancePolicy.accepts(request(PdfRenderQuality.HIGH, 10), 8L, null))
        assertFalse(PdfGenerationRelevancePolicy.accepts(request(PdfRenderQuality.HIGH, 10, noteId = 8L), 8L, viewport))
        assertFalse(PdfGenerationRelevancePolicy.accepts(request(PdfRenderQuality.HIGH, 10), 8L, viewport.copy(viewportId = 45L)))
    }

    @Test
    fun viewportIdZeroRemainsAcceptedWithoutContext() {
        assertTrue(PdfGenerationRelevancePolicy.accepts(request(PdfRenderQuality.HIGH, 100, viewportId = 0L), 1L, null))
    }

    private fun request(
        quality: PdfRenderQuality,
        canvasPageIndex: Int,
        requestClass: PdfRenderRequestClass = PdfRenderRequestClass.VISIBLE_FOREGROUND,
        noteId: Long = 7L,
        viewportId: Long = 44L,
    ) = PdfRenderRequest(
        identity = PdfPageIdentity(noteId, "doc.pdf", canvasPageIndex),
        sourceFile = File("/tmp/doc.pdf"),
        canvasPageIndex = canvasPageIndex,
        widthPx = 1,
        heightPx = 1,
        quality = quality,
        scaleBucket = 1f,
        visible = requestClass != PdfRenderRequestClass.NEARBY_PREFETCH,
        nearVisible = true,
        isWholePage = quality == PdfRenderQuality.LOW || quality == PdfRenderQuality.MEDIUM,
        viewportId = viewportId,
        requestClass = requestClass,
    )
}
