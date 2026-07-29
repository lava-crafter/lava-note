package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfSnapshotUiUpdatePolicyTest {
    @Test
    fun visibleForegroundRequestsPlanAndInvalidate() {
        assertEquals(
            PdfSnapshotUiUpdate(
                scheduleViewportPlan = true,
                invalidateCanvas = true,
            ),
            resolve(PdfRenderRequestClass.VISIBLE_FOREGROUND),
        )
    }

    @Test
    fun visibleFallbackRequestsPlanAndInvalidate() {
        assertEquals(
            PdfSnapshotUiUpdate(
                scheduleViewportPlan = true,
                invalidateCanvas = true,
            ),
            resolve(PdfRenderRequestClass.VISIBLE_FALLBACK),
        )
    }

    @Test
    fun motionRefinementRequestsPlanAndInvalidate() {
        assertEquals(
            PdfSnapshotUiUpdate(
                scheduleViewportPlan = true,
                invalidateCanvas = true,
            ),
            resolve(PdfRenderRequestClass.MOTION_REFINEMENT),
        )
    }

    @Test
    fun idleGuardBandDoesNotWakeCanvas() {
        assertEquals(
            PdfSnapshotUiUpdatePolicy.NONE,
            resolve(PdfRenderRequestClass.IDLE_GUARD_BAND),
        )
    }

    @Test
    fun nearbyPrefetchDoesNotWakeCanvas() {
        assertEquals(
            PdfSnapshotUiUpdatePolicy.NONE,
            resolve(PdfRenderRequestClass.NEARBY_PREFETCH),
        )
    }

    @Test
    fun irrelevantIdentityDoesNotWakeCanvas() {
        assertEquals(
            PdfSnapshotUiUpdatePolicy.NONE,
            PdfSnapshotUiUpdatePolicy.resolve(
                event = event(PdfRenderRequestClass.VISIBLE_FOREGROUND),
                identityIsCurrentlyRelevant = false,
            ),
        )
    }

    private fun resolve(requestClass: PdfRenderRequestClass): PdfSnapshotUiUpdate {
        return PdfSnapshotUiUpdatePolicy.resolve(
            event = event(requestClass),
            identityIsCurrentlyRelevant = true,
        )
    }

    private fun event(requestClass: PdfRenderRequestClass): PdfSnapshotCachedEvent {
        val identity = PdfPageIdentity(
            noteId = 1L,
            sourcePath = "document.pdf",
            pageIndex = 0,
        )
        return PdfSnapshotCachedEvent(
            cacheKey = PdfBitmapCacheKey(
                identity = identity,
                sourceRevision = PdfSourceRevision.unversioned(identity.sourcePath),
                widthPx = 256,
                heightPx = 256,
                quality = PdfRenderQuality.HIGH,
                scaleBucket = 2f,
                isWholePage = false,
            ),
            viewportId = 7L,
            generation = 3L,
            requestClass = requestClass,
            visible = !requestClass.isSpeculative,
            canvasPageIndex = 0,
        )
    }
}
