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

/**
 * Keeps scheduling decisions tied to the movement classification.  In particular,
 * a moving viewport may reuse cached HIGH tiles, but it must never enqueue new HIGH
 * work that is likely to be stale before it completes.
 */
internal data class PdfMotionQualityPlan(
    val refinementQuality: PdfRenderQuality?,
    val visibleRefinementLimit: Int,
    val preferredVisibleFallback: PdfRenderQuality,
    val mediumNearbyRadius: Int,
    val lowNearbyRadius: Int,
)

internal object PdfViewportMotionQualityPolicy {
    fun planFor(
        state: PdfViewportMotionState,
        mediumMotionFallbackAdmitted: Boolean = true,
    ): PdfMotionQualityPlan = when (state) {
        PdfViewportMotionState.SETTLED -> PdfMotionQualityPlan(
            refinementQuality = PdfRenderQuality.HIGH,
            // The coordinator retains four viewport jobs per page.  Keep the settled producer
            // aligned with that capacity so a pass does not submit work only to prune it again.
            visibleRefinementLimit = 4,
            preferredVisibleFallback = PdfRenderQuality.MEDIUM,
            mediumNearbyRadius = 3,
            lowNearbyRadius = 4,
        )
        PdfViewportMotionState.SMALL_MOVE -> PdfMotionQualityPlan(
            refinementQuality = PdfRenderQuality.NEAR_HIGH,
            visibleRefinementLimit = 2,
            preferredVisibleFallback = PdfRenderQuality.MEDIUM,
            mediumNearbyRadius = 2,
            lowNearbyRadius = 3,
        )
        PdfViewportMotionState.MEDIUM_MOVE -> PdfMotionQualityPlan(
            refinementQuality = PdfRenderQuality.NEAR_HIGH,
            visibleRefinementLimit = 1,
            preferredVisibleFallback = PdfRenderQuality.MEDIUM,
            mediumNearbyRadius = 1,
            lowNearbyRadius = 3,
        )
        PdfViewportMotionState.FAR_OR_FAST_MOVE -> PdfMotionQualityPlan(
            refinementQuality = null,
            visibleRefinementLimit = 0,
            preferredVisibleFallback = if (mediumMotionFallbackAdmitted) {
                PdfRenderQuality.MEDIUM
            } else {
                PdfRenderQuality.LOW
            },
            mediumNearbyRadius = 0,
            lowNearbyRadius = 4,
        )
        PdfViewportMotionState.ZOOM_UNSETTLED,
        PdfViewportMotionState.REALTIME_INK -> PdfMotionQualityPlan(
            refinementQuality = null,
            visibleRefinementLimit = 0,
            preferredVisibleFallback = PdfRenderQuality.MEDIUM,
            mediumNearbyRadius = 0,
            lowNearbyRadius = 0,
        )
    }
}

/** The complete PDF-internal scheduler policy used by the Simple Tile renderer. */
internal data class PdfSimpleMotionPlan(
    val enqueueNewVisibleHigh: Boolean,
    val retainPendingVisibleHigh: Boolean,
    val guardPolicy: PdfTileGuardPolicy,
    val holdStableScaleBucket: Boolean,
    val prefetchAdjacentBase: Boolean,
)

/**
 * Maps the public motion classifier to the deliberately small Simple Tile scheduler surface.
 * Cached HIGH is a draw-path concern and is therefore never required by this demand plan.
 */
internal object PdfSimpleMotionPolicy {
    fun planFor(state: PdfViewportMotionState): PdfSimpleMotionPlan = when (state) {
        PdfViewportMotionState.SETTLED -> PdfSimpleMotionPlan(
            enqueueNewVisibleHigh = true,
            retainPendingVisibleHigh = false,
            guardPolicy = PdfTileGuardPolicy.ONE_RING,
            holdStableScaleBucket = false,
            prefetchAdjacentBase = true,
        )
        PdfViewportMotionState.SMALL_MOVE -> PdfSimpleMotionPlan(
            enqueueNewVisibleHigh = true,
            retainPendingVisibleHigh = false,
            guardPolicy = PdfTileGuardPolicy.DIRECTIONAL_ONE_RING,
            holdStableScaleBucket = false,
            prefetchAdjacentBase = false,
        )
        PdfViewportMotionState.MEDIUM_MOVE -> PdfSimpleMotionPlan(
            enqueueNewVisibleHigh = true,
            retainPendingVisibleHigh = false,
            guardPolicy = PdfTileGuardPolicy.NONE,
            holdStableScaleBucket = false,
            prefetchAdjacentBase = false,
        )
        PdfViewportMotionState.FAR_OR_FAST_MOVE -> PdfSimpleMotionPlan(
            enqueueNewVisibleHigh = false,
            retainPendingVisibleHigh = true,
            guardPolicy = PdfTileGuardPolicy.NONE,
            holdStableScaleBucket = false,
            prefetchAdjacentBase = false,
        )
        PdfViewportMotionState.ZOOM_UNSETTLED -> PdfSimpleMotionPlan(
            enqueueNewVisibleHigh = false,
            retainPendingVisibleHigh = false,
            guardPolicy = PdfTileGuardPolicy.NONE,
            holdStableScaleBucket = true,
            prefetchAdjacentBase = false,
        )
        PdfViewportMotionState.REALTIME_INK -> PdfSimpleMotionPlan(
            enqueueNewVisibleHigh = false,
            retainPendingVisibleHigh = false,
            guardPolicy = PdfTileGuardPolicy.NONE,
            holdStableScaleBucket = false,
            prefetchAdjacentBase = false,
        )
    }

