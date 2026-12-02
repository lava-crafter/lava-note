// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

import android.graphics.RectF
import com.lavacrafter.notes.ink.rasterRegionsCover
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.performance.QualityRect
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
    /**
     * Phase 10 W3: while writing, visible tiles no resident HIGH (any bucket) covers are still requested, so an area
     * scrolled into view during a stroke does not stay paper (there is no BASE since Phase 9). Tiles already shown cost
     * nothing, so writing in place adds no raster work.
     */
    val enqueueUncoveredVisibleHigh: Boolean = false,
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
        )
        PdfViewportMotionState.SMALL_MOVE -> PdfMotionPlan(
            enqueueNewVisibleHigh = true,
            retainPendingVisibleHigh = false,
            guardPolicy = PdfTileGuardPolicy.DIRECTIONAL_ONE_RING,
            holdStableScaleBucket = false,
        )
        PdfViewportMotionState.MEDIUM_MOVE -> PdfMotionPlan(
            enqueueNewVisibleHigh = true,
            retainPendingVisibleHigh = false,
            guardPolicy = PdfTileGuardPolicy.NONE,
            holdStableScaleBucket = false,
        )
        PdfViewportMotionState.FAR_OR_FAST_MOVE -> PdfMotionPlan(
            enqueueNewVisibleHigh = highRequiredWhileMoving,
            retainPendingVisibleHigh = false,
            guardPolicy = PdfTileGuardPolicy.NONE,
            holdStableScaleBucket = false,
        )
        PdfViewportMotionState.ZOOM_UNSETTLED -> PdfMotionPlan(
            enqueueNewVisibleHigh = highRequiredWhileMoving,
            retainPendingVisibleHigh = false,
            guardPolicy = PdfTileGuardPolicy.NONE,
            holdStableScaleBucket = true,
        )
        PdfViewportMotionState.REALTIME_INK -> PdfMotionPlan(
            enqueueNewVisibleHigh = false,
            retainPendingVisibleHigh = false,
            guardPolicy = PdfTileGuardPolicy.NONE,
            holdStableScaleBucket = false,
            enqueueUncoveredVisibleHigh = true,
        )
        }
        return if (speculativeWorkAllowed) plan else plan.copy(
            guardPolicy = PdfTileGuardPolicy.NONE,
        )
    }

    /** Preserves only already queued/rendering visible work; cache hits remain draw-path only. */
    fun pendingVisibleHigh(
        planned: List<PdfRasterRequest>,
        stateForKey: (PdfHighTileKey) -> PdfRasterState,
    ): List<PdfRasterRequest> = planned.filter { request ->
        when (stateForKey(request.key)) {
            PdfRasterState.QUEUED,
            PdfRasterState.RENDERING,
            -> true
            PdfRasterState.ABSENT,
            PdfRasterState.CACHED,
            -> false
        }
    }

    /**
     * While moving with HIGH required, the band of this height (a fraction of the viewport) just ahead
     * of the motion is planned as guard HIGH, across page boundaries (P7-G, Phase 7 §17.36). It is a
     * fixed, bounded guard, not a velocity prediction.
     */
    const val LOOKAHEAD_VIEWPORT_FRACTION: Float = 0.25f

    /**
     * The document band just past the viewport edge the motion is heading to, or null when no band is
     * owed: the moving states P7-D opened to visible HIGH (P7-G, §17.36), and a small move, which always
     * plans visible HIGH but whose one-ring guard stops at the visible pages, so the next page's first
     * row used to be requested only once it was already on screen (P7-H, §17.53).
     */
    fun lookaheadBand(
        viewport: RectF,
        state: PdfViewportMotionState,
        highRequiredWhileMoving: Boolean,
        speculativeWorkAllowed: Boolean,
        direction: PdfTileGuardDirection,
    ): RectF? {
        if (!speculativeWorkAllowed) return null
        val owed = when (state) {
            PdfViewportMotionState.SMALL_MOVE -> true
            PdfViewportMotionState.MEDIUM_MOVE, PdfViewportMotionState.FAR_OR_FAST_MOVE -> highRequiredWhileMoving
            else -> false
        }
        if (!owed) return null
        val depth = viewport.height() * LOOKAHEAD_VIEWPORT_FRACTION
        if (!(depth > 0f)) return null
        return when (direction) {
            PdfTileGuardDirection.NONE -> null
            PdfTileGuardDirection.TOP -> RectF(viewport.left, viewport.top - depth, viewport.right, viewport.top)
            PdfTileGuardDirection.BOTTOM -> RectF(viewport.left, viewport.bottom, viewport.right, viewport.bottom + depth)
        }
    }

    /**
     * Settled, the bands of one HIGH tile edge ([tileEdgeDocument], document units) just above and below the
     * viewport, planned as guard HIGH across page boundaries. The one-ring guard stops at the visible pages, so this
     * is what prepares the facing edge of each adjacent page now that it has no BASE ("相邻也用有界瓦片", master
     * plan Phase 9; record §12.36). Bounded by one tile row per side; none when speculative work is not allowed.
     */
    fun settledAdjacentBands(
        viewport: RectF,
        state: PdfViewportMotionState,
        speculativeWorkAllowed: Boolean,
        tileEdgeDocument: Float,
    ): List<RectF> {
        if (!speculativeWorkAllowed || state != PdfViewportMotionState.SETTLED || !(tileEdgeDocument > 0f)) return emptyList()
        return listOf(
            RectF(viewport.left, viewport.top - tileEdgeDocument, viewport.right, viewport.top),
            RectF(viewport.left, viewport.bottom, viewport.right, viewport.bottom + tileEdgeDocument),
        )
    }

    /**
     * Resident HIGH may be finer than the bucket being planned by at most this linear factor and still
     * serve a moving viewport. It covers a 6.75x to 10x pinch (1.48) without reaching for tiles whose
     * count per planned tile grows without bound.
     */
    const val MAX_REUSE_LINEAR_OVERSAMPLING: Float = 2f

    /**
     * While moving with HIGH required (P7-D), a planned tile that resident HIGH of the same source,
     * at least as fine as [selectedBucket], already covers is served by those tiles instead of a new
     * raster at an intermediate bucket. The covering keys replace it in demand, so admission, trim and
     * reclaim keep them; requesting the intermediate bucket over budget used to reclaim exactly these
     * (Phase 7 §17.28, P7-D2 §17.33). Only the tile's part inside [visiblePageRect] must be covered;
     * the rest is not demanded. A planned tile that is itself resident, or not fully covered, stays as
     * planned. Order follows [planned]; no key appears twice.
     */
    fun reuseResidentHighWhileMoving(
        planned: List<PdfHighTileKey>,
        pageRect: PdfPageTileRect,
        visiblePageRect: PdfPageTileRect,
        selectedBucket: PdfScaleBucketId,
        requiredScale: Float,
        isResident: (PdfHighTileKey) -> Boolean,
        residentIntersecting: (PdfPageTileRect) -> List<PdfHighTileKey>,
    ): List<PdfHighTileKey> {
        val maxScale = requiredScale * MAX_REUSE_LINEAR_OVERSAMPLING
        val keys = LinkedHashSet<PdfHighTileKey>()
        planned.forEach { key ->
            val tile = PdfTilePlanner.tileRect(pageRect, key)?.intersection(visiblePageRect)
            if (tile == null || isResident(key)) { keys += key; return@forEach }
            val finer = residentIntersecting(tile).filter { candidate ->
                candidate.identity == key.identity && candidate.sourceRevision == key.sourceRevision &&
                    candidate.scaleBucketId >= selectedBucket && candidate.scaleBucketId.rasterScale <= maxScale
            }
            val covered = rasterRegionsCover(tile.qualityRect(),
                finer.mapNotNull { PdfTilePlanner.tileRect(pageRect, it)?.qualityRect() })
            if (covered) keys += finer else keys += key
        }
        return keys.toList()
    }

    /** The planned visible tiles whose visible part no resident HIGH tile of the page covers (Phase 10 W3). */
    fun uncoveredVisibleHigh(
        planned: List<PdfHighTileKey>,
        pageRect: PdfPageTileRect,
        visiblePageRect: PdfPageTileRect,
        isResident: (PdfHighTileKey) -> Boolean,
        residentIntersecting: (PdfPageTileRect) -> List<PdfPageTileRect>,
    ): List<PdfHighTileKey> = planned.filter { key ->
        val tile = PdfTilePlanner.tileRect(pageRect, key)?.intersection(visiblePageRect) ?: return@filter false
        !isResident(key) && !rasterRegionsCover(tile.qualityRect(), residentIntersecting(tile).map { it.qualityRect() })
    }

    private fun PdfPageTileRect.qualityRect() =
        QualityRect(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble())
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
