package com.lavacrafter.notes.ink.pdf

import android.graphics.Bitmap
import android.os.SystemClock
import java.io.File
import kotlin.math.min

internal const val PDF_BASE_RASTER_SCALE: Float = 0.75f

internal enum class PdfRasterState {
    ABSENT,
    QUEUED,
    RENDERING,
    CACHED,
}

// Visible HIGH tiles (about 2 ms each) run before a whole-page BASE (27-42 ms), so a demand batch is not
// held behind its fallback (Phase 7 P7-D, §17.15).
internal enum class PdfRasterPriority(val order: Int) {
    VISIBLE_HIGH(0),
    VISIBLE_BASE(1),
    GUARD_HIGH(2),
    NEAR_PAGE_BASE(3),
}

internal enum class PdfRasterFailureReason {
    INVALID_SOURCE_OR_PAGE,
    RENDER_ERROR,
    OUT_OF_MEMORY,
    CACHE_ADMISSION,
}

internal enum class PdfDegradedReason {
    GLOBAL_BUDGET,
    WORKING_SET_EXCEEDS_PROCESS_CAP,
    OUT_OF_MEMORY,
    CACHE_ENTRY_TOO_LARGE,
    PROTECTED_NO_SPACE,
}

internal data class PdfDegradedState(
    val demandRevision: Long,
    val desiredBucket: PdfScaleBucketId?,
    val reason: PdfDegradedReason,
    val recoveryTrigger: String,
    val allocatorGeneration: Long,
)

internal data class PdfRasterFailure(
    val reason: PdfRasterFailureReason,
    val failedAtUptimeMs: Long,
    val demandRevision: Long,
    val terminal: Boolean,
)

/** Fully resolved native raster geometry for one BASE page or fixed HIGH tile. */
internal data class PdfRasterRequest(
    val key: PdfRasterKey,
    val sourceFile: File,
    val widthPx: Int,
    val heightPx: Int,
    val renderScale: Float,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    /** Geometry is part of content validity, even when the source/key is unchanged. */
    val pageRect: PdfPageTileRect? = null,
) {
    init {
        require(widthPx > 0 && heightPx > 0) { "Raster dimensions must be positive" }
        require(widthPx <= PdfRenderScalePolicy.MAX_RENDER_DIMENSION) { "Raster width exceeds backend limit" }
        require(heightPx <= PdfRenderScalePolicy.MAX_RENDER_DIMENSION) { "Raster height exceeds backend limit" }
        require(renderScale.isFinite() && renderScale > 0f) { "renderScale must be finite and positive" }
    }

    val estimatedBytes: Long
        get() = com.lavacrafter.notes.ink.RenderBitmapAllocation.upperBoundBytes(widthPx, heightPx)

    companion object {
        fun base(
            key: PdfBaseKey,
            sourceFile: File,
            pageWidthPoints: Float,
            pageHeightPoints: Float,
            rasterScale: Float = PDF_BASE_RASTER_SCALE,
        ): PdfRasterRequest {
            val size = PdfRenderScalePolicy.fitWholePage(
                pageWidthPoints = pageWidthPoints,
                pageHeightPoints = pageHeightPoints,
                requestedScale = rasterScale,
            )
            return PdfRasterRequest(
                key = key,
                sourceFile = sourceFile,
                widthPx = size.widthPx,
                heightPx = size.heightPx,
                renderScale = size.scale,
                pageRect = PdfPageTileRect(0f, 0f, pageWidthPoints, pageHeightPoints),
            )
        }

        fun highTile(
            key: PdfHighTileKey,
            sourceFile: File,
            pageRect: PdfPageTileRect,
            fixedTileEdgePx: Int = key.fixedTileEdgePx,
        ): PdfRasterRequest {
            require(fixedTileEdgePx > 0) { "fixedTileEdgePx must be positive" }
            val grid = PdfTilePlanner.gridSize(pageRect, key.scaleBucketId, fixedTileEdgePx)
            require(key.tileX in 0 until grid.columns && key.tileY in 0 until grid.rows) {
                "Tile key is outside the page grid"
            }
            val leftPx = key.tileX * fixedTileEdgePx
            val topPx = key.tileY * fixedTileEdgePx
            val rightPx = min(leftPx + fixedTileEdgePx, grid.pageWidthPx)
            val bottomPx = min(topPx + fixedTileEdgePx, grid.pageHeightPx)
            return PdfRasterRequest(
                key = key,
                sourceFile = sourceFile,
                widthPx = rightPx - leftPx,
                heightPx = bottomPx - topPx,
                renderScale = key.scaleBucketId.rasterScale,
                offsetX = -leftPx.toFloat(),
                offsetY = -topPx.toFloat(),
                pageRect = pageRect,
            )
        }
    }
}

