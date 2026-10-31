package com.lavacrafter.notes.ink.pdf

import android.graphics.RectF
import com.lavacrafter.notes.model.PageLayout
import kotlin.math.abs
import kotlin.math.hypot

enum class PdfViewportMotionState {
    SETTLED,
    SMALL_MOVE,
    MEDIUM_MOVE,
    FAR_OR_FAST_MOVE,
    ZOOM_UNSETTLED,
    REALTIME_INK,
}

data class PdfViewportMotionSnapshot(
    val state: PdfViewportMotionState,
    val anchorPageIndex: Int?,
    val currentPageIndex: Int?,
    val pageDistance: Int,
    val screenfulDistance: Float,
    val pagesPerSecond: Float,
    /**
     * The shared tracker's quality class still requires visible HIGH (High or NearHigh) while far, fast or
     * zooming; only the far-fast scrollbar viewport is exempt (Phase 7 P7-D, §17.15). The standalone tracker
     * leaves it false.
     */
    val highRequiredWhileMoving: Boolean = false,
) {
    companion object {
        val Settled = PdfViewportMotionSnapshot(
            state = PdfViewportMotionState.SETTLED,
            anchorPageIndex = null,
            currentPageIndex = null,
            pageDistance = 0,
            screenfulDistance = 0f,
            pagesPerSecond = 0f,
        )
    }
}

/** The complete PDF-internal scheduler policy used by the PDF Tile renderer. */
internal data class PdfMotionPlan(
    val enqueueNewVisibleHigh: Boolean,
    val retainPendingVisibleHigh: Boolean,
    val guardPolicy: PdfTileGuardPolicy,
    val holdStableScaleBucket: Boolean,
    val prefetchAdjacentBase: Boolean,
)

/**
 * Maps the public motion classifier to the deliberately small PDF Tile scheduler surface.
 * Cached HIGH is a draw-path concern and is therefore never required by this demand plan.
 */
internal object PdfMotionPolicy {
    fun planFor(
        state: PdfViewportMotionState,
        speculativeWorkAllowed: Boolean = true,
        highRequiredWhileMoving: Boolean = false,
    ): PdfMotionPlan {
        val plan = when (state) {
        PdfViewportMotionState.SETTLED -> PdfMotionPlan(
            enqueueNewVisibleHigh = true,
            retainPendingVisibleHigh = false,
            guardPolicy = PdfTileGuardPolicy.ONE_RING,
            holdStableScaleBucket = false,
            prefetchAdjacentBase = true,
        )
        PdfViewportMotionState.SMALL_MOVE -> PdfMotionPlan(
            enqueueNewVisibleHigh = true,
            retainPendingVisibleHigh = false,
            guardPolicy = PdfTileGuardPolicy.DIRECTIONAL_ONE_RING,
            holdStableScaleBucket = false,
            prefetchAdjacentBase = false,
        )
        PdfViewportMotionState.MEDIUM_MOVE -> PdfMotionPlan(
            enqueueNewVisibleHigh = true,
            retainPendingVisibleHigh = false,
            guardPolicy = PdfTileGuardPolicy.NONE,
            holdStableScaleBucket = false,
            prefetchAdjacentBase = false,
        )
        PdfViewportMotionState.FAR_OR_FAST_MOVE -> PdfMotionPlan(
            enqueueNewVisibleHigh = highRequiredWhileMoving,
            retainPendingVisibleHigh = false,
            guardPolicy = PdfTileGuardPolicy.NONE,
            holdStableScaleBucket = false,
            prefetchAdjacentBase = false,
        )
        PdfViewportMotionState.ZOOM_UNSETTLED -> PdfMotionPlan(
            enqueueNewVisibleHigh = highRequiredWhileMoving,
            retainPendingVisibleHigh = false,
            guardPolicy = PdfTileGuardPolicy.NONE,
            holdStableScaleBucket = true,
            prefetchAdjacentBase = false,
        )
        PdfViewportMotionState.REALTIME_INK -> PdfMotionPlan(
            enqueueNewVisibleHigh = false,
            retainPendingVisibleHigh = false,
            guardPolicy = PdfTileGuardPolicy.NONE,
            holdStableScaleBucket = false,
            prefetchAdjacentBase = false,
        )
        }
        return if (speculativeWorkAllowed) plan else plan.copy(
            guardPolicy = PdfTileGuardPolicy.NONE,
            prefetchAdjacentBase = false,
        )
    }

