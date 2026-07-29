package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PdfDisplayLeaseManagerTest {
    @Test
    fun completeHighQualityLeaseDoesNotRegressDuringSettle() {
        val manager = PdfDisplayLeaseManager()
        val high = candidate(PdfRenderQuality.HIGH, complete = true)
        manager.resolve(high)

        val settledFallback = manager.resolve(
            candidate(
                quality = PdfRenderQuality.MEDIUM,
                complete = true,
                retainedKeysAvailable = true,
                generation = 2L,
            )
        )

        assertTrue(settledFallback.retainedPreviousHighQuality)
        assertEquals(PdfRenderQuality.HIGH, settledFallback.lease.quality)
        assertNull(settledFallback.lease.downgradeReason)
    }

    @Test
    fun evictionAllowsDowngradeWithExplicitReason() {
        val manager = PdfDisplayLeaseManager()
        manager.resolve(candidate(PdfRenderQuality.HIGH, complete = true))

        val downgraded = manager.resolve(
            candidate(
                quality = PdfRenderQuality.LOW,
                complete = true,
                retainedKeysAvailable = false,
                generation = 2L,
            )
        )

        assertEquals(PdfRenderQuality.LOW, downgraded.lease.quality)
        assertEquals(PdfDisplayDowngradeReason.HighQualityResourceEvicted, downgraded.lease.downgradeReason)
    }

    @Test
    fun newerCompleteHighQualityLeaseAtomicallyReplacesOlderGeneration() {
        val manager = PdfDisplayLeaseManager()
        manager.resolve(candidate(PdfRenderQuality.HIGH, complete = true, generation = 1L))

        val newer = manager.resolve(candidate(PdfRenderQuality.HIGH, complete = true, generation = 2L))

        assertEquals(2L, newer.lease.sceneGeneration)
        assertEquals(PdfRenderQuality.HIGH, newer.lease.quality)
        assertTrue(!newer.retainedPreviousHighQuality)

        val stale = manager.resolve(candidate(PdfRenderQuality.HIGH, complete = true, generation = 1L))
        assertEquals(2L, stale.lease.sceneGeneration)
        assertTrue(stale.retainedPreviousHighQuality)
    }

    @Test
    fun visibleFallbackHasOneGenerationOfGraceUntilTheNewViewportDraws() {
        val registry = PdfVisibleFallbackLeaseRegistry()
        val fallback = candidate(PdfRenderQuality.LOW, complete = true).bitmapKeys.single()

        registry.handoff(viewportId = 10L, generation = 1L)
        registry.protect(viewportId = 10L, generation = 1L, key = fallback)
        registry.handoff(viewportId = 10L, generation = 1L)

        assertTrue(registry.contains(fallback))

        registry.handoff(viewportId = 10L, generation = 2L)

        assertTrue(registry.contains(fallback))

        registry.handoff(viewportId = 10L, generation = 3L)

        assertTrue(!registry.contains(fallback))
    }

    private fun candidate(
        quality: PdfRenderQuality,
        complete: Boolean,
        retainedKeysAvailable: Boolean = true,
        generation: Long = 1L,
    ): PdfDisplayLeaseCandidate {
        val identity = PdfPageIdentity(1L, "page.pdf", 0)
        val bitmapKey = PdfRenderRequest(
            identity = identity,
            sourceFile = File("page.pdf"),
            widthPx = 256,
            heightPx = 256,
            quality = quality,
            scaleBucket = 1f,
            visible = true,
            nearVisible = true,
        ).cacheKey()
        return PdfDisplayLeaseCandidate(
            key = PdfDisplayLeaseKey(10L, identity),
            quality = quality,
            scaleBucket = 1f,
            sceneGeneration = generation,
            sourceRevision = PdfSourceRevision("page.pdf", 5L, 5L),
            coverageRegion = PdfPageTileRect(0f, 0f, 100f, 100f),
            bitmapKeys = setOf(bitmapKey),
            isComplete = complete,
            retainedBitmapKeysAvailable = retainedKeysAvailable,
        )
    }
}