    /** Preserves only already queued/rendering visible work; cache hits remain draw-path only. */
    fun pendingVisibleHigh(
        planned: List<PdfSimpleRasterRequest>,
        stateForKey: (PdfHighTileKey) -> PdfRasterState,
    ): List<PdfSimpleRasterRequest> = planned.filter { request ->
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

internal data class PdfNearbyWholePageRequest(
    val canvasPageIndex: Int,
    val quality: PdfRenderQuality,
)

/**
 * A visible page first establishes the cheapest whole-page safety net, then upgrades it.
 * HIGH/NEAR_HIGH viewport work still wins through coordinator priority.
 */
internal object PdfVisibleFallbackPlanPolicy {
    fun qualitiesFor(preferredQuality: PdfRenderQuality): List<PdfRenderQuality> = when (preferredQuality) {
        PdfRenderQuality.LOW -> listOf(PdfRenderQuality.LOW)
        PdfRenderQuality.MEDIUM -> listOf(PdfRenderQuality.LOW, PdfRenderQuality.MEDIUM)
        PdfRenderQuality.NEAR_HIGH,
        PdfRenderQuality.HIGH -> listOf(PdfRenderQuality.LOW, PdfRenderQuality.MEDIUM)
    }
}

/** Produces LOW safety-net work first, with a separate MEDIUM upgrade for nearer pages. */
internal object PdfNearbyWholePagePlanPolicy {
    fun plan(
        pageCount: Int,
        centerPageIndex: Int,
        scrollDirection: com.lavacrafter.notes.ink.ScrollDirection,
        mediumRadius: Int,
        lowRadius: Int,
    ): List<PdfNearbyWholePageRequest> {
        if (pageCount <= 0 || lowRadius <= 0) return emptyList()
        val directionSign = when (scrollDirection) {
            com.lavacrafter.notes.ink.ScrollDirection.Down -> 1
            com.lavacrafter.notes.ink.ScrollDirection.Up -> -1
            com.lavacrafter.notes.ink.ScrollDirection.None -> 0
        }
        val nearbyPages = (1..lowRadius).flatMap { distance ->
            if (directionSign == 0) {
                listOf(centerPageIndex + distance, centerPageIndex - distance)
            } else {
                listOf(centerPageIndex + distance * directionSign, centerPageIndex - distance * directionSign)
            }
        }.filter { it in 0 until pageCount }.distinct()
        val mediumPages = nearbyPages.filter {
            abs(it - centerPageIndex) <= mediumRadius.coerceAtLeast(0)
        }.toSet()
        return buildList {
            nearbyPages.forEach { pageIndex ->
                add(PdfNearbyWholePageRequest(pageIndex, PdfRenderQuality.LOW))
                if (pageIndex in mediumPages) {
                    add(PdfNearbyWholePageRequest(pageIndex, PdfRenderQuality.MEDIUM))
                }
            }
        }
    }
}

internal data class PdfIdleGuardBandPlan(
    val quality: PdfRenderQuality,
    val tileLimit: Int,
)

/** Keeps a settled guard band useful without allowing high-zoom tiles to evict visible work. */
internal object PdfIdleGuardBandPolicy {
    private const val HIGH_ZOOM_THRESHOLD = 4f

    fun resolve(displayScale: Float): PdfIdleGuardBandPlan {
        return if (displayScale >= HIGH_ZOOM_THRESHOLD) {
            PdfIdleGuardBandPlan(PdfRenderQuality.NEAR_HIGH, tileLimit = 4)
        } else {
            PdfIdleGuardBandPlan(PdfRenderQuality.HIGH, tileLimit = 8)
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

internal object PdfQualityScalePolicy {
    private const val STEP = 0.25f
    private const val LOW_MAXIMUM_SCALE = 0.60f

    fun scaleFor(quality: PdfRenderQuality, displayScale: Float): Float {
        val display = displayScale.coerceAtLeast(0.001f)
        val target = when (quality) {
            PdfRenderQuality.LOW -> (display * 0.35f).coerceIn(0.5f, 0.75f)
            PdfRenderQuality.MEDIUM -> (display * 0.55f).coerceIn(0.75f, 1.25f)
            PdfRenderQuality.NEAR_HIGH -> (display * 0.82f).coerceAtLeast(0.75f)
            PdfRenderQuality.HIGH -> PdfRenderScalePolicy.targetScale(display)
        }
        val bucketed = kotlin.math.ceil(target / STEP) * STEP
        return if (quality == PdfRenderQuality.LOW) bucketed.coerceAtMost(LOW_MAXIMUM_SCALE) else bucketed
    }
}