    /** Preserves only already queued/rendering visible work; cache hits remain draw-path only. */
    fun pendingVisibleHigh(
        planned: List<PdfRasterRequest>,
        stateForKey: (PdfHighTileKey) -> PdfRasterState,
    ): List<PdfRasterRequest> = planned.filter { request ->
        when (stateForKey(request.key as PdfHighTileKey)) {
            PdfRasterState.QUEUED,
            PdfRasterState.RENDERING,
            -> true
            PdfRasterState.ABSENT,
            PdfRasterState.CACHED,
            -> false
        }
    }
}

/**
 * Tracks movement relative to the last settled viewport. Distances are normalized
 * to pages/screenfuls so quality policy is independent of document coordinates.
 */
internal class PdfViewportMotionTracker {
    private var anchorRect: RectF? = null
    private var anchorPageIndex: Int? = null
    private var lastState: PdfViewportMotionState = PdfViewportMotionState.SETTLED

    fun reset() {
        anchorRect = null
        anchorPageIndex = null
        lastState = PdfViewportMotionState.SETTLED
    }

    fun resolve(
        viewportRect: RectF?,
        pageLayout: PageLayout?,
        isMoving: Boolean,
        isFastScrolling: Boolean,
        zoomUnsettled: Boolean,
        realtimeInk: Boolean,
        velocityDocumentUnitsPerSecond: Float,
    ): PdfViewportMotionSnapshot {
        val viewport = viewportRect ?: return PdfViewportMotionSnapshot.Settled
        val currentPage = pageLayout?.nearestPageSpecForCanvasY(viewport.centerY())?.index
        if (!isMoving && !zoomUnsettled && !realtimeInk) {
            anchorRect = RectF(viewport)
            anchorPageIndex = currentPage
            lastState = PdfViewportMotionState.SETTLED
            return PdfViewportMotionSnapshot(
                PdfViewportMotionState.SETTLED,
                currentPage,
                currentPage,
                0,
                0f,
                0f,
            )
        }

        val anchor = anchorRect ?: RectF(viewport).also { anchorRect = it }
        val anchoredPage = anchorPageIndex ?: currentPage.also { anchorPageIndex = it }
        val pageDistance = if (anchoredPage != null && currentPage != null) abs(currentPage - anchoredPage) else 0
        val screenfulDistance = hypot(
            (viewport.centerX() - anchor.centerX()) / viewport.width().coerceAtLeast(1f),
            (viewport.centerY() - anchor.centerY()) / viewport.height().coerceAtLeast(1f),
        )
        val localPageHeight = currentPage
            ?.let(pageLayout::pageSpec)
            ?.heightPx
            ?.coerceAtLeast(1f)
            ?: viewport.height().coerceAtLeast(1f)
        val pagesPerSecond = abs(velocityDocumentUnitsPerSecond) / localPageHeight

        val resolved = when {
            realtimeInk -> PdfViewportMotionState.REALTIME_INK
            zoomUnsettled -> PdfViewportMotionState.ZOOM_UNSETTLED
            isFastScrolling || pageDistance > MEDIUM_PAGE_LIMIT || pagesPerSecond >= FAST_PAGES_PER_SECOND ->
                PdfViewportMotionState.FAR_OR_FAST_MOVE
            pageDistance <= SMALL_PAGE_LIMIT && screenfulDistance <= SMALL_SCREENFUL_LIMIT ->
                PdfViewportMotionState.SMALL_MOVE
            else -> PdfViewportMotionState.MEDIUM_MOVE
        }
        // Hysteresis: once far/fast, do not promote directly to small while the
        // viewport is still moving. It must first settle or pass through medium.
        val state = if (lastState == PdfViewportMotionState.FAR_OR_FAST_MOVE &&
            resolved == PdfViewportMotionState.SMALL_MOVE && isMoving
        ) PdfViewportMotionState.MEDIUM_MOVE else resolved
        lastState = state
        return PdfViewportMotionSnapshot(
            state = state,
            anchorPageIndex = anchoredPage,
            currentPageIndex = currentPage,
            pageDistance = pageDistance,
            screenfulDistance = screenfulDistance,
            pagesPerSecond = pagesPerSecond,
        )
    }

    private companion object {
        const val SMALL_SCREENFUL_LIMIT = 0.45f
        const val SMALL_PAGE_LIMIT = 1
        const val MEDIUM_PAGE_LIMIT = 3
        const val FAST_PAGES_PER_SECOND = 3f
    }
}