/** One immutable demand revision. Categories are disjoint and directly drive queue priority. */
internal data class PdfTileDemand(
    val revision: Long,
    val visibleBase: List<PdfRasterRequest> = emptyList(),
    val visibleHigh: List<PdfRasterRequest> = emptyList(),
    val guardHigh: List<PdfRasterRequest> = emptyList(),
    val nearPageBase: List<PdfRasterRequest> = emptyList(),
) {
    init {
        require(visibleBase.all { it.key is PdfBaseKey }) { "visibleBase accepts only PdfBaseKey" }
        require(nearPageBase.all { it.key is PdfBaseKey }) { "nearPageBase accepts only PdfBaseKey" }
        require(visibleHigh.all { it.key is PdfHighTileKey }) { "visibleHigh accepts only PdfHighTileKey" }
        require(guardHigh.all { it.key is PdfHighTileKey }) { "guardHigh accepts only PdfHighTileKey" }
        val categorized = listOf(visibleBase, visibleHigh, guardHigh, nearPageBase)
        require(categorized.all { requests -> requests.map { it.key }.toSet().size == requests.size }) {
            "A demand category cannot contain duplicate keys"
        }
        val allKeys = categorized.flatten().map { it.key }
        require(allKeys.toSet().size == allKeys.size) { "Demand categories must be disjoint" }
        require(allKeys.groupBy { it.sourceRevision.canonicalPath }.values.all { sameSource ->
            sameSource.map { it.sourceRevision }.distinct().size == 1
        }) { "One demand cannot mix revisions of the same source" }
    }

    internal val requestsByKey: Map<PdfRasterKey, PdfRasterRequest> by lazy(LazyThreadSafetyMode.NONE) {
        (visibleBase + visibleHigh + guardHigh + nearPageBase).associateBy { it.key }
    }
    internal val priorityByKey: Map<PdfRasterKey, PdfRasterPriority> by lazy(LazyThreadSafetyMode.NONE) {
        buildMap {
            visibleBase.forEach { put(it.key, PdfRasterPriority.VISIBLE_BASE) }
            visibleHigh.forEach { put(it.key, PdfRasterPriority.VISIBLE_HIGH) }
            guardHigh.forEach { put(it.key, PdfRasterPriority.GUARD_HIGH) }
            nearPageBase.forEach { put(it.key, PdfRasterPriority.NEAR_PAGE_BASE) }
        }
    }
    internal val visibleKeys: Set<PdfRasterKey> by lazy(LazyThreadSafetyMode.NONE) {
        (visibleBase + visibleHigh).mapTo(LinkedHashSet()) { it.key }
    }
    internal val guardKeys: Set<PdfHighTileKey> by lazy(LazyThreadSafetyMode.NONE) {
        guardHigh.mapTo(LinkedHashSet()) { it.key as PdfHighTileKey }
    }
    internal val requiredKeys: Set<PdfRasterKey> get() = requestsByKey.keys

    companion object {
        fun empty(revision: Long): PdfTileDemand = PdfTileDemand(revision)

        /**
         * The one way producers build a demand from per-page requests.
         *
         * Raster keys name a PDF source page, not a document page, so pages that share a source page
         * (duplicated pages) ask for identical rasters. The constructor rejects that on purpose;
         * this factory keeps each key once, in the highest-priority category it appears in
         * (visible BASE, visible HIGH, guard HIGH, near-page BASE). Pages still draw individually.
         *
         * One cache entry cannot hold two geometries under one key. If a later request for a claimed
         * key differs from the claim (different page size, tile grid or file), the claim stays and
         * [onGeometryConflict] is told, so the page that cannot share the raster is not silent.
         */
        fun of(
            revision: Long,
            visibleBase: List<PdfRasterRequest> = emptyList(),
            visibleHigh: List<PdfRasterRequest> = emptyList(),
            guardHigh: List<PdfRasterRequest> = emptyList(),
            nearPageBase: List<PdfRasterRequest> = emptyList(),
            onGeometryConflict: (claimed: PdfRasterRequest, rejected: PdfRasterRequest) -> Unit = { _, _ -> },
        ): PdfTileDemand {
            val claims = HashMap<PdfRasterKey, PdfRasterRequest>()
            fun List<PdfRasterRequest>.claim(): List<PdfRasterRequest> = filter { request ->
                val claimed = claims.putIfAbsent(request.key, request)
                if (claimed != null && claimed != request) onGeometryConflict(claimed, request)
                claimed == null
            }
            return PdfTileDemand(
                revision = revision,
                visibleBase = visibleBase.claim(),
                visibleHigh = visibleHigh.claim(),
                guardHigh = guardHigh.claim(),
                nearPageBase = nearPageBase.claim(),
            )
        }
    }
}

internal data class PdfBitmapSnapshot<K : PdfRasterKey>(
    val key: K,
    val bitmap: Bitmap,
    /** Effective native scale; BASE can be clamped below its requested policy for huge pages. */
    val renderScale: Float = when (key) {
        is PdfHighTileKey -> key.scaleBucketId.rasterScale
        is PdfBaseKey -> PDF_BASE_RASTER_SCALE
    },
    val createdAtUptimeMs: Long = SystemClock.elapsedRealtime(),
    val pageRect: PdfPageTileRect? = null,
) {
    init {
        require(renderScale.isFinite() && renderScale > 0f) { "renderScale must be finite and positive" }
    }

    val allocationBytes: Long = bitmap.allocationByteCount.toLong().coerceAtLeast(bitmap.byteCount.toLong())
}

internal data class PdfResourceReady(
    val key: PdfRasterKey,
    val demandRevision: Long,
)

internal data class PdfCoordinatorSnapshot(
    val demandRevision: Long,
    val visibleRequiredCount: Int,
    val visibleHighRequiredCount: Int,
    val guardRequiredCount: Int,
    val missingVisibleCount: Int,
    val queuedCount: Int,
    val queuedHighCount: Int,
    val renderingKey: PdfRasterKey?,
    val renderingHighCount: Int,
    /** HIGH rasters admitted for the current demand revision, not cache hits from an older plan. */
    val completedHighCount: Int,
    /** Subset of [completedHighCount] that was visible exact demand when admitted. */
    val completedVisibleHighCount: Int,
    val staleHighCompletionCount: Long,
    val admissionFailureCount: Long,
    val lastAdmissionFailureReason: String?,
    val baseCacheEntries: Int,
    val baseCacheBytes: Long,
    val baseCacheHitCount: Long,
    val baseCacheMissCount: Long,
    val baseCacheEvictionCount: Long,
    val highCacheEntries: Int,
    val highCacheBytes: Long,
    val highCacheBudgetBytes: Long,
    val highCacheHitCount: Long,
    val highCacheMissCount: Long,
    val highCacheEvictionCount: Long,
    val pressureReplanCount: Int,
    val protectedEvictionAttemptCount: Long,
    val pressureReplanAwaitingRepublish: Boolean,
    val pressureReplanReason: PdfPressureReplanReason?,
    val pressureFailedBucket: PdfScaleBucketId?,
    val pressureSuggestedBucket: PdfScaleBucketId?,
    val terminalVisibleFailureCount: Int,
    val recommendedHighTileEdgePx: Int = PdfTilePlanner.DEFAULT_HIGH_TILE_EDGE_PX,
    val completedHighLifetimeCount: Long = 0L,
    val allocatorPlanGeneration: Long = 0L,
    val allocatorGrantedBytes: Long = 0L,
    val allocatorCapBytes: Long = 0L,
    val degradedState: PdfDegradedState? = null,
)

/** Rolling stale-work policy. It changes only raster unit size, never visible quality or demand. */
internal class PdfRasterWorkUnitPolicy(
    private val defaultTileEdgePx: Int = PdfTilePlanner.DEFAULT_HIGH_TILE_EDGE_PX,
    private val reducedTileEdgePx: Int = 256,
    private val windowSize: Int = 8,
) {
    init {
        require(defaultTileEdgePx > 0 && reducedTileEdgePx in 1..defaultTileEdgePx)
        require(windowSize > 0)
    }

    var recommendedTileEdgePx: Int = defaultTileEdgePx
        private set
    private var windowCompleted = 0
    private var windowStale = 0

    fun recordHighCompletion(stale: Boolean) {
        if (stale) windowStale += 1 else windowCompleted += 1
        val total = windowCompleted + windowStale
        if (total < windowSize) return
        val staleRatio = windowStale.toFloat() / total
        recommendedTileEdgePx = when {
            staleRatio >= 0.35f -> reducedTileEdgePx
            staleRatio <= 0.10f -> defaultTileEdgePx
            else -> recommendedTileEdgePx
        }
        windowCompleted = 0
        windowStale = 0
    }
}

/** Keeps a settled demand's tile identity stable until the next viewport interaction. */
internal fun pdfRasterTileEdgeForMotion(
    currentTileEdgePx: Int,
    recommendedTileEdgePx: Int,
    motionState: PdfViewportMotionState,
): Int {
    require(currentTileEdgePx > 0 && recommendedTileEdgePx > 0)
    return if (motionState == PdfViewportMotionState.SETTLED) {
        currentTileEdgePx
    } else {
        recommendedTileEdgePx
    }
}
