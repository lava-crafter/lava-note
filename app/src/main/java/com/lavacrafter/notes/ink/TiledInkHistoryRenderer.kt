package com.lavacrafter.notes.ink
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/


import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.content.ComponentCallbacks2
import android.os.SystemClock
import android.util.Log
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.canvas.DISABLE_HISTORY_TILE_BITMAP_SAMPLING_FOR_DEBUG
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
import com.lavacrafter.notes.canvas.SNAP_HISTORY_TILE_DESTINATION_RECTS_TO_INTEGER_PIXELS_FOR_DEBUG
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.data.PageContentType
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.CanvasViewportTransform
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.round
import kotlin.math.roundToInt

internal enum class HistoryTileDisplayPath {
    ExactCurrent,
    RenderedCurrent,
    CurrentScaleFallback,
    AppendSafeCompositeBase,
}

class TiledInkHistoryRenderer(
    private val delegate: InkHistoryRenderer,
    private val tileSizePx: Int,
    private val maxCacheSizeKb: Int,
    private val scratchPoolMaxSizeBytes: Int? = null,
    private val scaleBucketStep: Float = 0.125f,
    private val presentationMode: PresentationMode = PresentationMode.LEGACY,
    private val nanoTime: () -> Long = { SystemClock.elapsedRealtimeNanos() },
    private val historyTileExperimentLogsEnabled: Boolean = LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED,
) : InkHistoryRenderer {
    enum class PresentationMode(
        val logName: String,
        val collectBeforeDraw: Boolean,
        val displayScratchSeparated: Boolean,
        val usesImmutableDisplaySnapshots: Boolean,
        val usesRetireQueue: Boolean,
    ) {
        LEGACY(
            logName = "legacy",
            collectBeforeDraw = false,
            displayScratchSeparated = false,
            usesImmutableDisplaySnapshots = false,
            usesRetireQueue = false,
        ),
        SAMSUNG_SAFE(
            logName = "samsungSafe",
            collectBeforeDraw = true,
            displayScratchSeparated = true,
            usesImmutableDisplaySnapshots = true,
            usesRetireQueue = true,
        ),
    }

    internal data class VisibleTileDrawParams(
        val sourceRect: Rect,
        val destinationRect: RectF,
    )

    private val historyTileBitmapSamplingOverrideEnabled =
        BuildConfig.DEBUG && DISABLE_HISTORY_TILE_BITMAP_SAMPLING_FOR_DEBUG
    private val historyTileDestinationRectSnapOverrideEnabled =
        BuildConfig.DEBUG && SNAP_HISTORY_TILE_DESTINATION_RECTS_TO_INTEGER_PIXELS_FOR_DEBUG
    private val historyTileVisualOverlayEnabled = historyTileExperimentLogsEnabled

    private companion object {
        private const val TILE_RENDER_PADDING_PX = 32
        private const val TILE_SOURCE_EDGE_GUARD_PX = 4
        private const val ARGB_8888_BYTES_PER_PIXEL = 4L
        private const val EDGE_PRIORITY_SHORT_LIST_THRESHOLD = 4
        private const val MAX_NEARBY_VIEWPORT_CATCH_UP_SYNCHRONOUS_TILES = 4
        private const val MAX_VISIBLE_HIGH_PREFETCH_TARGET_TILES = 56
        private const val MAX_VISIBLE_HIGH_PREFETCH_SLICE_TILES = 4
        private const val VIEWPORT_CATCH_UP_SCREEN_OVERSCAN_MULTIPLIER = 0.5f
        private const val CURRENT_SCALE_COVERAGE_OVERSCAN_MULTIPLIER = 0.5f
        private const val MAX_CURRENT_SCALE_COVERAGE_TARGET_TILES = 128
        private const val SAME_PAGE_FALLBACK_SCREEN_OVERSCAN_MULTIPLIER = 1.5f
        private const val SAME_PAGE_FALLBACK_RING1_OVERSCAN_MULTIPLIER = 1.0f
        private const val PREFETCH_ADJACENT_MEDIUM_SCREEN_OVERSCAN_MULTIPLIER = 1.5f
        private const val PREFETCH_FAR_LOW_SCREEN_OVERSCAN_MULTIPLIER = 3f
        private const val MAX_SAME_PAGE_FALLBACK_PREFETCH_SYNCHRONOUS_TILES = 24
        private const val MAX_ADJACENT_MEDIUM_PREFETCH_SYNCHRONOUS_TILES = 10
        private const val MAX_FAR_LOW_PREFETCH_SYNCHRONOUS_TILES = 8
        private const val SAME_PAGE_FALLBACK_PREFETCH_SLICE_TILES = 4
        private const val NEARBY_HIGH_PREFETCH_SLICE_TILES = 4
        private const val ADJACENT_MEDIUM_PREFETCH_SLICE_TILES = 2
        private const val IDLE_PREFETCH_SLICE_TARGET_MS = 12L
        private const val VISIBLE_EXACT_PREFETCH_BUDGET_NANOS = 4_000_000L
        private const val NON_VISIBLE_PREFETCH_BUDGET_NANOS = 2_000_000L
        private const val CURRENT_PAGE_PREFETCH_IDLE_DELAY_MS = 400L
        private const val MAX_PREFETCH_SESSION_CANDIDATES_PER_TIER = 128
        private const val MAX_DIRECTIONAL_PREFETCH_TARGET_TILES = 56
        private const val MAX_ZOOM_SAFETY_PREFETCH_TARGET_TILES = 24
        private const val ZOOM_SAFETY_VISIBLE_OVERSCAN_MULTIPLIER = 0.5f
        private const val P1_PREFETCH_DELAY_MS = 16L
        private const val P2_PREFETCH_DELAY_MS = 48L
        private const val LOW_PRIORITY_PREFETCH_DELAY_MS = 96L
        private const val SAME_PAGE_FALLBACK_SOFT_FLOOR_KB = 24 * 1024
        private const val SAME_PAGE_FALLBACK_SOFT_FLOOR_TILES = 20
        private const val VERBOSE_STROKE_QUERY_LOG_SAMPLE_RATE = 16
        private const val VERBOSE_TILE_DRAW_TRACE_LOG_SAMPLE_RATE = 8
        private const val RETIRED_DISPLAY_BITMAP_MIN_RENDER_FRAME_AGE = 3L
        private const val LOW_MEMORY_RETIRED_DISPLAY_BITMAP_MIN_RENDER_FRAME_AGE = 2L
        private const val MAX_SCRATCH_POOL_SIZE_BYTES = 192 * 1024 * 1024

        private fun resolveScratchPoolMaxSizeBytes(maxCacheSizeKb: Int): Int {
            val cacheBytes = maxCacheSizeKb.coerceAtLeast(1).toLong() * 1024L
            val cappedBytes = minOf((cacheBytes * 3L) / 4L, MAX_SCRATCH_POOL_SIZE_BYTES.toLong())
            return cappedBytes.coerceAtLeast(1L).toInt()
        }
    }
    private data class ObtainedTileSnapshot(
        val snapshot: TileSnapshot,
        val currentForRequestedKey: Boolean,
        val displayPath: HistoryTileDisplayPath,
        val publishedBitmapScope: String,
        val exactCandidateEligible: Boolean = true,
    )

    private data class TileDisplayCandidateScan(
        val candidates: List<HistoryTileDisplayQualityPolicy.Candidate<TileSnapshot>>,
        val rejectedStaleSnapshot: Boolean,
        val rejectedBelowDensitySnapshot: Boolean,
    )

    enum class HistoryPrefetchTier(
        val label: String,
        val evictionRank: Int,
    ) {
        FarLow(label = "FarLow", evictionRank = 0),
        IdleFallback(label = "IdleFallback", evictionRank = 1),
        SamePageFallback(label = "SamePageFallback", evictionRank = 2),
        AdjacentCoverage(label = "AdjacentCoverage", evictionRank = 3),
        CurrentPageHigh(label = "CurrentPageHigh", evictionRank = 3),
        ZoomSafetyHigh(label = "ZoomSafetyHigh", evictionRank = 4),
        DirectionalHigh(label = "DirectionalHigh", evictionRank = 4),
        CurrentScaleCoverage(label = "CurrentScaleCoverage", evictionRank = 6),
        ZoomOutCoverage(label = "ZoomOutCoverage", evictionRank = 7),
        ProjectedLandingExact(label = "ProjectedLandingExact", evictionRank = 7),
        VisibleExact(label = "VisibleExact", evictionRank = 8),
        CurrentPresentation(label = "CurrentPresentation", evictionRank = 9),
    }

    private data class TileSnapshotUpdate(
        val snapshot: TileSnapshot,
        val mode: String,
    )

    private data class RenderPassDiagnostics(
        var exactHitCount: Int = 0,
        var renderedCurrentCount: Int = 0,
        var cacheMissSkipCount: Int = 0,
        var staleResultCount: Int = 0,
        var fallback075Count: Int = 0,
        var fallback05Count: Int = 0,
        var nonExactTileCount: Int = 0,
        var visibleInkTileCount: Int = 0,
        var visibleEmptyTileCount: Int = 0,
        var visibleUncoveredTileCount: Int = 0,
        var visibleFallbackTileCount: Int = 0,
        var visibleExactMissTileCount: Int = 0,
        var visibleBelowDensityTileCount: Int = 0,
        var visibleStaleRejectedTileCount: Int = 0,
        var visibleTransparentForCorrectnessTileCount: Int = 0,
        var visibleQualityMissTileCount: Int = 0,
        var minimumVisibleEffectiveDensity: Float? = null,
        var belowVisibleDensityFloorCount: Int = 0,
        var appendSafeCompositeTileCount: Int = 0,
        var coverageCriticalPanRenderCount: Int = 0,
        var rasterDeferredByEstimatedCostCount: Int = 0,
        var zoomDirection: String = "none",
        var zoomGapCandidateCount: Int = 0,
        var reusableCoverageCount: Int = 0,
        var fallbackCoverageCount: Int = 0,
        var noDisplayCandidateCount: Int = 0,
        var zoomGapRecoveryCount: Int = 0,
        var zoomGapRecoveryAttemptedCount: Int = 0,
        var zoomGapRecoverySkippedReason: String? = null,
        var zoomGapRecoveryRenderedCount: Int = 0,
        var zoomGapRecoveryScaleBucket: Float? = null,
        var zoomGapRecoveryCacheRejectedCount: Int = 0,
        var zoomGapRecoveryCacheCleanedCount: Int = 0,
    ) {
        val fallbackCount: Int
            get() = fallback075Count + fallback05Count
    }

    private data class FrameFingerprintSample(
        val classification: String,
        val srcFingerprint: String,
        val bitmapFingerprint: String,
        val strokeIdHash: String,
    )

    private data class PreparedTileDraw(
        val tile: HistoryRenderTile,
        val tileStrokeIds: Set<Int>,
        val obtained: ObtainedTileSnapshot,
        val drawParams: VisibleTileDrawParams,
        val fullyVisible: Boolean,
    )

    /** The single source of truth for all visible tiles that actually require ink composition. */
    private data class VisibleInkTile(
        val tile: HistoryRenderTile,
        val tileStrokeIds: Set<Int>,
    )

    private data class ViewportCatchUpPriorityPlan(
        val tileCoordinates: Set<Triple<Long, Int, Int>>,
        val synchronousTileBudget: Int,
        val coveredByReusableCoverageTileCoordinates: Set<Triple<Long, Int, Int>> = emptySet(),
        val skippedByHigherQualityOverlapTileCoordinates: Set<Triple<Long, Int, Int>> = emptySet(),
        val reusableCoverageWithQualityDebtTileCoordinates: Set<Triple<Long, Int, Int>> = emptySet(),
        val reusableCoverageAtRequestedQualityTileCoordinates: Set<Triple<Long, Int, Int>> = emptySet(),
    )

    private data class PrefetchCoverageTier(
        val tier: HistoryPrefetchTier,
        val overscanMultiplier: Float,
        val synchronousTileBudget: Int,
        val scaleBuckets: List<Float>,
        val restrictToVisiblePages: Boolean = false,
        val innerOverscanMultiplier: Float? = null,
    )

    private data class PrefetchedTileId(
        val pageId: Long,
        val scaleBucketBits: Int,
        val tileX: Int,
        val tileY: Int,
    )

    private data class FallbackCoverageStats(
        val covered: Int,
        val total: Int,
        val missingTileSamples: List<String>,
    ) {
        val ratioLabel: String
            get() = "$covered/$total"
    }

    internal data class VisibleHighFence(
        val pageId: Long,
        val scaleBucketBits: Int,
        val minTileX: Int,
        val maxTileX: Int,
        val minTileY: Int,
        val maxTileY: Int,
    )

    internal data class VisibleHighProtectionSet(
        val reuseContextKey: TileReuseContextKey,
        val contentRevision: Long,
        val fencesByPage: Map<Long, List<VisibleHighFence>>,
    )

    private data class PrefetchTierResult(
        val selected: Int,
        val obtained: Int,
        val rendered: Int,
        val pending: Boolean,
        val timeExpired: Boolean,
    )

    private data class HistoryPrefetchWorkItem(
        val tile: HistoryRenderTile,
        val scaleBucket: Float,
        val priority: HistoryPrefetchPriority,
        val cacheTier: HistoryPrefetchTier,
    ) {
        val id = HistoryPrefetchTileId(
            pageId = tile.pageId,
            scaleBucketBits = scaleBucket.toBits(),
            tileX = tile.tileX,
            tileY = tile.tileY,
        )
    }

    private enum class HistoryZoomOutCoverageRequirementKind {
        Near,
        MinimumOverview,
        Progressive,
    }

    private data class HistoryZoomOutCoverageRequirementId(
        val kind: HistoryZoomOutCoverageRequirementKind,
        val levelIndex: Int? = null,
    )

    private data class HistoryZoomOutCoverageLevelRequirement(
        val levelIndex: Int,
        val lowerLiveScaleRatio: Float,
        val requirementId: HistoryZoomOutCoverageRequirementId,
    )

    /**
     * Identity for reusable zoom-out coverage. Unlike a prefetch session, it deliberately ignores
     * ordering hints such as direction and current page so those changes cannot discard coverage
     * geometry that is still safe to draw.
     */
    internal data class HistoryZoomOutCoverageGenerationKey(
        val coverageAnchorGeneration: Long,
        val coverageAnchorScaleBits: Int,
        val minimumReachableScaleBits: Int,
        val reuseContextKey: TileReuseContextKey,
    )

    private data class HistoryZoomOutCoveragePlan(
        val sessionKey: HistoryPrefetchSessionKey,
        val generationKey: HistoryZoomOutCoverageGenerationKey,
        val anchorViewportRect: HistoryPrefetchRect,
        val reuseContextKey: TileReuseContextKey,
        val itemsByRequirement: Map<HistoryZoomOutCoverageRequirementId, List<HistoryPrefetchWorkItem>>,
        val levelRequirements: List<HistoryZoomOutCoverageLevelRequirement>,
    ) {
        val requiredTilesByPriority: Map<HistoryPrefetchPriority, List<HistoryPrefetchWorkItem>>
            get() = itemsByRequirement.entries.groupBy(
                keySelector = { (id, _) ->
                    when (id.kind) {
                        HistoryZoomOutCoverageRequirementKind.Near -> HistoryPrefetchPriority.ZoomOutNearCoverage
                        HistoryZoomOutCoverageRequirementKind.MinimumOverview -> HistoryPrefetchPriority.ZoomOutMinimumOverview
                        HistoryZoomOutCoverageRequirementKind.Progressive -> HistoryPrefetchPriority.ZoomOutProgressiveCoverage
                    }
                },
                valueTransform = { it.value },
            ).mapValues { (_, items) -> items.flatten().distinctBy(HistoryPrefetchWorkItem::id) }

        val allRequiredTileIds: Set<HistoryPrefetchTileId>
            get() = itemsByRequirement.values.flatten().mapTo(linkedSetOf(), HistoryPrefetchWorkItem::id)

        val coreRequiredTileIds: Set<HistoryPrefetchTileId>
            get() = itemsByRequirement.filterKeys { id ->
                id.kind == HistoryZoomOutCoverageRequirementKind.Near ||
                    id.kind == HistoryZoomOutCoverageRequirementKind.MinimumOverview
            }.values.flatten().mapTo(linkedSetOf(), HistoryPrefetchWorkItem::id)
    }

    private data class DeferredDisplayBitmapRelease(
        val bitmap: Bitmap,
        val reason: String,
    )

    private data class ProtectedRenderPassSnapshots(
        val snapshotsByKey: Map<TileKey, TileSnapshot>,
    )

    /** Revision-only proof that the current presentation is safe to hold for one pure append. */
    private data class HistoryTileAppendPresentationLatch(
        val baseContentRevision: Long,
        val targetContentRevision: Long,
    )

    private val resolvedScratchPoolMaxSizeBytes = scratchPoolMaxSizeBytes
        ?.coerceAtLeast(1)
        ?: resolveScratchPoolMaxSizeBytes(maxCacheSizeKb)
    private val scratchBitmapPool = BitmapPool(resolvedScratchPoolMaxSizeBytes)
    private val bitmapPaint = createBitmapPaint()
    private val tileOverlayStrokePaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        isAntiAlias = true
    }
    private val tileOverlayFillPaint = Paint().apply {
        style = Paint.Style.FILL
        isAntiAlias = true
    }
    private val tileOverlayTextBackgroundPaint = Paint().apply {
        style = Paint.Style.FILL
        color = Color.argb(180, 0, 0, 0)
        isAntiAlias = true
    }
    private val tileOverlayTextPaint = Paint().apply {
        style = Paint.Style.FILL
        color = Color.WHITE
        textSize = 24f
        isAntiAlias = true
    }
    private val displayQualityPolicy = HistoryTileDisplayQualityPolicy()
    private val tilePresentationState = HistoryTilePresentationState<TileKey, TileSnapshot>()
    // A cache replacement may remove a bitmap that the atomic presentation barrier is still
    // drawing. Detached ownership bridges that gap until the presentation no longer protects it.
    private val detachedPresentationBitmaps = IdentityHashMap<Bitmap, Boolean>()
    private var historyTileAppendPresentationLatch: HistoryTileAppendPresentationLatch? = null
    private val retiredDisplayBitmaps = RetiredDisplayBitmapQueue()
    private var cacheValueInteractionHint = HistoryPrefetchInteractionHint.Idle
    private var activeProtectedDisplayBitmapRefs: IdentityHashMap<Bitmap, Int>? = null
    private var deferredProtectedDisplayBitmapReleases: IdentityHashMap<Bitmap, DeferredDisplayBitmapRelease>? = null
    private val deferredProtectedDisplayBitmapBytes = AtomicLong(0L)
    private var presentationRenderFrameId = 0L
    private val cache = PriorityTileSnapshotCache(
        maxSizeKb = maxCacheSizeKb,
        onEntryRemoved = ::onCacheEntryRemoved,
        isProtected = { key, entry ->
            isActiveRenderPassBitmap(entry.snapshot.bitmap) ||
                isPresentationSnapshotProtected(entry.snapshot) ||
                isVisibleHighEntryProtected(key, entry)
        },
        isStale = ::isCacheEntryStale,
        protectsSamePageFallbackFloor = ::isSamePageFallbackSoftFloorProtected,
        valueRank = { tier -> HistoryTileCacheValuePolicy.evictionRank(tier, cacheValueInteractionHint) },
    )
    /** Recovery keys are tracked separately because they use the visible cache path, not prefetch admission. */
    private val zoomGapRecoveryKeys = linkedSetOf<TileKey>()
    private var currentVisibleProtectionSet: VisibleHighProtectionSet? = null
    private var previousVisibleProtectionSet: VisibleHighProtectionSet? = null
    private var currentScaleCoverageProtectionSet: VisibleHighProtectionSet? = null
    private var previousVisibleProtectionEnabled = true
    private var activeProtectionContentRevision: Long = Long.MIN_VALUE
    private var activeProtectionReuseContextKey: TileReuseContextKey? = null
    private var activeProtectionInvalidation: HistoryTileInvalidation? = null
    private var lastCacheTrimResult = CacheTrimResult(0, 0, maxCacheSizeKb, 0, false)
    private var cacheOverflowPeakKb = 0
    private var cacheOverflowActive = false
    private var nonVisiblePrefetchSuppressedByOverflow = false
    private var pendingPrefetchWork = false
    private var prefetchSession: HistoryTilePrefetchSession<HistoryPrefetchWorkItem>? = null
    private val prefetchSessionsByKey = LinkedHashMap<HistoryPrefetchSessionKey, HistoryTilePrefetchSession<HistoryPrefetchWorkItem>>()
    private var currentZoomOutCoveragePlan: HistoryZoomOutCoveragePlan? = null
    private var activeZoomOutCoveragePlan: HistoryZoomOutCoveragePlan? = null
    private var buildingZoomOutCoveragePlan: HistoryZoomOutCoveragePlan? = null
    private var currentZoomOutCoverageReadiness: HistoryZoomOutCoverageReadiness? = null
    private var zoomOutCoverageAdmissionBlocked = false
    private var serveMinimumOverviewNext = false
    private var zoomOutCoverageReadinessState: InkHistoryRenderState? = null
    private var zoomOutCoverageReadinessViewport: RectF? = null
    private var zoomOutCoverageReadinessBounds: RectF? = null
    private var zoomOutCoverageReadinessCurrentScale = 0f
    private var zoomOutCoverageReadinessStableScale = 0f
    private var updatingZoomOutCoverageReadiness = false
    private var lastPrefetchPriority: HistoryPrefetchPriority? = null
    private var lastPrefetchSliceResult: HistoryPrefetchSliceResult? = null
    private var nextPrefetchDelayMs = P1_PREFETCH_DELAY_MS
    private var cacheMutationRevision = 0L
    private val cacheEvictionCountByTier = HistoryPrefetchTier.entries.associateWith { 0L }.toMutableMap()
    private var strokeQueryLogCounter = 0
    private var tileDrawTraceLogCounter = 0
    private var averageTileRenderDurationNanos = 0L
    private var prefetchAdmissionRejectedCount = 0L
    private var prefetchRasterWithoutNetProgressCount = 0L

    private fun isSamePageFallbackSoftFloorProtected(
        entry: CacheEntry,
        fallbackStats: Pair<Int, Int>,
    ): Boolean {
        if (entry.tier != HistoryPrefetchTier.SamePageFallback) return false
        if (cacheValueInteractionHint != HistoryPrefetchInteractionHint.Idle) return false
        if (lastPrefetchPriority == HistoryPrefetchPriority.VisibleExact ||
            lastPrefetchPriority == HistoryPrefetchPriority.DirectionalHigh ||
            lastPrefetchPriority == HistoryPrefetchPriority.ZoomSafetyVisible ||
            lastPrefetchPriority == HistoryPrefetchPriority.CurrentPageHigh
        ) {
            return false
        }
        val (fallbackCount, fallbackSizeKb) = fallbackStats
        return fallbackCount <= SAME_PAGE_FALLBACK_SOFT_FLOOR_TILES ||
            fallbackSizeKb <= SAME_PAGE_FALLBACK_SOFT_FLOOR_KB
    }

    private fun onCacheEntryRemoved(
        evicted: Boolean,
        reason: String,
        key: TileKey,
        oldEntry: CacheEntry,
        newEntry: CacheEntry?,
    ) {
        zoomGapRecoveryKeys.remove(key)
        historyTileExperimentLog {
            "historyTileCacheEntryRemoved: evicted=$evicted reason=$reason mode=${presentationMode.logName} tier=${oldEntry.tier.label} key=${tileKeySummary(key)} old=${bitmapSummary(oldEntry.snapshot.bitmap)} oldRevision=${oldEntry.snapshot.contentRevision} new=${newEntry?.snapshot?.bitmap?.let(::bitmapSummary) ?: "none"} newTier=${newEntry?.tier?.label ?: "none"} releaseDisplayBitmap=${oldEntry.snapshot.bitmap !== newEntry?.snapshot?.bitmap && !oldEntry.snapshot.bitmap.isRecycled} cacheByTier=${cacheTierSummary()} cacheBytesByTier=${cacheTierBytesSummary()}"
        }
        if (evicted) {
            cacheEvictionCountByTier[oldEntry.tier] = cacheEvictionCountByTier.getValue(oldEntry.tier) + 1L
            historyTileExperimentLog {
                "historyTileCacheEvict: tier=${oldEntry.tier.label} reason=$reason key=${tileKeySummary(key)} cacheByTier=${cacheTierSummary()} cacheBytesByTier=${cacheTierBytesSummary()} cacheSizeKb=${cache.size()}/${cache.maxSize()}"
            }
        }
        if (oldEntry.snapshot.bitmap !== newEntry?.snapshot?.bitmap && !oldEntry.snapshot.bitmap.isRecycled) {
            val releaseReason = "cacheEntryRemoved evicted=$evicted reason=$reason tier=${oldEntry.tier.label} key=${tileKeySummary(key)} oldRevision=${oldEntry.snapshot.contentRevision}"
            if (isPresentationSnapshotProtected(oldEntry.snapshot)) {
                detachPresentationBitmap(oldEntry.snapshot.bitmap, releaseReason)
            } else {
                recycleDisplayBitmap(bitmap = oldEntry.snapshot.bitmap, reason = releaseReason)
            }
        }
        refreshZoomOutCoverageReadiness()
    }

    private fun detachPresentationBitmap(bitmap: Bitmap, reason: String) {
        if (bitmap.isRecycled || detachedPresentationBitmaps.put(bitmap, true) != null) return
        historyTileExperimentLog {
            "historyTileDetachedPresentationBitmap: action=retain reason=$reason bitmap=${bitmapSummary(bitmap)} bitmapFp=${bitmapFingerprint(bitmap)} detachedCount=${detachedPresentationBitmaps.size}"
        }
    }

    /** Releases only cache-detached bitmaps that neither the current nor pending presentation owns. */
    private fun releaseUnprotectedDetachedPresentationBitmaps(reason: String) {
        val iterator = detachedPresentationBitmaps.keys.iterator()
        var releasedCount = 0
        while (iterator.hasNext()) {
            val bitmap = iterator.next()
            if (isPresentationBitmapProtected(bitmap)) continue
            iterator.remove()
            if (!bitmap.isRecycled) {
                recycleDisplayBitmap(
                    bitmap = bitmap,
                    reason = "detachedPresentationReleased trigger=$reason",
                )
                releasedCount += 1
            }
        }
        if (releasedCount > 0) {
            historyTileExperimentLog {
                "historyTileDetachedPresentationBitmap: action=release trigger=$reason released=$releasedCount remaining=${detachedPresentationBitmaps.size}"
            }
        }
    }

    private fun recordCacheTrimResult(
        result: CacheTrimResult,
        reason: String,
        releasePreviousProtection: Boolean = true,
    ) {
        var effectiveResult = result
        if (effectiveResult.remainingOverBudgetKb > 0 &&
            effectiveResult.blockedByProtectedEntries &&
            previousVisibleProtectionSet != null &&
            releasePreviousProtection
        ) {
            previousVisibleProtectionEnabled = false
            val retryResult = try {
                cache.trimToSize(cache.maxSize(), reason = "$reason:releasePreviousProtection")
            } finally {
                previousVisibleProtectionEnabled = true
            }
            effectiveResult = retryResult.copy(
                evictedCount = effectiveResult.evictedCount + retryResult.evictedCount,
            )
        }
        val overSoftBudgetKb = (effectiveResult.sizeKbAfter - cache.maxSize()).coerceAtLeast(0)
        val blockedByVisibleProtection = effectiveResult.blockedByProtectedEntries && overSoftBudgetKb > 0
        lastCacheTrimResult = effectiveResult.copy(
            targetSizeKb = cache.maxSize(),
            remainingOverBudgetKb = overSoftBudgetKb,
            blockedByProtectedEntries = blockedByVisibleProtection,
        )
        if (overSoftBudgetKb > 0) {
            cacheOverflowPeakKb = max(cacheOverflowPeakKb, overSoftBudgetKb)
            if (!cacheOverflowActive) {
                cacheOverflowActive = true
                historyTileExperimentLog {
                    "historyTileCacheOverflow: action=begin reason=$reason overBudgetKb=$overSoftBudgetKb cacheSizeKb=${cache.size()} softBudgetKb=${cache.maxSize()} blockedByProtection=$blockedByVisibleProtection"
                }
            } else {
                historyTileExperimentLog {
                    "historyTileCacheOverflow: action=update reason=$reason overBudgetKb=$overSoftBudgetKb peakKb=$cacheOverflowPeakKb blockedByProtection=$blockedByVisibleProtection"
                }
            }
        } else if (cacheOverflowActive) {
            historyTileExperimentLog {
                "historyTileCacheOverflow: action=recovered reason=$reason peakKb=$cacheOverflowPeakKb cacheSizeKb=${cache.size()} softBudgetKb=${cache.maxSize()}"
            }
            cacheOverflowActive = false
            cacheOverflowPeakKb = 0
        }
    }

    private fun protectedVisibleCacheStats(): Pair<Int, Int> {
        var count = 0
        var sizeKb = 0
        synchronized(cache) {
            val snapshots = cache.snapshot()
            val tiers = cache.tierSnapshot()
            snapshots.forEach { (key, snapshot) ->
                val tier = tiers[key] ?: return@forEach
                if (isVisibleHighEntryProtected(key, CacheEntry(snapshot, tier))) {
                    count += 1
                    sizeKb += (snapshot.bitmap.allocationByteCount / 1024).coerceAtLeast(1)
                }
            }
        }
        return count to sizeKb
    }

    private fun protectedZoomOutCoreCacheStats(): Pair<Int, Int> {
        var count = 0
        var sizeKb = 0
        synchronized(cache) {
            cache.snapshot().forEach { (key, snapshot) ->
                if (isSnapshotCurrentForActiveProtection(snapshot) &&
                    (isCoreZoomOutCoverageEntry(key, activeZoomOutCoveragePlan) ||
                        isCoreZoomOutCoverageEntry(key, buildingZoomOutCoveragePlan))
                ) {
                    count += 1
                    sizeKb += (snapshot.bitmap.allocationByteCount / 1024).coerceAtLeast(1)
                }
            }
        }
        return count to sizeKb
    }

    private fun isActiveRenderPassBitmap(bitmap: Bitmap): Boolean {
        return activeProtectedDisplayBitmapRefs?.containsKey(bitmap) == true
    }

    private fun isPresentationSnapshotProtected(snapshot: TileSnapshot): Boolean {
        return isPresentationBitmapProtected(snapshot.bitmap)
    }

    private fun isPresentationBitmapProtected(bitmap: Bitmap): Boolean {
        return tilePresentationState.protectedSnapshots().any { it.bitmap === bitmap }
    }

    private fun isVisibleHighEntryProtected(
        key: TileKey,
        entry: CacheEntry,
    ): Boolean {
        if (!isSnapshotCurrentForActiveProtection(entry.snapshot)) return false
        if (entry.tier == HistoryPrefetchTier.ZoomSafetyHigh) return true
        return isVisibleHighEntryProtectedBySet(key, currentVisibleProtectionSet) ||
            (previousVisibleProtectionEnabled &&
                isVisibleHighEntryProtectedBySet(key, previousVisibleProtectionSet)) ||
            (entry.tier == HistoryPrefetchTier.CurrentScaleCoverage &&
                isVisibleHighEntryProtectedBySet(key, currentScaleCoverageProtectionSet)) ||
            (entry.tier == HistoryPrefetchTier.ZoomOutCoverage &&
                isCoreZoomOutCoverageEntry(key, activeZoomOutCoveragePlan)) ||
            (entry.tier == HistoryPrefetchTier.ZoomOutCoverage &&
                isCoreZoomOutCoverageEntry(key, buildingZoomOutCoveragePlan))
    }

    private fun isCoreZoomOutCoverageEntry(
        key: TileKey,
        plan: HistoryZoomOutCoveragePlan?,
    ): Boolean {
        val fallbackKey = key.fallbackKey
        if (plan == null || fallbackKey.reuseContextKey != plan.reuseContextKey) return false
        return HistoryPrefetchTileId(
            pageId = fallbackKey.pageId,
            scaleBucketBits = fallbackKey.scaleBucketBits,
            tileX = fallbackKey.tileX,
            tileY = fallbackKey.tileY,
        ) in plan.coreRequiredTileIds
    }

    private fun isVisibleHighEntryProtectedBySet(
        key: TileKey,
        protectionSet: VisibleHighProtectionSet?,
    ): Boolean {
        if (protectionSet == null || protectionSet.contentRevision != activeProtectionContentRevision) {
            return false
        }
        val fallbackKey = key.fallbackKey
        if (fallbackKey.reuseContextKey != protectionSet.reuseContextKey) return false
        return protectionSet.fencesByPage[fallbackKey.pageId].orEmpty().any { fence ->
            fallbackKey.scaleBucketBits == fence.scaleBucketBits &&
                fallbackKey.tileX in fence.minTileX..fence.maxTileX &&
                fallbackKey.tileY in fence.minTileY..fence.maxTileY
        }
    }

    private fun isCacheEntryStale(@Suppress("UNUSED_PARAMETER") key: TileKey, entry: CacheEntry): Boolean {
        if (activeProtectionContentRevision == Long.MIN_VALUE) return false
        return !isSnapshotCurrentForActiveProtection(entry.snapshot)
    }

    private fun isSnapshotCurrentForActiveProtection(snapshot: TileSnapshot): Boolean {
        if (snapshot.bitmap.isRecycled || snapshot.reuseContextKey != activeProtectionReuseContextKey) return false
        val invalidation = activeProtectionInvalidation
        return if (invalidation != null) {
            !invalidation.isTileDirty(
                pageId = snapshot.pageId,
                tileX = snapshot.tileX,
                tileY = snapshot.tileY,
                tileDocumentRect = snapshot.coreDocumentRect,
                scaleBucket = snapshot.scaleBucket,
                snapshotContentRevision = snapshot.contentRevision,
            )
        } else {
            snapshot.contentRevision == activeProtectionContentRevision
        }
    }

    init {
        if (historyTileBitmapSamplingOverrideEnabled) {
            logHistoryTile("historyTileBitmapSamplingOverride: filter=false antiAlias=false")
        }
        if (historyTileDestinationRectSnapOverrideEnabled) {
            logHistoryTile("historyTileDestinationRectSnapOverride: integer-pixel destination rects enabled")
        }
        if (historyTileExperimentLogsEnabled) {
            logHistoryTile("historyTileBitmapWatermark: baked tile bitmap watermarks enabled")
        }
        historyTileExperimentLog {
            "historyTilePresentationInit: mode=${presentationMode.logName} twoPhase=${presentationMode.collectBeforeDraw} displayScratchSeparated=${presentationMode.displayScratchSeparated} immutableDisplay=${presentationMode.usesImmutableDisplaySnapshots} retireQueue=${presentationMode.usesRetireQueue} maxCacheSizeKb=$maxCacheSizeKb scratchPoolMaxBytes=$resolvedScratchPoolMaxSizeBytes tileSizePx=$tileSizePx scaleBucketStep=$scaleBucketStep"
        }
    }

    override fun render(
        canvas: Canvas,
        state: InkHistoryRenderState,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?
    ) {
        cacheValueInteractionHint = state.prefetchInteractionHint
        val visibleDocumentRect = state.viewportRect
        if (visibleDocumentRect == null) {
            if (state.cacheOnlyComposition) return
            delegate.render(canvas, state, strokeDrawer)
            return
        }

        val documentBounds = state.resolveHistoryDocumentBounds() ?: run {
            if (state.cacheOnlyComposition) return
            delegate.render(canvas, state, strokeDrawer)
            return
        }

        val clippedVisibleDocumentRect = RectF(visibleDocumentRect)
        if (!clippedVisibleDocumentRect.intersect(documentBounds)) {
            return
        }

        val scaleBucket = bucketScale(state.historyRenderScaleBucket ?: state.renderScaleBucket ?: state.viewportTransform.safeScale)
        val stableForViewportCatchUp = state.viewportInteraction == HistoryViewportInteraction.Settled &&
            !state.isInteracting &&
            !state.isFastScrolling &&
            !state.pdfZoomingOutActive &&
            !state.viewportScaleUnsettled &&
            !state.deferCacheMisses
        val rasterBudget = HistoryTileRasterPolicy.resolve(state)
        val zoomGapRasterBudget = HistoryTileRasterPolicy.resolveZoomGap(state)
        val boundedInteractiveTileRendering = rasterBudget.interactive && rasterBudget.allowsRasterization
        val useCachedTilesOnly = state.shouldUseCachedHistoryTilesOnly() ||
            stableForViewportCatchUp || boundedInteractiveTileRendering
        val suppressNewTileRenders = state.shouldSuppressNewHistoryTileRenders()
        val settled = state.viewportInteraction == HistoryViewportInteraction.Settled &&
            !(state.isInteracting || state.viewportScaleUnsettled || state.deferCacheMisses)
        val visibleBounds = RectF(0f, 0f, canvas.width.toFloat(), canvas.height.toFloat())
        val stableScaleBucket = bucketScale(state.renderScaleBucket ?: state.viewportTransform.safeScale)
        val visibleTiles = planTiles(state,
            visibleDocumentRect = clippedVisibleDocumentRect,
            documentBounds = documentBounds,
            viewportTransform = state.viewportTransform,
            scaleBucket = scaleBucket,
            tileSizePx = tileSizePx,
            snapToPixels = settled,
        )
        invalidatePresentationFor(state)
        debugHistoryTileLog {
            "historyTileRenderPass: frame=${state.historyFrameId} mode=${presentationMode.logName} visible=${visibleTiles.size} range=${visibleTiles.tileRangeSummary()} interacting=${state.isInteracting} interaction=${state.viewportInteraction} fastScroll=${state.isFastScrolling} zoomOut=${state.pdfZoomingOutActive} scaleUnsettled=${state.viewportScaleUnsettled} useCachedTilesOnly=$useCachedTilesOnly settled=$settled historyRenderScaleBucket=$scaleBucket stableRenderScaleBucket=${state.renderScaleBucket} viewportRect=$clippedVisibleDocumentRect"
        }
        val drawBackgroundOutsideTiles = state.renderPageBackgrounds
        val backgroundRenderState = if (drawBackgroundOutsideTiles) {
            drawVisiblePageBackgrounds(canvas, state, clippedVisibleDocumentRect)
            state.copy(renderPageBackgrounds = false)
        } else {
            state
        }
        val renderState = backgroundRenderState
        val qualityProtectionActive = state.viewportInteraction != HistoryViewportInteraction.Settled ||
            state.viewportScaleUnsettled || state.pdfZoomingOutActive || state.immediateViewportCatchUp
        val gestureProtectionSet = if (qualityProtectionActive) {
            val stableVisibleTiles = planTiles(state,
                visibleDocumentRect = clippedVisibleDocumentRect,
                documentBounds = documentBounds,
                viewportTransform = state.viewportTransform,
                scaleBucket = stableScaleBucket,
                tileSizePx = tileSizePx,
                snapToPixels = false,
            )
            buildVisibleHighProtectionSet(
                state = renderState,
                visibleTiles = stableVisibleTiles,
                documentBounds = documentBounds,
                scaleBucket = stableScaleBucket,
            )
        } else {
            null
        }
        updateVisibleHighProtectionSets(
            state = renderState,
            visibleTiles = visibleTiles,
            documentBounds = documentBounds,
            scaleBucket = scaleBucket,
            allowDemote = !qualityProtectionActive,
            gestureProtectionSet = gestureProtectionSet,
        )
        beginPresentationPass(
            phase = "render",
            frameId = renderState.historyFrameId,
            advancesRetireAging = true,
        )
        val diagnostics = RenderPassDiagnostics(
            zoomDirection = HistoryZoomGapPolicy.direction(renderState).diagnosticName,
        )
        val trackedZoomGapKeysAtPassStart = zoomGapRecoveryKeys.size
        var zoomGapRenders = 0
        var zoomGapPassStartNanos: Long? = null
        val requiredVisibleInkTiles = ArrayList<VisibleInkTile>(visibleTiles.size)
        val requiredVisibleTileCountByStrokeId = linkedMapOf<Int, Int>()
        visibleTiles.forEach { tile ->
            val tileStrokeIds = renderableStrokeIdsForTile(renderState, tile.documentRect)
            if (!hasRenderableInkForTile(
                    state = renderState,
                    tile = tile,
                    documentBounds = documentBounds,
                    scaleBucket = scaleBucket,
                    coreTileStrokeIds = tileStrokeIds,
                )
            ) {
                removeCurrentTileSnapshotForEmptyTile(
                    state = renderState,
                    tile = tile,
                    documentBounds = documentBounds,
                    scaleBucket = scaleBucket,
                )
                diagnostics.visibleEmptyTileCount += 1
                return@forEach
            }
            requiredVisibleInkTiles += VisibleInkTile(tile, tileStrokeIds)
            diagnostics.visibleInkTileCount += 1
            tileStrokeIds.forEach { strokeId ->
                requiredVisibleTileCountByStrokeId[strokeId] =
                    (requiredVisibleTileCountByStrokeId[strokeId] ?: 0) + 1
            }
        }
        val requiredPresentationTileKeys = requiredVisibleInkTiles
            .associateTo(linkedMapOf()) { required ->
                presentationTileKey(renderState, required.tile, documentBounds, scaleBucket) to required
            }
        // A retained presentation keeps ownership of matching target tiles during a transition.
        // Reuse may still cover those tiles geometrically, but must not replace or double-draw
        // their committed bitmap.
        val presentationOwnedTileCoordinates = requiredPresentationTileKeys
            .filterKeys { key -> key in tilePresentationState.currentSnapshots() }
            .values
            .mapTo(linkedSetOf()) { required -> required.tile.coordinate() }
        val allRequiredTargetExactAlreadyCached = requiredVisibleInkTiles.isNotEmpty() &&
            requiredVisibleInkTiles.all { required ->
                currentExactTileSnapshot(renderState, required.tile, documentBounds, scaleBucket) != null
            }
        // Reusable coverage is needed whenever target exact snapshots are incomplete, regardless
        // of viewport interaction state. It owns fully covered tiles before normal presentation
        // can expose a transparent hole.
        val reusableCoverageActive = requiredVisibleInkTiles.isNotEmpty() &&
            !allRequiredTargetExactAlreadyCached &&
            state.historyTileAppendMutation == null
        val reusableCoveragePlan = if (reusableCoverageActive) {
            drawReusableCoverageCachedTiles(
                canvas = canvas,
                state = renderState,
                visibleDocumentRect = clippedVisibleDocumentRect,
                visibleBounds = visibleBounds,
                documentBounds = documentBounds,
                currentVisibleTiles = requiredVisibleInkTiles.map { it.tile },
                currentScaleBucket = scaleBucket,
                stableScaleBucket = stableScaleBucket,
                snapToPixels = settled,
                diagnostics = diagnostics,
                skipReuseDrawingForExactRequest = allRequiredTargetExactAlreadyCached,
                retainedPresentationSnapshots = tilePresentationState.currentSnapshots().values,
                presentationOwnedTileCoordinates = presentationOwnedTileCoordinates,
            )
        } else {
            ViewportCatchUpPriorityPlan(
                tileCoordinates = emptySet(),
                synchronousTileBudget = 0,
            )
        }
        // Preserve a complete retained presentation until its exact replacement can commit. A
        // bounded immediate raster is only allowed when an expanded transition exposes an ink
        // tile that neither the retained presentation nor reusable coverage can draw.
        val transitionGapCatchUpEnabled = state.immediateViewportCatchUp &&
            state.deferCacheMisses &&
            tilePresentationState.currentSnapshots().isNotEmpty() &&
            requiredVisibleInkTiles.any { required ->
                required.tile.coordinate() !in reusableCoveragePlan.coveredByReusableCoverageTileCoordinates &&
                    presentationTileKey(renderState, required.tile, documentBounds, scaleBucket) !in
                    tilePresentationState.currentSnapshots()
            }
        val effectiveRasterBudget = if (transitionGapCatchUpEnabled) {
            HistoryTileRasterPolicy.resolve(renderState.copy(deferCacheMisses = false))
        } else {
            rasterBudget
        }
        val viewportCatchUpActive = stableForViewportCatchUp || transitionGapCatchUpEnabled
        val renderedVisibleTileCountByStrokeId = linkedMapOf<Int, Int>()
        val skippedTiles = ArrayList<HistoryRenderTile>()
        val staleTiles = ArrayList<HistoryRenderTile>()
        val frameFingerprintSamples = if (historyTileExperimentLogsEnabled) ArrayList<FrameFingerprintSample>(visibleTiles.size) else null
        // History presentation is always collected before drawing. This is independent of the
        // legacy Samsung workaround: it prevents a newly rendered exact tile from replacing only
        // one part of an already committed coverage composition.
        val preparedTileDraws = ArrayList<PreparedTileDraw>(requiredVisibleInkTiles.size)
        val coverageSnapshotsByTile = linkedMapOf<TileKey, TileSnapshot>()
        val exactSnapshotsByTile = linkedMapOf<TileKey, TileSnapshot>()
        val protectedRenderPassSnapshots = captureProtectedRenderPassSnapshots(
            state = renderState,
            visibleTiles = requiredVisibleInkTiles.map { it.tile },
            documentBounds = documentBounds,
            scaleBucket = scaleBucket,
        )
        val viewportCatchUpPriorityPlan = selectViewportCatchUpPriorityTiles(
            state = renderState,
            visibleTiles = requiredVisibleInkTiles.map { it.tile },
            visibleBounds = visibleBounds,
            documentBounds = documentBounds,
            scaleBucket = scaleBucket,
            reusableCoverageAtRequestedQualityTileCoordinates =
                reusableCoveragePlan.reusableCoverageAtRequestedQualityTileCoordinates,
            allowDeferredCatchUp = transitionGapCatchUpEnabled,
        )
        val synchronousRenderTimeBudgetNanos = effectiveRasterBudget.timeBudgetNanos
        val coverageCriticalPanEnabled = state.cacheOnlyComposition &&
            state.viewportInteraction == HistoryViewportInteraction.Pan &&
            !state.deferCacheMisses && !state.shouldSuppressNewHistoryTileRenders()
        val interactivePriorityTileCoordinates = if (boundedInteractiveTileRendering || coverageCriticalPanEnabled) {
            rankViewportCatchUpPriorityTiles(
                visibleTiles = requiredVisibleInkTiles.map { it.tile }.filterNot { tile ->
                    hasExactCurrentTileSnapshot(
                        state = renderState,
                        tile = tile,
                        documentBounds = documentBounds,
                        scaleBucket = scaleBucket,
                    )
                }.filterNot { tile -> tile.coordinate() in reusableCoveragePlan.coveredByReusableCoverageTileCoordinates },
                bounds = visibleBounds,
            )
                .take(maxOf(effectiveRasterBudget.maxTiles, if (coverageCriticalPanEnabled) 1 else 0))
                .mapTo(linkedSetOf()) { it.coordinate() }
        } else {
            emptySet()
        }
        val viewportCatchUpPriorityActive = viewportCatchUpActive
        val prioritySynchronousTileBudget = if (viewportCatchUpPriorityActive) {
            viewportCatchUpPriorityPlan.synchronousTileBudget
        } else {
            maxOf(effectiveRasterBudget.maxTiles, if (coverageCriticalPanEnabled) 1 else 0)
        }
        var prioritySynchronousTiles = 0
        val viewportCatchUpStartNanos = nanoTime()
        beginRenderPassBitmapProtection(protectedRenderPassSnapshots?.snapshotsByKey?.values.orEmpty())
        try {

        for (requiredTile in requiredVisibleInkTiles) {
            val tile = requiredTile.tile
            val tileStrokeIds = requiredTile.tileStrokeIds
            val viewportCatchUpTile = if (viewportCatchUpPriorityActive) {
                tile.coordinate() in viewportCatchUpPriorityPlan.tileCoordinates
            } else {
                shouldRenderViewportCatchUpTile(renderState)
            }
            val tileCoordinates = tile.coordinate()
            val reusableCoverageCoveredTile = reusableCoverageActive &&
                tileCoordinates in reusableCoveragePlan.coveredByReusableCoverageTileCoordinates
            val reusableCoverageWithQualityDebtTile = reusableCoverageActive &&
                tileCoordinates in reusableCoveragePlan.reusableCoverageWithQualityDebtTileCoordinates
            val priorityCandidate = shouldRenderPriorityTile(renderState, tileStrokeIds) ||
                viewportCatchUpTile || tileCoordinates in interactivePriorityTileCoordinates
            val withinBudget = canStartSynchronousTileRender(
                passStartNanos = viewportCatchUpStartNanos,
                timeBudgetNanos = synchronousRenderTimeBudgetNanos,
                renderedTileCount = prioritySynchronousTiles,
                interaction = state.viewportInteraction,
            )
            val coverageCriticalPanTile = coverageCriticalPanEnabled &&
                prioritySynchronousTiles == 0 &&
                tileCoordinates in interactivePriorityTileCoordinates &&
                !reusableCoverageCoveredTile
            val priorityTile = useCachedTilesOnly && !suppressNewTileRenders &&
                prioritySynchronousTiles < prioritySynchronousTileBudget && priorityCandidate &&
                (withinBudget || coverageCriticalPanTile)
            val admissionReason = when {
                suppressNewTileRenders -> HistoryTileRasterAdmissionReason.SuppressedForZoom
                reusableCoverageCoveredTile -> HistoryTileRasterAdmissionReason.ReusableCoverageAvailable
                coverageCriticalPanTile && priorityTile -> HistoryTileRasterAdmissionReason.CoverageCriticalPan
                priorityTile -> HistoryTileRasterAdmissionReason.AllowedWithinBudget
                priorityCandidate && prioritySynchronousTiles >= prioritySynchronousTileBudget -> HistoryTileRasterAdmissionReason.TileBudgetExhausted
                priorityCandidate && !withinBudget -> HistoryTileRasterAdmissionReason.DeferredByEstimatedCost
                else -> HistoryTileRasterAdmissionReason.NotPriorityCandidate
            }
            if (admissionReason == HistoryTileRasterAdmissionReason.DeferredByEstimatedCost) {
                diagnostics.rasterDeferredByEstimatedCostCount += 1
            }
            debugHistoryTileLog {
                "historyTilePlan: frame=${state.historyFrameId} mode=${presentationMode.logName} ${tileSummary(tile)} strokeIds=${tileStrokeIds.size} priorityTile=$priorityTile admission=$admissionReason allowInteractive=${state.allowInteractiveTileMissRenders} coverageCriticalPan=$coverageCriticalPanTile averageTileRenderNanos=$averageTileRenderDurationNanos budgetNanos=$synchronousRenderTimeBudgetNanos reusableCoverageCoveredTile=$reusableCoverageCoveredTile useCachedTilesOnly=$useCachedTilesOnly suppressNewTileRenders=$suppressNewTileRenders settled=$settled"
            }
            // A reusable composition may own the current pixels, but its target exact snapshot
            // still belongs to this request's atomic candidate set.
            currentExactTileSnapshot(renderState, tile, documentBounds, scaleBucket)
                ?.let { snapshot ->
                    exactSnapshotsByTile[presentationTileKey(renderState, tile, documentBounds, scaleBucket)] =
                        snapshotForCurrentPresentation(renderState, snapshot)
                }
            if (reusableCoverageCoveredTile) {
                diagnostics.reusableCoverageCount += 1
                if (reusableCoverageWithQualityDebtTile) {
                    diagnostics.nonExactTileCount += 1
                    diagnostics.visibleFallbackTileCount += 1
                    diagnostics.visibleExactMissTileCount += 1
                }
                debugHistoryTileLog {
                    "historyTileDrawSkip: frame=${state.historyFrameId} ${tileSummary(tile)} reason=coveredByReusableComposition useCachedTilesOnly=$useCachedTilesOnly priorityTile=$priorityTile"
                }
                // The reusable composition owns this frame's pixels. During settled catch-up we
                // may still build the exact target snapshot, but publish it on the next frame so
                // translucent ink is never drawn once from the fallback and again from the exact
                // tile in the same frame.
                if (reusableCoverageWithQualityDebtTile && priorityTile && !suppressNewTileRenders) {
                    val tileRenderStartNanos = nanoTime()
                    val generated = obtainTileBitmap(
                        state = renderState,
                        tile = tile,
                        documentBounds = documentBounds,
                        scaleBucket = scaleBucket,
                        strokeDrawer = strokeDrawer,
                        allowSynchronousRender = true,
                        allowFallbacks = false,
                        diagnostics = diagnostics,
                        protectedSnapshots = protectedRenderPassSnapshots,
                        requestClass = if (viewportCatchUpPriorityActive) {
                            HistoryRenderRequestClass.ViewportCatchUp
                        } else {
                            HistoryRenderRequestClass.VisibleExact
                        },
                    )
                    if (generated?.displayPath == HistoryTileDisplayPath.RenderedCurrent) {
                        prioritySynchronousTiles += 1
                        if (coverageCriticalPanTile) diagnostics.coverageCriticalPanRenderCount += 1
                        recordTileRenderDuration(nanoTime() - tileRenderStartNanos)
                    }
                }
                continue
            }
            val tileRenderStartNanos = if (priorityTile) nanoTime() else 0L
            var obtained = obtainTileBitmap(
                state = renderState,
                tile = tile,
                documentBounds = documentBounds,
                scaleBucket = scaleBucket,
                strokeDrawer = strokeDrawer,
                allowSynchronousRender = !useCachedTilesOnly || priorityTile,
                // Reuse owns only fully covered tiles, which continued above. An uncovered tile
                // must still be able to use its best cached fallback instead of becoming a hole.
                allowFallbacks = !reusableCoverageCoveredTile,
                diagnostics = diagnostics,
                protectedSnapshots = protectedRenderPassSnapshots,
                requestClass = if (viewportCatchUpPriorityActive) {
                    HistoryRenderRequestClass.ViewportCatchUp
                } else {
                    HistoryRenderRequestClass.VisibleExact
                },
                notifyCacheMissDeferred = !HistoryZoomGapPolicy.isZoomOutGap(renderState),
            )
            val isZoomGapCandidate = obtained == null &&
                HistoryZoomGapPolicy.isZoomOutGap(renderState) &&
                HistoryZoomGapPolicy.selectCandidate(
                    hasExactCurrentSnapshot = false,
                    hasReusableCoverage = reusableCoverageCoveredTile,
                    hasFallback = false,
                    allowZoomGapRecovery = true,
                ) == HistoryTileDisplayCandidate.ZoomGapRecovery
            if (isZoomGapCandidate) {
                diagnostics.zoomGapCandidateCount += 1
                val recoveryStartedAtNanos = zoomGapPassStartNanos
                val recoveryScaleBucket = displayQualityPolicy.quantizeVisibleScaleBucket(
                    liveViewportScale = renderState.viewportTransform.safeScale,
                    bucketScale = ::bucketScale,
                )
                val recoverySkipReason = when {
                    !zoomGapRasterBudget.allowsRasterization -> "budgetUnavailable"
                    zoomGapRenders >= zoomGapRasterBudget.maxTiles -> "perFrameLimit"
                    recoveryScaleBucket == null -> "noQualifiedBucket"
                    recoveryStartedAtNanos != null &&
                        nanoTime() - recoveryStartedAtNanos >= zoomGapRasterBudget.timeBudgetNanos -> "timeBudgetExceeded"
                    else -> null
                }
                if (recoverySkipReason == null) {
                    val qualifiedRecoveryScaleBucket = checkNotNull(recoveryScaleBucket)
                    // The recovery clock starts at the first real uncovered candidate, not at the
                    // beginning of the render pass. Earlier cache/coverage work must not consume
                    // the one controlled attempt reserved for this hole.
                    if (zoomGapPassStartNanos == null) {
                        zoomGapPassStartNanos = nanoTime()
                    }
                    val gapRenderStartNanos = nanoTime()
                    val recovered = obtainTileBitmap(
                        state = renderState,
                        tile = tile,
                        documentBounds = documentBounds,
                        scaleBucket = qualifiedRecoveryScaleBucket,
                        strokeDrawer = strokeDrawer,
                        allowSynchronousRender = true,
                        allowZoomGapRasterization = true,
                        allowFallbacks = false,
                        diagnostics = diagnostics,
                        protectedSnapshots = protectedRenderPassSnapshots,
                        requestClass = HistoryRenderRequestClass.ZoomGapRecovery,
                        notifyCacheMissDeferred = false,
                    )
                    zoomGapRenders += 1
                    diagnostics.zoomGapRecoveryAttemptedCount += 1
                    if (recovered?.displayPath == HistoryTileDisplayPath.RenderedCurrent) {
                        diagnostics.zoomGapRecoveryCount += 1
                        diagnostics.zoomGapRecoveryRenderedCount += 1
                        diagnostics.zoomGapRecoveryScaleBucket = qualifiedRecoveryScaleBucket
                        recordTileRenderDuration(nanoTime() - gapRenderStartNanos)
                    }
                    // This bitmap is deliberately coverage/fallback only. Even when its key is
                    // current for the recovery bucket, it must never become an exact candidate
                    // for the live request's target bucket.
                    obtained = recovered?.copy(
                        currentForRequestedKey = false,
                        exactCandidateEligible = false,
                    )
                } else {
                    diagnostics.zoomGapRecoverySkippedReason = recoverySkipReason
                }
            }
            if (priorityTile && obtained?.displayPath == HistoryTileDisplayPath.RenderedCurrent) {
                prioritySynchronousTiles += 1
                if (coverageCriticalPanTile) diagnostics.coverageCriticalPanRenderCount += 1
                recordTileRenderDuration(nanoTime() - tileRenderStartNanos)
            }
            if (obtained == null) {
                diagnostics.noDisplayCandidateCount += 1
                debugHistoryTileLog {
                    "historyTileDrawSkip: frame=${state.historyFrameId} ${tileSummary(tile)} reason=cacheMissSkip useCachedTilesOnly=$useCachedTilesOnly priorityTile=$priorityTile"
                }
                skippedTiles += tile
                diagnostics.visibleUncoveredTileCount += 1
                diagnostics.visibleExactMissTileCount += 1
                diagnostics.visibleTransparentForCorrectnessTileCount += 1
                diagnostics.visibleQualityMissTileCount += 1
                continue
            }
            if (obtained.displayPath == HistoryTileDisplayPath.CurrentScaleFallback) {
                diagnostics.fallbackCoverageCount += 1
            }
            val tileKey = presentationTileKey(renderState, tile, documentBounds, scaleBucket)
            val higherQualifiedSnapshot = if (renderState.viewportInteraction == HistoryViewportInteraction.Pan ||
                renderState.viewportInteraction == HistoryViewportInteraction.FastPanOrFling
            ) {
                findQualifiedSnapshotCoveringVisibleTile(
                    state = renderState,
                    tile = tile,
                    selectedSnapshot = obtained.snapshot,
                    visibleDocumentRect = clippedVisibleDocumentRect,
                )
            } else {
                null
            }
            val presentationCandidate = higherQualifiedSnapshot ?: obtained.snapshot
            val presentationCandidateIsCurrent = isSnapshotCurrentForReuse(renderState, presentationCandidate)
            val currentPresentationCandidate = if (presentationCandidateIsCurrent) {
                snapshotForCurrentPresentation(renderState, presentationCandidate)
            } else {
                presentationCandidate
            }
            coverageSnapshotsByTile[tileKey] = currentPresentationCandidate
            if (obtained.exactCandidateEligible &&
                (obtained.currentForRequestedKey || higherQualifiedSnapshot != null ||
                    presentationCandidate.scaleBucket + 0.0001f >= scaleBucket) &&
                presentationCandidateIsCurrent
            ) {
                // A current snapshot at higher density is a valid exact replacement for the
                // target tile even when its cache key was built for a finer bucket. Normalize
                // presentation metadata without rewriting the cache so an atomic append commit
                // becomes a homogeneous base for the next consecutive append.
                exactSnapshotsByTile[tileKey] = currentPresentationCandidate
            }
            val drawParams = visibleTileDrawParamsForSnapshot(
                tile = tile,
                snapshot = obtained.snapshot,
                viewportTransform = renderState.viewportTransform,
                visibleBounds = visibleBounds,
                snapToPixels = settled,
            ) ?: continue
            val fullyVisible = visibleBounds.contains(
                drawParams.destinationRect.left,
                drawParams.destinationRect.top,
                drawParams.destinationRect.right,
                drawParams.destinationRect.bottom,
            )
            val preparedTileDraw = PreparedTileDraw(
                tile = tile,
                tileStrokeIds = tileStrokeIds,
                obtained = obtained,
                drawParams = drawParams,
                fullyVisible = fullyVisible,
            )
            preparedTileDraws += preparedTileDraw
        }
        val presentationSelection = selectTilePresentation(
            state = renderState,
            scaleBucket = scaleBucket,
            requiredTileKeys = requiredPresentationTileKeys.keys,
            coverageSnapshots = coverageSnapshotsByTile,
            exactSnapshots = exactSnapshotsByTile,
        )
        val selectedPresentationSnapshots = preparedTileDraws.associate { prepared ->
                presentationTileKey(renderState, prepared.tile, documentBounds, scaleBucket) to prepared.obtained.snapshot
            } + presentationSelection.snapshotsByTile
        val presentationTileDraws = preparePresentationTileDraws(
            state = renderState,
            documentBounds = documentBounds,
            scaleBucket = scaleBucket,
            requiredTiles = requiredVisibleInkTiles,
            // A retained presentation remains the atomic base, but it can predate an expanded
            // viewport. Fill only keys it does not own with qualified candidates prepared for
            // this frame so a transition never turns newly exposed ink into a transparent hole.
            // Existing presentation entries win, preserving its atomic replacement barrier.
            selectedSnapshots = selectedPresentationSnapshots,
            visibleBounds = visibleBounds,
            snapToPixels = settled,
        ).filterNot { preparedTileDraw ->
            preparedTileDraw.tile.coordinate() in reusableCoveragePlan.coveredByReusableCoverageTileCoordinates &&
                preparedTileDraw.tile.coordinate() !in presentationOwnedTileCoordinates
        }
        val presentationDrawnTileKeys = presentationTileDraws.mapTo(linkedSetOf()) { prepared ->
            presentationTileKey(renderState, prepared.tile, documentBounds, scaleBucket)
        }
        val reuseFullyCoveredTileKeys = requiredVisibleInkTiles
            .filter { required ->
                required.tile.coordinate() in reusableCoveragePlan.coveredByReusableCoverageTileCoordinates &&
                    required.tile.coordinate() !in presentationOwnedTileCoordinates
            }
            .mapTo(linkedSetOf()) { required ->
                presentationTileKey(renderState, required.tile, documentBounds, scaleBucket)
            }
        val composedCoveredRequiredTiles = (presentationDrawnTileKeys + reuseFullyCoveredTileKeys)
            .intersect(requiredPresentationTileKeys.keys)
        val missingComposedTileCount = requiredPresentationTileKeys.size - composedCoveredRequiredTiles.size
        if (missingComposedTileCount > 0 && diagnostics.zoomGapRecoveryCount > 0) {
            renderState.onHistoryGapRecoveryProgress?.invoke()
        }
        if (missingComposedTileCount == 0) {
            diagnostics.visibleUncoveredTileCount = 0
            diagnostics.visibleTransparentForCorrectnessTileCount = 0
            diagnostics.visibleQualityMissTileCount = 0
        } else {
            diagnostics.visibleUncoveredTileCount = missingComposedTileCount
            diagnostics.visibleTransparentForCorrectnessTileCount = missingComposedTileCount
            diagnostics.visibleQualityMissTileCount = missingComposedTileCount
        }
        // A full reusable union made only of requested-or-better bitmaps is bitmap-quality exact,
        // even when its pieces come from a different tile grid and cannot form one snapshot.
        val reusableCoverageAtRequestedQualityTileKeys = requiredVisibleInkTiles
            .filter { it.tile.coordinate() in reusableCoveragePlan.reusableCoverageAtRequestedQualityTileCoordinates }
            .mapTo(linkedSetOf()) { required ->
                presentationTileKey(renderState, required.tile, documentBounds, scaleBucket)
            }
        diagnostics.visibleExactMissTileCount = (requiredPresentationTileKeys.size -
            (exactSnapshotsByTile.keys + reusableCoverageAtRequestedQualityTileKeys)
                .intersect(requiredPresentationTileKeys.keys).size).coerceAtLeast(0)
        historyTileExperimentLog {
            "historyTilePresentationCoverage: frame=${renderState.historyFrameId} transitionHoldActive=${presentationSelection.transitionHoldActive} transitionSourceSnapshotCount=${if (presentationSelection.transitionHoldActive) presentationSelection.snapshotsByTile.size else 0} transitionFullyCovered=${presentationSelection.transitionHoldActive && missingComposedTileCount == 0} targetRequired=${requiredPresentationTileKeys.size} targetExactCandidates=${exactSnapshotsByTile.size} replacementCommitted=${presentationSelection.replacementCommittedThisCall} oldPresentationRetired=${presentationSelection.oldPresentationRetired} required=${requiredPresentationTileKeys.size} currentRequired=${presentationSelection.currentCoverageComplete} committed=${presentationSelection.snapshotsByTile.size} presentationDrawn=${presentationTileDraws.size} reuseFullyCovered=${reuseFullyCoveredTileKeys.size} composedCovered=${composedCoveredRequiredTiles.size} exactCandidates=${exactSnapshotsByTile.size} currentCoverageComplete=${presentationSelection.currentCoverageComplete} pendingExactComplete=${presentationSelection.pendingExactComplete} generation=${presentationSelection.generation} mode=${presentationSelection.mode}"
        }
        presentationTileDraws.forEach { preparedTileDraw ->
            if (!preparedTileDraw.obtained.currentForRequestedKey) {
                diagnostics.nonExactTileCount += 1
                diagnostics.visibleFallbackTileCount += 1
                if (!displayQualityPolicy.meetsRequestedBitmapQuality(
                        candidateScaleBucket = preparedTileDraw.obtained.snapshot.scaleBucket,
                        requestedScaleBucket = scaleBucket,
                    )
                ) {
                    diagnostics.visibleExactMissTileCount += 1
                }
            }
            recordVisibleEffectiveDensity(
                diagnostics,
                preparedTileDraw.obtained.snapshot.scaleBucket,
                renderState.viewportTransform.safeScale,
            )
            drawPreparedTile(
                canvas = canvas,
                state = state,
                preparedTileDraw = preparedTileDraw,
                visibleBounds = visibleBounds,
                staleTiles = staleTiles,
                renderedVisibleTileCountByStrokeId = renderedVisibleTileCountByStrokeId,
                frameFingerprintSamples = frameFingerprintSamples,
            )
        }
        if (presentationSelection.oldPresentationRetired) {
            // Commit and retirement are one state transition. Trim only after the replacement has
            // drawn, so cache pressure cannot remove the composition needed by a handoff frame.
            synchronized(cache) {
                recordCacheTrimResult(
                    cache.trimToSize(cache.maxSize(), reason = "presentationReplacementCommitted"),
                    reason = "presentationReplacementCommitted",
                )
            }
        }
        if (diagnostics.zoomGapRecoveryAttemptedCount > 0) {
            // A recovery that did not become part of the committed presentation is disposable.
            // Trim it after this frame, while still allowing the first over-budget recovery to be
            // drawn and allowing committed recovery snapshots to remain protected.
            val trackedBeforeTrim = zoomGapRecoveryKeys.size
            synchronized(cache) {
                recordCacheTrimResult(
                    cache.trimToSize(cache.maxSize(), reason = "zoomGapRecoveryLifecycle"),
                    reason = "zoomGapRecoveryLifecycle",
                )
            }
            diagnostics.zoomGapRecoveryCacheCleanedCount +=
                (trackedBeforeTrim - zoomGapRecoveryKeys.size).coerceAtLeast(0)
        }
        if (presentationSelection.replacementCommittedThisCall && presentationSelection.pendingExactComplete) {
            diagnostics.zoomGapRecoveryCacheCleanedCount += cleanupExpiredZoomGapRecoverySnapshots(
                reason = "settledExactReplacement",
            )
        }
        diagnostics.zoomGapRecoveryCacheCleanedCount += (
            trackedZoomGapKeysAtPassStart - zoomGapRecoveryKeys.size - diagnostics.zoomGapRecoveryCacheCleanedCount
            ).coerceAtLeast(0)
        logViewportTileAnomalies(
            canvas = canvas,
            state = renderState,
            visibleTiles = visibleTiles,
            skippedTiles = skippedTiles,
            staleTiles = staleTiles,
            useCachedTilesOnly = useCachedTilesOnly,
            scaleBucket = scaleBucket,
        )
        val (protectedVisibleTileCount, protectedVisibleBytesKb) = protectedVisibleCacheStats()
        val cacheOverBudgetKb = (cache.size() - cache.maxSize()).coerceAtLeast(0)
        if (renderState.viewportInteraction == HistoryViewportInteraction.Zoom ||
            renderState.cacheOnlyComposition
        ) {
            refreshActiveZoomOutCoverageReadiness(
                state = renderState,
                visibleDocumentRect = clippedVisibleDocumentRect,
                documentBounds = documentBounds,
                currentScaleBucket = scaleBucket,
                stableScaleBucket = stableScaleBucket,
            )
        } else {
            updateZoomOutCoverageReadinessForPreload(
                state = renderState,
                visibleDocumentRect = clippedVisibleDocumentRect,
                documentBounds = documentBounds,
                currentScaleBucket = scaleBucket,
                stableScaleBucket = stableScaleBucket,
            )
        }
        val zoomOutReadiness = currentZoomOutCoverageReadiness
        val (protectedZoomOutCoreTileCount, protectedZoomOutCoreBytesKb) = protectedZoomOutCoreCacheStats()
        state.onHistoryTileFrameDiagnostics?.invoke(
            HistoryTileFrameDiagnostics(
                frameId = state.historyFrameId,
                visibleTileCount = visibleTiles.size,
                visibleTileRange = visibleTiles.tileRangeSummary(),
                renderedCurrentCount = diagnostics.renderedCurrentCount,
                exactHitCount = diagnostics.exactHitCount,
                cacheMissSkipCount = diagnostics.cacheMissSkipCount,
                staleResultCount = diagnostics.staleResultCount,
                fallback075Count = diagnostics.fallback075Count,
                fallback05Count = diagnostics.fallback05Count,
                nonExactTileCount = diagnostics.nonExactTileCount,
                visibleInkTileCount = diagnostics.visibleInkTileCount,
                visibleEmptyTileCount = diagnostics.visibleEmptyTileCount,
                visibleUncoveredTileCount = diagnostics.visibleUncoveredTileCount,
                visibleFallbackTileCount = diagnostics.visibleFallbackTileCount,
                visibleExactMissTileCount = diagnostics.visibleExactMissTileCount,
                visibleBelowDensityTileCount = diagnostics.visibleBelowDensityTileCount,
                visibleStaleRejectedTileCount = diagnostics.visibleStaleRejectedTileCount,
                visibleTransparentForCorrectnessTileCount = diagnostics.visibleTransparentForCorrectnessTileCount,
                visibleQualityMissTileCount = diagnostics.visibleQualityMissTileCount,
                minimumVisibleEffectiveDensity = diagnostics.minimumVisibleEffectiveDensity,
                qualityFloor = HistoryTileQualityContract.MIN_VISIBLE_EFFECTIVE_DENSITY,
                belowVisibleDensityFloorCount = diagnostics.belowVisibleDensityFloorCount,
                appendSafeCompositeTileCount = diagnostics.appendSafeCompositeTileCount,
                protectedVisibleTileCount = protectedVisibleTileCount,
                protectedVisibleBytesKb = protectedVisibleBytesKb,
                cacheOverBudgetKb = cacheOverBudgetKb,
                cacheTrimBlockedByProtection = lastCacheTrimResult.blockedByProtectedEntries && cacheOverBudgetKb > 0,
                nonVisiblePrefetchSuppressedByOverflow = nonVisiblePrefetchSuppressedByOverflow,
                zoomPatchBudgetUsed = 0,
                newTileRendersSuppressed = suppressNewTileRenders,
                 coverageCriticalPanRenderCount = diagnostics.coverageCriticalPanRenderCount,
                 rasterDeferredByEstimatedCostCount = diagnostics.rasterDeferredByEstimatedCostCount,
                 zoomDirection = diagnostics.zoomDirection,
                 zoomGapCandidateCount = diagnostics.zoomGapCandidateCount,
                 reusableCoverageCount = diagnostics.reusableCoverageCount,
                 fallbackCoverageCount = diagnostics.fallbackCoverageCount,
                 noDisplayCandidateCount = diagnostics.noDisplayCandidateCount,
                 zoomGapRecoveryCount = diagnostics.zoomGapRecoveryCount,
                 zoomGapRecoveryAttemptedCount = diagnostics.zoomGapRecoveryAttemptedCount,
                 zoomGapRecoverySkippedReason = diagnostics.zoomGapRecoverySkippedReason,
                 zoomGapRecoveryRenderedCount = diagnostics.zoomGapRecoveryRenderedCount,
                 zoomGapRecoveryScaleBucket = diagnostics.zoomGapRecoveryScaleBucket,
                 zoomGapRecoveryCacheRejectedCount = diagnostics.zoomGapRecoveryCacheRejectedCount,
                 zoomGapRecoveryCacheCleanedCount = diagnostics.zoomGapRecoveryCacheCleanedCount,
                 prefetchAdmissionRejectedCount = prefetchAdmissionRejectedCount,
                prefetchRasterWithoutNetProgressCount = prefetchRasterWithoutNetProgressCount,
                presentationMode = presentationSelection.mode.name,
                presentationGeneration = presentationSelection.generation,
                presentationBarrierActive = presentationSelection.barrierActive,
                currentCoverageComplete = presentationSelection.currentCoverageComplete,
                pendingExactComplete = presentationSelection.pendingExactComplete,
                transitionHoldActive = presentationSelection.transitionHoldActive,
                transitionSourceSnapshotCount = if (presentationSelection.transitionHoldActive) {
                    presentationSelection.snapshotsByTile.size
                } else {
                    0
                },
                transitionFullyCovered = presentationSelection.transitionHoldActive && missingComposedTileCount == 0,
                targetRequiredTileCount = requiredPresentationTileKeys.size,
                targetExactCandidateCount = exactSnapshotsByTile.size,
                replacementCommitted = presentationSelection.replacementCommittedThisCall,
                oldPresentationRetired = presentationSelection.oldPresentationRetired,
                minimumReachableViewportScale = renderState.minimumReachableViewportScale,
                minimumLiveScaleRatio = zoomOutReadiness?.minimumLiveScaleRatio,
                minimumOverviewReady = zoomOutReadiness?.minimumOverviewReady == true,
                continuousGuaranteedMinimumLiveScaleRatio =
                    zoomOutReadiness?.continuousGuaranteedMinimumLiveScaleRatio ?: 1f,
                zoomOutCoverageLevels = zoomOutReadiness?.levels.orEmpty().map { level ->
                    "${level.levelIndex}:${level.readyCount}/${level.requiredCount}@${level.lowerLiveScaleRatio}"
                },
                activeZoomOutCoverageGeneration = activeZoomOutCoveragePlan?.generationKey?.toString(),
                buildingZoomOutCoverageGeneration = buildingZoomOutCoveragePlan?.generationKey?.toString(),
                protectedZoomOutCoreTileCount = protectedZoomOutCoreTileCount,
                protectedZoomOutCoreBytesKb = protectedZoomOutCoreBytesKb,
                zoomOutCoverageBlockedByCacheAdmission = zoomOutReadiness?.blockedByCacheAdmission == true,
                zoomOutCoverageSuppressedByEnvironment = zoomOutReadiness?.suppressedByEnvironment == true,
                visiblePageIds = visibleTiles.mapTo(linkedSetOf()) { it.pageId },
                skippedTileCount = skippedTiles.size,
                staleTileCount = staleTiles.size,
                interacting = state.isInteracting,
                scaleUnsettled = state.viewportScaleUnsettled,
                zoomOut = state.pdfZoomingOutActive,
                viewportRect = RectF(state.viewportRect),
            )
        )
        logHistoryTileFrameSummary(
            state = renderState,
            visibleTiles = visibleTiles,
            skippedTiles = skippedTiles,
            staleTiles = staleTiles,
            diagnostics = diagnostics,
            protectedVisibleTileCount = protectedVisibleTileCount,
            protectedVisibleBytesKb = protectedVisibleBytesKb,
            cacheOverBudgetKb = cacheOverBudgetKb,
        )
        nonVisiblePrefetchSuppressedByOverflow = false
        frameFingerprintSamples?.let { samples ->
            historyTileExperimentLog {
                buildFrameFingerprintSummary(
                    frameId = renderState.historyFrameId,
                    visibleTileCount = visibleTiles.size,
                    samples = samples,
                )
            }
        }
        val fullyRenderedStrokeIds = renderedVisibleTileCountByStrokeId
            .filter { (strokeId, renderedTileCount) -> renderedTileCount >= (requiredVisibleTileCountByStrokeId[strokeId] ?: Int.MAX_VALUE) }
            .keys
        if (fullyRenderedStrokeIds.isNotEmpty()) {
            logHistoryTile(
                "frame=${renderState.historyFrameId} historyRenderedIds: currentOnly count=${fullyRenderedStrokeIds.size} requiredStrokeCount=${requiredVisibleTileCountByStrokeId.size} visibleTileCount=${visibleTiles.size} revision=${renderState.contentRevision}"
            )
            state.confirmRenderedStrokes(fullyRenderedStrokeIds)
        }
        } finally {
            endRenderPassBitmapProtection()
        }
    }

    private fun drawHistoryTileVisualOverlay(
        canvas: Canvas,
        tile: HistoryRenderTile,
        destinationRect: RectF,
        classification: String,
        fullyVisible: Boolean,
    ) {
        if (destinationRect.width() <= 0f || destinationRect.height() <= 0f) {
            return
        }
        val color = historyTileDebugColor(tile.tileX, tile.tileY)
        tileOverlayStrokePaint.color = color
        canvas.drawRect(destinationRect, tileOverlayStrokePaint)

        val cornerSize = minOf(destinationRect.width(), destinationRect.height(), 24f)
        if (cornerSize > 2f) {
            tileOverlayFillPaint.color = color
            canvas.drawRect(
                destinationRect.left,
                destinationRect.top,
                destinationRect.left + cornerSize,
                destinationRect.top + cornerSize,
                tileOverlayFillPaint,
            )
            canvas.drawRect(
                destinationRect.right - cornerSize,
                destinationRect.bottom - cornerSize,
                destinationRect.right,
                destinationRect.bottom,
                tileOverlayFillPaint,
            )
        }

        val label = buildString {
            append(tile.tileX)
            append(',')
            append(tile.tileY)
            append(' ')
            append(if (fullyVisible) 'F' else 'P')
            append(' ')
            append(classification.take(1))
        }
        val textSize = minOf(24f, destinationRect.height() * 0.16f, destinationRect.width() * 0.12f).coerceAtLeast(12f)
        tileOverlayTextPaint.textSize = textSize
        val textWidth = tileOverlayTextPaint.measureText(label)
        val textHeight = tileOverlayTextPaint.fontSpacing
        val bgWidth = minOf(destinationRect.width(), textWidth + 12f)
        val bgHeight = minOf(destinationRect.height(), textHeight + 8f)
        if (bgWidth > 8f && bgHeight > 8f) {
            val bgLeft = destinationRect.left
            val bgTop = destinationRect.top
            canvas.drawRect(
                bgLeft,
                bgTop,
                bgLeft + bgWidth,
                bgTop + bgHeight,
                tileOverlayTextBackgroundPaint,
            )
            val baseline = bgTop + 4f - tileOverlayTextPaint.fontMetrics.ascent
            canvas.drawText(label, bgLeft + 6f, baseline, tileOverlayTextPaint)
        }
    }

    private fun historyTileDebugColor(tileX: Int, tileY: Int): Int {
        val hue = ((tileX * 37) + (tileY * 67)).mod(360)
        return Color.HSVToColor(220, floatArrayOf(hue.toFloat(), 0.85f, 1f))
    }

    private fun drawHistoryTileBitmapWatermark(
        canvas: Canvas,
        coreSourceRect: Rect,
        tile: HistoryRenderTile,
        contentRevision: Long,
        pathTag: String,
    ) {
        if (coreSourceRect.isEmpty) {
            return
        }
        val left = coreSourceRect.left.toFloat()
        val top = coreSourceRect.top.toFloat()
        val right = coreSourceRect.right.toFloat()
        val bottom = coreSourceRect.bottom.toFloat()
        val width = right - left
        val height = bottom - top
        if (width <= 0f || height <= 0f) {
            return
        }
        val cornerSize = minOf(18f, width / 4f, height / 4f).coerceAtLeast(6f)
        val color = historyTileDebugColor(tile.tileX, tile.tileY)
        tileOverlayFillPaint.color = color

        canvas.drawRect(left, top, left + cornerSize, top + cornerSize, tileOverlayFillPaint)
        canvas.drawRect(right - cornerSize, top, right, top + cornerSize, tileOverlayFillPaint)
        canvas.drawRect(left, bottom - cornerSize, left + cornerSize, bottom, tileOverlayFillPaint)
        canvas.drawRect(right - cornerSize, bottom - cornerSize, right, bottom, tileOverlayFillPaint)

        val primaryLabel = "${tile.tileX},${tile.tileY}"
        val secondaryLabel = "$pathTag${contentRevision % 1000}"
        val textSize = minOf(16f, width * 0.14f, height * 0.14f).coerceAtLeast(10f)
        tileOverlayTextPaint.textSize = textSize
        drawTileBitmapWatermarkLabel(canvas, primaryLabel, left, top, width)
        drawTileBitmapWatermarkLabel(
            canvas = canvas,
            text = secondaryLabel,
            left = left,
            top = bottom - (tileOverlayTextPaint.fontSpacing + 6f),
            maxWidth = width,
        )
    }

    private fun drawTileBitmapWatermarkLabel(
        canvas: Canvas,
        text: String,
        left: Float,
        top: Float,
        maxWidth: Float,
    ) {
        val textWidth = tileOverlayTextPaint.measureText(text)
        val bgWidth = minOf(maxWidth, textWidth + 8f)
        val bgHeight = tileOverlayTextPaint.fontSpacing + 4f
        if (bgWidth <= 4f || bgHeight <= 4f) {
            return
        }
        canvas.drawRect(left, top, left + bgWidth, top + bgHeight, tileOverlayTextBackgroundPaint)
        val baseline = top + 2f - tileOverlayTextPaint.fontMetrics.ascent
        canvas.drawText(text, left + 4f, baseline, tileOverlayTextPaint)
    }

    private fun drawVisiblePageBackgrounds(
        canvas: Canvas,
        state: InkHistoryRenderState,
        visibleDocumentRect: RectF,
    ) {
        val pageLayout = state.pageLayout
        if (pageLayout != null) {
            pageLayout.visiblePageSpecs(visibleDocumentRect).forEach { pageSpec ->
                val pageRect = pageLayout.pageRect(pageSpec)
                renderPageLocal(canvas, state, pageRect, visibleDocumentRect) { pageRectLocal, visibleRectLocal ->
                    state.pageBackgroundRenderer.renderPage(
                        canvas = canvas,
                        pageIndex = pageSpec.index,
                        pageRect = pageRectLocal,
                        viewportRect = visibleRectLocal,
                        state = state,
                    )
                }
            }
            return
        }

        val documentBounds = state.resolveHistoryDocumentBounds() ?: return
        renderPageLocal(canvas, state, documentBounds, visibleDocumentRect) { pageRectLocal, visibleRectLocal ->
            state.pageBackgroundRenderer.renderPage(
                canvas = canvas,
                pageIndex = 0,
                pageRect = pageRectLocal,
                viewportRect = visibleRectLocal,
                state = state,
            )
        }
    }

    private inline fun renderPageLocal(
        canvas: Canvas,
        state: InkHistoryRenderState,
        pageRectDocument: RectF,
        visibleDocumentRect: RectF,
        block: (pageRectLocal: RectF, visibleRectLocal: RectF) -> Unit,
    ) {
        val visibleRectDocument = RectF(pageRectDocument)
        if (!visibleRectDocument.intersect(visibleDocumentRect)) {
            return
        }
        val pageRectLocal = RectF(0f, 0f, pageRectDocument.width(), pageRectDocument.height())
        val visibleRectLocal = RectF(
            visibleRectDocument.left - pageRectDocument.left,
            visibleRectDocument.top - pageRectDocument.top,
            visibleRectDocument.right - pageRectDocument.left,
            visibleRectDocument.bottom - pageRectDocument.top,
        )
        val saveCount = canvas.save()
        try {
            canvas.concat(
                state.viewportTransform.documentToScreenMatrix(
                    documentOriginX = pageRectDocument.left.toDouble(),
                    documentOriginY = pageRectDocument.top.toDouble(),
                )
            )
            block(pageRectLocal, visibleRectLocal)
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    private fun InkHistoryRenderState.hasPdfBackground(): Boolean {
        return pageLayout?.hasPdfContent ?: pageContents.any { it.type == PageContentType.PDF }
    }

    private fun intersects(left: RectF, right: RectF): Boolean {
        return left.left < right.right && left.right > right.left && left.top < right.bottom && left.bottom > right.top
    }

    private fun updateVisibleHighProtectionSets(
        state: InkHistoryRenderState,
        visibleTiles: List<HistoryRenderTile>,
        documentBounds: RectF,
        scaleBucket: Float,
        allowDemote: Boolean = true,
        gestureProtectionSet: VisibleHighProtectionSet? = null,
    ) {
        val protectionSet = buildVisibleHighProtectionSet(
            state = state,
            visibleTiles = visibleTiles,
            documentBounds = documentBounds,
            scaleBucket = scaleBucket,
        )
        synchronized(cache) {
            activeProtectionContentRevision = state.contentRevision
            activeProtectionReuseContextKey = protectionSet?.reuseContextKey
            activeProtectionInvalidation = state.historyTileInvalidation
            currentScaleCoverageProtectionSet = buildCurrentScaleCoverageProtectionSet(
                state = state,
                visibleTiles = visibleTiles,
                documentBounds = documentBounds,
                scaleBucket = scaleBucket,
            )
            val priorCurrentSet = currentVisibleProtectionSet
            currentVisibleProtectionSet = protectionSet
            previousVisibleProtectionSet = if (allowDemote) {
                null
            } else {
                mergeVisibleProtectionSets(
                    listOfNotNull(
                        gestureProtectionSet?.takeIf { it != protectionSet },
                        priorCurrentSet?.takeIf { it != protectionSet },
                    )
                )
            }
            if (allowDemote) {
                val demotedCount = cache.demoteStaleVisibleHigh { key, entry ->
                    isVisibleHighEntryProtected(key, entry)
                }
                if (demotedCount > 0) {
                    historyTileExperimentLog {
                        "historyTileCacheTierDemote: from=${HistoryPrefetchTier.VisibleExact.label} to=${HistoryPrefetchTier.CurrentPageHigh.label} count=$demotedCount cacheByTier=${cacheTierSummary()} cacheBytesByTier=${cacheTierBytesSummary()}"
                    }
                }
            } else {
                historyTileExperimentLog {
                    "historyTileCacheTierDemoteSkipped: reason=qualityProtection interacting=${state.isInteracting} zoomOut=${state.pdfZoomingOutActive} scaleUnsettled=${state.viewportScaleUnsettled} currentProtection=$currentVisibleProtectionSet previousProtection=$previousVisibleProtectionSet"
                }
            }
            recordCacheTrimResult(
                cache.trimToSize(cache.maxSize(), reason = "visibleProtectionChanged"),
                reason = "visibleProtectionChanged",
            )
        }
    }

    private fun buildVisibleHighProtectionSet(
        state: InkHistoryRenderState,
        visibleTiles: List<HistoryRenderTile>,
        documentBounds: RectF,
        scaleBucket: Float,
    ): VisibleHighProtectionSet? {
        if (visibleTiles.isEmpty()) {
            return null
        }
        val firstTile = visibleTiles.first()
        val firstRenderDocumentRect = paddedRenderDocumentRect(firstTile.documentRect, tileBounds(state, firstTile, documentBounds), scaleBucket)
        val firstKey = buildTileKey(
            state = state,
            renderDocumentRect = firstRenderDocumentRect,
            scaleBucket = scaleBucket,
            tileX = firstTile.tileX,
            tileY = firstTile.tileY,
            pageId = firstTile.pageId,
        )
        val fencesByPage = visibleTiles.groupBy(HistoryRenderTile::pageId).mapValues { (pageId, pageTiles) ->
            listOf(
                VisibleHighFence(
                    pageId = pageId,
                    scaleBucketBits = scaleBucket.toBits(),
                    minTileX = pageTiles.minOf { it.tileX },
                    maxTileX = pageTiles.maxOf { it.tileX },
                    minTileY = pageTiles.minOf { it.tileY },
                    maxTileY = pageTiles.maxOf { it.tileY },
                )
            )
        }
        return VisibleHighProtectionSet(
            reuseContextKey = firstKey.fallbackKey.reuseContextKey,
            contentRevision = state.contentRevision,
            fencesByPage = fencesByPage,
        )
    }

    /**
     * Coverage is retained for the currently visible pages at the active scale. It deliberately
     * excludes adjacent pages: those candidates are useful speculation, not correctness debt.
     */
    private fun buildCurrentScaleCoverageProtectionSet(
        state: InkHistoryRenderState,
        visibleTiles: List<HistoryRenderTile>,
        documentBounds: RectF,
        scaleBucket: Float,
    ): VisibleHighProtectionSet? {
        val visiblePageIds = visibleTiles.mapTo(linkedSetOf()) { it.pageId }
        if (visiblePageIds.isEmpty()) return null
        val pageTiles = visiblePageIds.flatMap { pageId ->
            val pageRect = currentPageDocumentRect(state, pageId, documentBounds) ?: return@flatMap emptyList()
            planTiles(
                state = state,
                visibleDocumentRect = pageRect,
                documentBounds = documentBounds,
                viewportTransform = state.viewportTransform,
                scaleBucket = scaleBucket,
                tileSizePx = tileSizePx,
                snapToPixels = false,
            )
        }
        return buildVisibleHighProtectionSet(state, pageTiles, documentBounds, scaleBucket)
    }

    private fun mergeVisibleProtectionSets(
        protectionSets: List<VisibleHighProtectionSet>,
    ): VisibleHighProtectionSet? {
        val first = protectionSets.firstOrNull() ?: return null
        val compatibleSets = protectionSets.filter { protectionSet ->
            protectionSet.reuseContextKey == first.reuseContextKey &&
                protectionSet.contentRevision == first.contentRevision
        }
        return VisibleHighProtectionSet(
            reuseContextKey = first.reuseContextKey,
            contentRevision = first.contentRevision,
            fencesByPage = compatibleSets
                .flatMap { it.fencesByPage.entries }
                .groupBy({ it.key }, { it.value })
                .mapValues { (_, fenceLists) -> fenceLists.flatten().distinct() },
        )
    }

    private fun planTiles(
        state: InkHistoryRenderState,
        visibleDocumentRect: RectF,
        documentBounds: RectF,
        viewportTransform: CanvasViewportTransform,
        scaleBucket: Float,
        tileSizePx: Int,
        snapToPixels: Boolean,
    ): List<HistoryRenderTile> {
        val pageLayout = state.pageLayout
        if (pageLayout == null) {
            return HistoryTileGeometry.planVisibleTiles(
                visibleDocumentRect, documentBounds, viewportTransform, scaleBucket, tileSizePx, snapToPixels,
            )
        }
        return pageLayout.visiblePageSpecs(visibleDocumentRect).flatMap { pageSpec ->
            HistoryTileGeometry.planVisiblePageTiles(
                pageId = pageSpec.pageId,
                pageDocumentRect = pageLayout.pageRect(pageSpec),
                visibleDocumentRect = visibleDocumentRect,
                viewportTransform = viewportTransform,
                scaleBucket = scaleBucket,
                tileSizePx = tileSizePx,
                snapToPixels = snapToPixels,
            )
        }
    }

    private fun canStartSynchronousTileRender(
        passStartNanos: Long,
        timeBudgetNanos: Long,
        renderedTileCount: Int,
        interaction: HistoryViewportInteraction,
    ): Boolean {
        if (timeBudgetNanos <= 0L) return false
        val elapsedNanos = nanoTime() - passStartNanos
        val remainingNanos = timeBudgetNanos - elapsedNanos
        if (remainingNanos <= 0L) return false
        val expectedNanos = averageTileRenderDurationNanos
        if (renderedTileCount == 0 && interaction == HistoryViewportInteraction.Settled) {
            return true
        }
        return expectedNanos <= 0L || expectedNanos <= remainingNanos
    }

    private fun recordTileRenderDuration(durationNanos: Long) {
        if (durationNanos <= 0L) return
        averageTileRenderDurationNanos = if (averageTileRenderDurationNanos <= 0L) {
            durationNanos
        } else {
            ((averageTileRenderDurationNanos * 3L) + durationNanos) / 4L
        }
    }

    override fun prefetch(state: InkHistoryRenderState) {
        if (state.drawingData?.strokes?.isEmpty() == true) {
            cancelPrefetch("empty-strokes")
            return
        }
        if (state.viewportInteraction != HistoryViewportInteraction.Settled ||
            state.isInteracting || state.isFastScrolling || state.pdfZoomingOutActive ||
            state.viewportScaleUnsettled || state.deferCacheMisses
        ) {
            cancelPrefetch("unstable")
            return
        }
        val visibleDocumentRect = state.viewportRect ?: run {
            cancelPrefetch("missing-viewport")
            return
        }
        val documentBounds = state.resolveHistoryDocumentBounds() ?: run {
            cancelPrefetch("missing-document-bounds")
            return
        }

        val clippedVisibleDocumentRect = RectF(visibleDocumentRect)
        if (!clippedVisibleDocumentRect.intersect(documentBounds)) {
            cancelPrefetch("viewport-outside-document")
            return
        }

        val prefetchState = if (state.hasPdfBackground()) {
            state.copy(
                renderPageBackgrounds = false,
            )
        } else {
            state
        }
        val allowedPriorities = HistoryPrefetchExecutionPolicy.allowedPriorities(prefetchState.prefetchEnvironment)
        cacheValueInteractionHint = prefetchState.prefetchInteractionHint
        val scaleBucket = bucketScale(prefetchState.historyRenderScaleBucket ?: prefetchState.renderScaleBucket ?: prefetchState.viewportTransform.safeScale)
        val stableScaleBucket = bucketScale(prefetchState.renderScaleBucket ?: prefetchState.viewportTransform.safeScale)
        val stableViewportScale = prefetchState.stableRenderScale
            .takeIf { it.isFinite() && it > 0f }
            ?: prefetchState.viewportTransform.safeScale
        val minimumReachableScale = prefetchState.minimumReachableViewportScale
            .takeIf { it.isFinite() && it > 0f }
            ?: stableScaleBucket
        val visibleTiles = planTiles(prefetchState,
            visibleDocumentRect = clippedVisibleDocumentRect,
            documentBounds = documentBounds,
            viewportTransform = prefetchState.viewportTransform,
            scaleBucket = scaleBucket,
            tileSizePx = tileSizePx,
            snapToPixels = false,
        )
        updateVisibleHighProtectionSets(
            state = prefetchState,
            visibleTiles = visibleTiles,
            documentBounds = documentBounds,
            scaleBucket = scaleBucket,
        )
        val currentPageId = selectPrefetchCurrentPage(prefetchState, clippedVisibleDocumentRect, documentBounds)
        val sessionKey = HistoryPrefetchSessionKey(
            // A prefetch session is anchored to settled coverage geometry, not every live frame.
            viewportGeneration = prefetchState.historyCoverageAnchorGeneration,
            sceneGeneration = prefetchState.sceneGeneration,
            contentRevision = prefetchState.contentRevision,
            settledScaleBucketBits = stableViewportScale.toBits(),
            minimumReachableScaleBits = minimumReachableScale.toBits(),
            currentPageId = currentPageId,
        )
        val staleSessionKeys = prefetchSessionsByKey.keys.filter { existingKey ->
            existingKey.viewportGeneration != sessionKey.viewportGeneration ||
                existingKey.sceneGeneration != sessionKey.sceneGeneration ||
                existingKey.contentRevision != sessionKey.contentRevision ||
                existingKey.settledScaleBucketBits != sessionKey.settledScaleBucketBits ||
                existingKey.minimumReachableScaleBits != sessionKey.minimumReachableScaleBits ||
                existingKey.currentPageId != sessionKey.currentPageId
        }
        staleSessionKeys.forEach(prefetchSessionsByKey::remove)
        if (prefetchSession?.key in staleSessionKeys) prefetchSession = null
        val existingSession = prefetchSessionsByKey[sessionKey]
        if (existingSession?.stopped == true) {
            prefetchSession = existingSession
            pendingPrefetchWork = false
            return
        }
        val session = existingSession ?: buildPrefetchSession(
                state = prefetchState,
                key = sessionKey,
                visibleDocumentRect = clippedVisibleDocumentRect,
                documentBounds = documentBounds,
                visibleTiles = visibleTiles,
                scaleBucket = scaleBucket,
                stableScaleBucket = stableScaleBucket,
                stableViewportScale = stableViewportScale,
                currentPageId = currentPageId,
            ).also { newSession ->
                prefetchSessionsByKey[sessionKey] = newSession
                while (prefetchSessionsByKey.size > 4) {
                    prefetchSessionsByKey.remove(prefetchSessionsByKey.keys.first())
                }
            }
        prefetchSession = session
        beginPresentationPass(
            phase = "prefetch",
            frameId = state.historyFrameId,
            advancesRetireAging = false,
        )
        lastPrefetchPriority = null
        val result = runPrefetchSessionSlice(
            state = prefetchState,
            documentBounds = documentBounds,
            session = session,
            allowedPriorities = allowedPriorities,
        )
        lastPrefetchSliceResult = result
        session.stopIfNoRemainingWork()
        pendingPrefetchWork = session.hasPendingWork(allowedPriorities)
        val coverageCoreActivated = updateZoomOutCoverageReadinessForPreload(
            state = prefetchState,
            visibleDocumentRect = clippedVisibleDocumentRect,
            documentBounds = documentBounds,
            currentScaleBucket = scaleBucket,
            stableScaleBucket = stableScaleBucket,
        )
        if (coverageCoreActivated) prefetchState.onHistoryCoverageCoreActivated?.invoke()
        val noProgressCount = lastPrefetchPriority
            ?.let(session::consecutiveNoProgressBatchCount)
            ?: 0
        historyTileExperimentLog {
            "historyTilePrefetchSession: frame=${prefetchState.historyFrameId} key=$sessionKey priority=$lastPrefetchPriority environment=${prefetchState.prefetchEnvironment} allowedPriorities=$allowedPriorities cursorVisited=${session.visitedCount()} selected=${result.selectedCount} rendered=${result.renderedCount} coverageAdded=${result.exactCoverageAdded} sameOrHigherEvicted=${result.sameOrHigherTierEvictedCount} netProgress=${result.netProgress} noProgress=$noProgressCount admissionRejected=$prefetchAdmissionRejectedCount rasterWithoutNetProgress=$prefetchRasterWithoutNetProgressCount missing=${result.missingBefore}->${result.missingAfter} timeExpired=${result.timeExpired} cacheBlocked=${result.blockedByCacheProtection} pending=$pendingPrefetchWork stopped=${session.stopped} stopReason=${session.stopReason} totalRendered=${session.totalRenderedTileCount} cacheSizeKb=${cache.size()}/${cache.maxSize()}"
        }
    }

    private fun buildPrefetchSession(
        state: InkHistoryRenderState,
        key: HistoryPrefetchSessionKey,
        visibleDocumentRect: RectF,
        documentBounds: RectF,
        visibleTiles: List<HistoryRenderTile>,
        scaleBucket: Float,
        stableScaleBucket: Float,
        stableViewportScale: Float,
        currentPageId: Long?,
    ): HistoryTilePrefetchSession<HistoryPrefetchWorkItem> {
        val viewport = visibleDocumentRect.toPrefetchRect()
        val bounds = documentBounds.toPrefetchRect()
        val visibleIds = visibleTiles.mapTo(hashSetOf()) {
            HistoryPrefetchTileId(it.pageId, scaleBucket.toBits(), it.tileX, it.tileY)
        }
        val visibleMissing = rankViewportCatchUpPriorityTiles(
            visibleTiles = visibleTiles
                .filter { shouldPrefetchHistoryTile(state, it) }
                .filterNot { hasExactCurrentTileSnapshot(state, it, documentBounds, scaleBucket) },
            bounds = RectF(
                0f,
                0f,
                visibleDocumentRect.width() * state.viewportTransform.safeScale,
                visibleDocumentRect.height() * state.viewportTransform.safeScale,
            ),
        ).take(MAX_VISIBLE_HIGH_PREFETCH_TARGET_TILES).map {
            HistoryPrefetchWorkItem(it, scaleBucket, HistoryPrefetchPriority.VisibleExact, HistoryPrefetchTier.VisibleExact)
        }
        val coverageItems = buildCurrentScaleCoverageItems(
            state = state,
            visibleDocumentRect = visibleDocumentRect,
            documentBounds = documentBounds,
            visibleTiles = visibleTiles,
            scaleBucket = scaleBucket,
            currentPageId = currentPageId,
        )
        val zoomOutCoveragePlan = buildZoomOutCoveragePlan(
            state = state,
            sessionKey = key,
            visibleDocumentRect = visibleDocumentRect,
            documentBounds = documentBounds,
            stableScaleBucket = stableScaleBucket,
            stableViewportScale = stableViewportScale,
        )
        val installedZoomOutCoveragePlan = installZoomOutCoveragePlan(zoomOutCoveragePlan)
        val zoomOutCoverageItems = installedZoomOutCoveragePlan.requiredTilesByPriority.values
            .asSequence()
            .flatten()
            .filterNot { item ->
                if (item.priority == HistoryPrefetchPriority.ZoomOutNearCoverage ||
                    item.priority == HistoryPrefetchPriority.ZoomOutMinimumOverview ||
                    item.priority == HistoryPrefetchPriority.ZoomOutProgressiveCoverage
                ) {
                    hasReadyZoomOutCoverageSnapshot(
                        state = state,
                        item = item,
                        documentBounds = documentBounds,
                    )
                } else {
                    hasExactCurrentTileSnapshot(
                        state = state,
                        tile = item.tile,
                        documentBounds = documentBounds,
                        scaleBucket = item.scaleBucket,
                    )
                }
            }
            .distinctBy(HistoryPrefetchWorkItem::id)
            .toList()
        val directionalRect = HistoryTilePrefetchPlanner.directionalPrefetchRect(viewport, bounds, state.viewportMotion).toRectF()
        val directionalTiles = planTiles(
            state = state,
            visibleDocumentRect = directionalRect,
            documentBounds = documentBounds,
            viewportTransform = state.viewportTransform,
            scaleBucket = scaleBucket,
            tileSizePx = tileSizePx,
            snapToPixels = false,
        )
        val directionalCandidates = directionalTiles.map { tile ->
            val item = HistoryPrefetchWorkItem(tile, scaleBucket, HistoryPrefetchPriority.DirectionalHigh, HistoryPrefetchTier.DirectionalHigh)
            HistoryPrefetchCandidate(
                value = item,
                id = item.id,
                centerX = tile.documentRect.centerX(),
                centerY = tile.documentRect.centerY(),
                hasInk = shouldPrefetchHistoryTile(state, tile) && item.id !in visibleIds,
                exactCurrent = hasExactCurrentTileSnapshot(state, tile, documentBounds, scaleBucket),
            )
        }
        val directional = HistoryTilePrefetchPlanner.filterAndRankDirectional(
            candidates = directionalCandidates,
            viewport = viewport,
            motion = state.viewportMotion,
            targetLimit = MAX_DIRECTIONAL_PREFETCH_TARGET_TILES,
        ).map { it.value }

        val zoomSafetyRect = HistoryPrefetchRect(
            left = (viewport.left - viewport.width * ZOOM_SAFETY_VISIBLE_OVERSCAN_MULTIPLIER).coerceAtLeast(bounds.left),
            top = (viewport.top - viewport.height * ZOOM_SAFETY_VISIBLE_OVERSCAN_MULTIPLIER).coerceAtLeast(bounds.top),
            right = (viewport.right + viewport.width * ZOOM_SAFETY_VISIBLE_OVERSCAN_MULTIPLIER).coerceAtMost(bounds.right),
            bottom = (viewport.bottom + viewport.height * ZOOM_SAFETY_VISIBLE_OVERSCAN_MULTIPLIER).coerceAtMost(bounds.bottom),
        ).toRectF()
        val zoomSafetyVisible = HistoryTilePrefetchPolicy.upperZoomSafetyScaleBuckets(stableScaleBucket, ::bucketScale)
            .flatMap { zoomSafetyScale ->
                rankPrefetchItemsByViewportDistance(
                    state = state,
                    tiles = planTiles(
                        state,
                        zoomSafetyRect,
                        documentBounds,
                        state.viewportTransform,
                        zoomSafetyScale,
                        tileSizePx,
                        false,
                    ),
                    scaleBucket = zoomSafetyScale,
                    priority = HistoryPrefetchPriority.ZoomSafetyVisible,
                    cacheTier = HistoryPrefetchTier.ZoomSafetyHigh,
                    viewport = viewport,
                    documentBounds = documentBounds,
                    limit = MAX_ZOOM_SAFETY_PREFETCH_TARGET_TILES,
                )
            }
            .distinctBy(HistoryPrefetchWorkItem::id)
            .take(MAX_ZOOM_SAFETY_PREFETCH_TARGET_TILES)

        val currentPageRect = currentPageDocumentRect(state, currentPageId, documentBounds)
        val currentPageHigh = currentPageRect?.let { pageRect ->
            val pageTiles = planTiles(state, pageRect, documentBounds, state.viewportTransform, scaleBucket, tileSizePx, false)
            rankPrefetchItemsByViewportDistance(
                state = state,
                tiles = pageTiles,
                scaleBucket = scaleBucket,
                priority = HistoryPrefetchPriority.CurrentPageHigh,
                cacheTier = HistoryPrefetchTier.CurrentPageHigh,
                viewport = viewport,
                documentBounds = documentBounds,
                limit = MAX_PREFETCH_SESSION_CANDIDATES_PER_TIER,
            )
        }.orEmpty()

        val fallbackItems = currentPageRect?.let { pageRect ->
            zoomOutFallbackPrefetchScaleBuckets(stableScaleBucket).take(2).flatMap { fallbackScale ->
                val tiles = planTiles(state, pageRect, documentBounds, state.viewportTransform, fallbackScale, tileSizePx, false)
                rankPrefetchItemsByViewportDistance(
                    state = state,
                    tiles = tiles,
                    scaleBucket = fallbackScale,
                    priority = HistoryPrefetchPriority.SamePageFallback,
                    cacheTier = HistoryPrefetchTier.SamePageFallback,
                    viewport = viewport,
                    documentBounds = documentBounds,
                    limit = MAX_PREFETCH_SESSION_CANDIDATES_PER_TIER,
                )
            }.distinctBy(HistoryPrefetchWorkItem::id).take(MAX_PREFETCH_SESSION_CANDIDATES_PER_TIER)
                .take(MAX_SAME_PAGE_FALLBACK_PREFETCH_SYNCHRONOUS_TILES)
        }.orEmpty()

        val farScale = lowerFallbackScaleBuckets(scaleBucket).lastOrNull() ?: scaleBucket
        val farRect = HistoryPrefetchRect(
            left = (viewport.left - viewport.width * 3f).coerceAtLeast(bounds.left),
            top = (viewport.top - viewport.height * 3f).coerceAtLeast(bounds.top),
            right = (viewport.right + viewport.width * 3f).coerceAtMost(bounds.right),
            bottom = (viewport.bottom + viewport.height * 3f).coerceAtMost(bounds.bottom),
        ).toRectF()
        val farItems = rankPrefetchItemsByViewportDistance(
            state = state,
            tiles = planTiles(state, farRect, documentBounds, state.viewportTransform, farScale, tileSizePx, false),
            scaleBucket = farScale,
            priority = HistoryPrefetchPriority.FarLow,
            cacheTier = HistoryPrefetchTier.FarLow,
            viewport = viewport,
            documentBounds = documentBounds,
            limit = MAX_PREFETCH_SESSION_CANDIDATES_PER_TIER,
        )

        return HistoryTilePrefetchSession(
            key = key,
            candidatesByPriority = mapOf(
                HistoryPrefetchPriority.VisibleExact to visibleMissing,
                HistoryPrefetchPriority.ZoomOutNearCoverage to zoomOutCoverageItems.filter {
                    it.priority == HistoryPrefetchPriority.ZoomOutNearCoverage
                },
                HistoryPrefetchPriority.ZoomOutMinimumOverview to zoomOutCoverageItems.filter {
                    it.priority == HistoryPrefetchPriority.ZoomOutMinimumOverview
                },
                HistoryPrefetchPriority.ZoomOutProgressiveCoverage to zoomOutCoverageItems.filter {
                    it.priority == HistoryPrefetchPriority.ZoomOutProgressiveCoverage
                },
                HistoryPrefetchPriority.CurrentScaleCoverage to coverageItems,
                HistoryPrefetchPriority.DirectionalHigh to directional,
                HistoryPrefetchPriority.ZoomSafetyVisible to zoomSafetyVisible,
                HistoryPrefetchPriority.CurrentPageHigh to currentPageHigh,
                HistoryPrefetchPriority.SamePageFallback to fallbackItems,
                HistoryPrefetchPriority.FarLow to farItems,
            ),
            idOf = HistoryPrefetchWorkItem::id,
            startedUptimeMs = SystemClock.uptimeMillis(),
            totalWorkLimit = listOf(
                visibleMissing,
                zoomOutCoverageItems,
                coverageItems,
                directional,
                zoomSafetyVisible,
                currentPageHigh,
                fallbackItems,
                farItems,
            ).sumOf { it.size }.coerceAtLeast(1),
        )
    }

    private fun buildZoomOutCoveragePlan(
        state: InkHistoryRenderState,
        sessionKey: HistoryPrefetchSessionKey,
        visibleDocumentRect: RectF,
        documentBounds: RectF,
        stableScaleBucket: Float,
        stableViewportScale: Float,
    ): HistoryZoomOutCoveragePlan {
        val anchorViewportRect = state.historyCoverageAnchorViewportRect
            ?.takeIf { it.width() > 0f && it.height() > 0f }
            ?: visibleDocumentRect
        val anchorViewportScale = state.historyCoverageAnchorScale
            .takeIf { it.isFinite() && it > 0f }
            ?: stableViewportScale
        val reuseContextKey = buildTileReuseContextKey(
            state = state,
            documentWidthPx = resolveTileDocumentDimensions(state, anchorViewportRect).first,
            documentHeightPx = resolveTileDocumentDimensions(state, anchorViewportRect).second,
        )
        val geometry = HistoryZoomOutCoveragePolicy.buildDynamicPlan(
            stableViewportScale = anchorViewportScale,
            minimumReachableViewportScale = state.minimumReachableViewportScale
                .takeIf { it.isFinite() && it > 0f }
                ?: stableScaleBucket * HistoryZoomOutCoveragePolicy.PRIMARY_LOWER_LIVE_SCALE_RATIO,
            viewport = anchorViewportRect.toPrefetchRect(),
            documentBounds = documentBounds.toPrefetchRect(),
            bucketScale = ::bucketScale,
        )
        val itemsByRequirement = linkedMapOf<HistoryZoomOutCoverageRequirementId, List<HistoryPrefetchWorkItem>>()
        val levelRequirements = geometry.levels.map { level ->
            val requirementId = HistoryZoomOutCoverageRequirementId(
                kind = if (level.levelIndex == 0) {
                    HistoryZoomOutCoverageRequirementKind.Near
                } else {
                    HistoryZoomOutCoverageRequirementKind.Progressive
                },
                levelIndex = level.levelIndex,
            )
            val priority = if (level.levelIndex == 0) {
                HistoryPrefetchPriority.ZoomOutNearCoverage
            } else {
                HistoryPrefetchPriority.ZoomOutProgressiveCoverage
            }
            itemsByRequirement[requirementId] = planZoomOutCoverageTiles(
                state = state,
                documentBounds = documentBounds,
                outerDocumentRect = level.outerDocumentRect,
                innerDocumentRect = level.innerDocumentRect,
                sourceScaleBucket = level.sourceScaleBucket,
                priority = priority,
            )
            HistoryZoomOutCoverageLevelRequirement(
                levelIndex = level.levelIndex,
                lowerLiveScaleRatio = level.lowerLiveScaleRatio,
                requirementId = requirementId,
            )
        }
        geometry.minimumOverview?.takeIf {
            it.minimumLiveScaleRatio < HistoryZoomOutCoveragePolicy.PRIMARY_LOWER_LIVE_SCALE_RATIO
        }?.let { overview ->
            val requirementId = HistoryZoomOutCoverageRequirementId(
                kind = HistoryZoomOutCoverageRequirementKind.MinimumOverview,
            )
            itemsByRequirement[requirementId] = planZoomOutCoverageTiles(
                state = state,
                documentBounds = documentBounds,
                outerDocumentRect = overview.documentRect,
                innerDocumentRect = HistoryPrefetchRect(0f, 0f, 0f, 0f),
                sourceScaleBucket = overview.sourceScaleBucket,
                priority = HistoryPrefetchPriority.ZoomOutMinimumOverview,
            )
        }
        return HistoryZoomOutCoveragePlan(
            sessionKey = sessionKey,
            generationKey = HistoryZoomOutCoverageGenerationKey(
                coverageAnchorGeneration = state.historyCoverageAnchorGeneration,
                coverageAnchorScaleBits = anchorViewportScale.toBits(),
                minimumReachableScaleBits = (state.minimumReachableViewportScale
                    .takeIf { it.isFinite() && it > 0f }
                    ?: stableScaleBucket).toBits(),
                reuseContextKey = reuseContextKey,
            ),
            anchorViewportRect = anchorViewportRect.toPrefetchRect(),
            reuseContextKey = reuseContextKey,
            itemsByRequirement = itemsByRequirement,
            levelRequirements = levelRequirements,
        )
    }

    private fun HistoryZoomOutCoveragePlan.matchesGenerationOf(other: HistoryZoomOutCoveragePlan): Boolean =
        generationKey == other.generationKey &&
            anchorViewportRect == other.anchorViewportRect &&
            reuseContextKey == other.reuseContextKey

    /** Starts a replacement plan without releasing the active core that still covers the gesture. */
    private fun installZoomOutCoveragePlan(candidate: HistoryZoomOutCoveragePlan): HistoryZoomOutCoveragePlan {
        activeZoomOutCoveragePlan?.takeIf { it.matchesGenerationOf(candidate) }?.let { active ->
            currentZoomOutCoveragePlan = active
            return active
        }
        buildingZoomOutCoveragePlan?.takeIf { it.matchesGenerationOf(candidate) }?.let { building ->
            currentZoomOutCoveragePlan = building
            return building
        }
        buildingZoomOutCoveragePlan = candidate
        currentZoomOutCoveragePlan = candidate
        zoomOutCoverageAdmissionBlocked = false
        synchronized(cache) {
            cache.promoteWhere(toTier = HistoryPrefetchTier.ZoomOutCoverage) { cacheKey, _ ->
                val fallbackKey = cacheKey.fallbackKey
                HistoryPrefetchTileId(
                    pageId = fallbackKey.pageId,
                    scaleBucketBits = fallbackKey.scaleBucketBits,
                    tileX = fallbackKey.tileX,
                    tileY = fallbackKey.tileY,
                ) in candidate.allRequiredTileIds
            }
        }
        return candidate
    }

    private fun activateBuildingZoomOutCoveragePlanIfCoreReady(
        plan: HistoryZoomOutCoveragePlan,
        readiness: HistoryZoomOutCoverageReadiness,
    ): Boolean {
        if (buildingZoomOutCoveragePlan !== plan || !readiness.coreReady) return false
        val previousActive = activeZoomOutCoveragePlan
        synchronized(cache) {
            cache.promoteWhere(toTier = HistoryPrefetchTier.ZoomOutCoverage) { cacheKey, _ ->
                val fallbackKey = cacheKey.fallbackKey
                HistoryPrefetchTileId(
                    pageId = fallbackKey.pageId,
                    scaleBucketBits = fallbackKey.scaleBucketBits,
                    tileX = fallbackKey.tileX,
                    tileY = fallbackKey.tileY,
                ) in plan.allRequiredTileIds
            }
            previousActive?.let { oldPlan ->
                cache.demoteWhere(
                    fromTier = HistoryPrefetchTier.ZoomOutCoverage,
                    toTier = HistoryPrefetchTier.SamePageFallback,
                ) { cacheKey, _ ->
                    val fallbackKey = cacheKey.fallbackKey
                    HistoryPrefetchTileId(
                        pageId = fallbackKey.pageId,
                        scaleBucketBits = fallbackKey.scaleBucketBits,
                        tileX = fallbackKey.tileX,
                        tileY = fallbackKey.tileY,
                    ) in plan.allRequiredTileIds ||
                        HistoryPrefetchTileId(
                            pageId = fallbackKey.pageId,
                            scaleBucketBits = fallbackKey.scaleBucketBits,
                            tileX = fallbackKey.tileX,
                            tileY = fallbackKey.tileY,
                        ) !in oldPlan.allRequiredTileIds
                }
            }
        }
        activeZoomOutCoveragePlan = plan
        buildingZoomOutCoveragePlan = null
        currentZoomOutCoveragePlan = plan
        return true
    }

    private fun planZoomOutCoverageTiles(
        state: InkHistoryRenderState,
        documentBounds: RectF,
        outerDocumentRect: HistoryPrefetchRect,
        innerDocumentRect: HistoryPrefetchRect,
        sourceScaleBucket: Float,
        priority: HistoryPrefetchPriority,
    ): List<HistoryPrefetchWorkItem> {
        return planTiles(
            state = state,
            visibleDocumentRect = outerDocumentRect.toRectF(),
            documentBounds = documentBounds,
            viewportTransform = state.viewportTransform,
            scaleBucket = sourceScaleBucket,
            tileSizePx = tileSizePx,
            snapToPixels = false,
        ).asSequence()
            .filter { tile -> tile.documentRect.toPrefetchRect().hasAreaOutside(innerDocumentRect) }
            .filter { tile -> shouldPrefetchHistoryTile(state, tile) }
            .map { tile ->
                HistoryPrefetchWorkItem(
                    tile = tile,
                    scaleBucket = sourceScaleBucket,
                    priority = priority,
                    cacheTier = HistoryPrefetchTier.ZoomOutCoverage,
                )
            }
            .distinctBy(HistoryPrefetchWorkItem::id)
            .toList()
    }

    /** Settled preload may build and install a replacement coverage plan. */
    private fun updateZoomOutCoverageReadinessForPreload(
        state: InkHistoryRenderState,
        visibleDocumentRect: RectF,
        documentBounds: RectF,
        currentScaleBucket: Float,
        stableScaleBucket: Float,
    ): Boolean {
        if (updatingZoomOutCoverageReadiness) return false
        val stableViewportScale = state.stableRenderScale
            .takeIf { it.isFinite() && it > 0f }
            ?: state.viewportTransform.safeScale
        zoomOutCoverageReadinessState = state
        zoomOutCoverageReadinessViewport = RectF(visibleDocumentRect)
        zoomOutCoverageReadinessBounds = RectF(documentBounds)
        zoomOutCoverageReadinessCurrentScale = currentScaleBucket
        zoomOutCoverageReadinessStableScale = stableScaleBucket
        updatingZoomOutCoverageReadiness = true
        try {
            val candidatePlan = buildZoomOutCoveragePlan(
            state = state,
            sessionKey = HistoryPrefetchSessionKey(
                viewportGeneration = state.historyCoverageAnchorGeneration,
                contentRevision = state.contentRevision,
                settledScaleBucketBits = stableViewportScale.toBits(),
                minimumReachableScaleBits = state.minimumReachableViewportScale
                    .takeIf { it.isFinite() && it > 0f }
                    ?.toBits()
                    ?: stableScaleBucket.toBits(),
                currentPageId = null,
                sceneGeneration = state.sceneGeneration,
            ),
            visibleDocumentRect = visibleDocumentRect,
            documentBounds = documentBounds,
            stableScaleBucket = stableScaleBucket,
            stableViewportScale = stableViewportScale,
        )
            val plan = installZoomOutCoveragePlan(candidatePlan)
            return updateZoomOutCoverageReadinessForPlan(
                state = state,
                visibleDocumentRect = visibleDocumentRect,
                documentBounds = documentBounds,
                currentScaleBucket = currentScaleBucket,
                stableScaleBucket = stableScaleBucket,
                plan = plan,
            )
        } finally {
            updatingZoomOutCoverageReadiness = false
        }
    }

    /** Zoom/cache-only rendering only observes active coverage and cannot churn replacement plans. */
    private fun refreshActiveZoomOutCoverageReadiness(
        state: InkHistoryRenderState,
        visibleDocumentRect: RectF,
        documentBounds: RectF,
        currentScaleBucket: Float,
        stableScaleBucket: Float,
    ) {
        val plan = activeZoomOutCoveragePlan ?: return
        refreshZoomOutCoverageReadinessForExistingPlan(
            state = state,
            visibleDocumentRect = visibleDocumentRect,
            documentBounds = documentBounds,
            currentScaleBucket = currentScaleBucket,
            stableScaleBucket = stableScaleBucket,
            plan = plan,
        )
    }

    /** Cache mutations may update readiness for existing plans, but never create geometry. */
    private fun refreshZoomOutCoverageReadinessForExistingPlan(
        state: InkHistoryRenderState,
        visibleDocumentRect: RectF,
        documentBounds: RectF,
        currentScaleBucket: Float,
        stableScaleBucket: Float,
        plan: HistoryZoomOutCoveragePlan,
    ) {
        if (updatingZoomOutCoverageReadiness) return
        zoomOutCoverageReadinessState = state
        zoomOutCoverageReadinessViewport = RectF(visibleDocumentRect)
        zoomOutCoverageReadinessBounds = RectF(documentBounds)
        zoomOutCoverageReadinessCurrentScale = currentScaleBucket
        zoomOutCoverageReadinessStableScale = stableScaleBucket
        updatingZoomOutCoverageReadiness = true
        try {
            updateZoomOutCoverageReadinessForPlan(
                state = state,
                visibleDocumentRect = visibleDocumentRect,
                documentBounds = documentBounds,
                currentScaleBucket = currentScaleBucket,
                stableScaleBucket = stableScaleBucket,
                plan = plan,
            )
        } finally {
            updatingZoomOutCoverageReadiness = false
        }
    }

    private fun updateZoomOutCoverageReadinessForPlan(
        state: InkHistoryRenderState,
        visibleDocumentRect: RectF,
        documentBounds: RectF,
        currentScaleBucket: Float,
        stableScaleBucket: Float,
        plan: HistoryZoomOutCoveragePlan,
    ): Boolean {
        val stableViewportScale = state.historyCoverageAnchorScale
            .takeIf { it.isFinite() && it > 0f }
            ?: state.stableRenderScale.takeIf { it.isFinite() && it > 0f }
            ?: state.viewportTransform.safeScale
        fun isReady(item: HistoryPrefetchWorkItem): Boolean {
            val snapshot = currentExactTileSnapshot(
                state = state,
                tile = item.tile,
                documentBounds = documentBounds,
                scaleBucket = item.scaleBucket,
            ) ?: return false
            return snapshot.scaleBucket.toBits() == item.scaleBucket.toBits() &&
                snapshot.pageId == item.tile.pageId &&
                snapshot.tileX == item.tile.tileX &&
                snapshot.tileY == item.tile.tileY &&
                snapshot.reuseContextKey == tileReuseContextKey(state, item.tile.documentRect)
        }

        val visibleTiles = planTiles(
            state = state,
            visibleDocumentRect = visibleDocumentRect,
            documentBounds = documentBounds,
            viewportTransform = state.viewportTransform,
            scaleBucket = currentScaleBucket,
            tileSizePx = tileSizePx,
            snapToPixels = false,
        ).filter { tile -> shouldPrefetchHistoryTile(state, tile) }
        val nearRequired = plan.itemsByRequirement.entries
            .filter { (id, _) -> id.kind == HistoryZoomOutCoverageRequirementKind.Near }
            .flatMap { it.value }
            .distinctBy(HistoryPrefetchWorkItem::id)
        val overviewRequired = plan.itemsByRequirement.entries
            .filter { (id, _) -> id.kind == HistoryZoomOutCoverageRequirementKind.MinimumOverview }
            .flatMap { it.value }
            .distinctBy(HistoryPrefetchWorkItem::id)
        val progressiveRequired = plan.itemsByRequirement.entries
            .filter { (id, _) -> id.kind == HistoryZoomOutCoverageRequirementKind.Progressive }
            .flatMap { it.value }
            .distinctBy(HistoryPrefetchWorkItem::id)
        val readiness = HistoryZoomOutCoverageReadiness(
            currentVisibleExactReady = visibleTiles.all { tile ->
                val item = HistoryPrefetchWorkItem(
                    tile = tile,
                    scaleBucket = currentScaleBucket,
                    priority = HistoryPrefetchPriority.VisibleExact,
                    cacheTier = HistoryPrefetchTier.VisibleExact,
                )
                isReady(item)
            },
            nearRequiredCount = nearRequired.size,
            nearReadyCount = nearRequired.count(::isReady),
            primaryRequiredCount = progressiveRequired.size,
            primaryReadyCount = progressiveRequired.count(::isReady),
            blockedByCacheAdmission = zoomOutCoverageAdmissionBlocked,
            minimumLiveScaleRatio = ((state.minimumReachableViewportScale
                .takeIf { it.isFinite() && it > 0f }
                ?: stableViewportScale * HistoryZoomOutCoveragePolicy.PRIMARY_LOWER_LIVE_SCALE_RATIO) / stableViewportScale)
                .takeIf { it.isFinite() && it > 0f }
                ?.coerceAtMost(1f)
                ?: 1f,
            minimumOverviewRequiredCount = overviewRequired.size,
            minimumOverviewReadyCount = overviewRequired.count(::isReady),
            levels = plan.levelRequirements.map { level ->
                val required = plan.itemsByRequirement[level.requirementId].orEmpty()
                HistoryZoomOutCoverageLevelReadiness(
                    levelIndex = level.levelIndex,
                    lowerLiveScaleRatio = level.lowerLiveScaleRatio,
                    requiredCount = required.size,
                    readyCount = required.count(::isReady),
                )
            },
            suppressedByEnvironment = !state.prefetchEnvironment.runtimeActive ||
                state.prefetchEnvironment.powerSaveMode ||
                state.prefetchEnvironment.thermalLevel != HistoryPrefetchThermalLevel.Normal,
        )
        currentZoomOutCoverageReadiness = readiness
        val activated = activateBuildingZoomOutCoveragePlanIfCoreReady(plan, readiness)
        historyTileExperimentLog {
            "zoomOutGuaranteedMinimumLiveScaleRatio=${currentZoomOutCoverageReadiness?.guaranteedMinimumLiveScaleRatio} " +
                "nearReady=${currentZoomOutCoverageReadiness?.nearReady} " +
                "primaryReady=${currentZoomOutCoverageReadiness?.primaryReady} " +
                "near=${currentZoomOutCoverageReadiness?.nearReadyCount}/${currentZoomOutCoverageReadiness?.nearRequiredCount} " +
                "primary=${currentZoomOutCoverageReadiness?.primaryReadyCount}/${currentZoomOutCoverageReadiness?.primaryRequiredCount} " +
                "minimumOverview=${currentZoomOutCoverageReadiness?.minimumOverviewReadyCount}/${currentZoomOutCoverageReadiness?.minimumOverviewRequiredCount} " +
                "continuous=${currentZoomOutCoverageReadiness?.continuousGuaranteedMinimumLiveScaleRatio} " +
                "levels=" + currentZoomOutCoverageReadiness?.levels?.joinToString { level ->
                    "${level.levelIndex}:${level.readyCount}/${level.requiredCount}"
                } + " " +
                "active=${activeZoomOutCoveragePlan?.generationKey} building=${buildingZoomOutCoveragePlan?.generationKey} " +
                "blocked=$zoomOutCoverageAdmissionBlocked suppressed=${currentZoomOutCoverageReadiness?.suppressedByEnvironment}"
        }
        return activated
    }

    private fun refreshZoomOutCoverageReadiness() {
        val state = zoomOutCoverageReadinessState ?: return
        val viewport = zoomOutCoverageReadinessViewport ?: return
        val bounds = zoomOutCoverageReadinessBounds ?: return
        val plan = buildingZoomOutCoveragePlan ?: activeZoomOutCoveragePlan ?: return
        refreshZoomOutCoverageReadinessForExistingPlan(
            state = state,
            visibleDocumentRect = viewport,
            documentBounds = bounds,
            currentScaleBucket = zoomOutCoverageReadinessCurrentScale,
            stableScaleBucket = zoomOutCoverageReadinessStableScale,
            plan = plan,
        )
    }

    private fun buildCurrentScaleCoverageItems(
        state: InkHistoryRenderState,
        visibleDocumentRect: RectF,
        documentBounds: RectF,
        visibleTiles: List<HistoryRenderTile>,
        scaleBucket: Float,
        currentPageId: Long?,
    ): List<HistoryPrefetchWorkItem> {
        val viewport = visibleDocumentRect.toPrefetchRect()
        val coverageRect = HistoryPrefetchRect(
            left = (viewport.left - viewport.width * CURRENT_SCALE_COVERAGE_OVERSCAN_MULTIPLIER).coerceAtLeast(documentBounds.left),
            top = (viewport.top - viewport.height * CURRENT_SCALE_COVERAGE_OVERSCAN_MULTIPLIER).coerceAtLeast(documentBounds.top),
            right = (viewport.right + viewport.width * CURRENT_SCALE_COVERAGE_OVERSCAN_MULTIPLIER).coerceAtMost(documentBounds.right),
            bottom = (viewport.bottom + viewport.height * CURRENT_SCALE_COVERAGE_OVERSCAN_MULTIPLIER).coerceAtMost(documentBounds.bottom),
        ).toRectF()
        val currentPageRect = currentPageDocumentRect(state, currentPageId, documentBounds)
        val adjacentPageRects = state.pageLayout?.pageSpecs
            ?.filter { it.pageId != currentPageId }
            ?.map { state.pageLayout.pageRect(it) }
            ?.filter { RectF.intersects(it, coverageRect) }
            .orEmpty()
        val orderedGroups = listOf(
            visibleTiles,
            planTiles(state, coverageRect, documentBounds, state.viewportTransform, scaleBucket, tileSizePx, false),
            currentPageRect?.let { planTiles(state, it, documentBounds, state.viewportTransform, scaleBucket, tileSizePx, false) }.orEmpty(),
        ) + adjacentPageRects.map { pageRect ->
            planTiles(state, pageRect, documentBounds, state.viewportTransform, scaleBucket, tileSizePx, false)
                .filter { RectF.intersects(it.documentRect, coverageRect) }
        }
        val seen = hashSetOf<HistoryPrefetchTileId>()
        return orderedGroups.asSequence()
            .flatten()
            .map { tile ->
                HistoryPrefetchWorkItem(
                    tile = tile,
                    scaleBucket = scaleBucket,
                    priority = HistoryPrefetchPriority.CurrentScaleCoverage,
                    cacheTier = HistoryPrefetchTier.CurrentScaleCoverage,
                )
            }
            .filter { item ->
                seen.add(item.id) && shouldPrefetchHistoryTile(state, item.tile) &&
                    !hasQualifiedCurrentScaleCoverage(state, item.tile)
            }
            .take(MAX_CURRENT_SCALE_COVERAGE_TARGET_TILES)
            .toList()
    }

    private fun rankPrefetchItemsByViewportDistance(
        state: InkHistoryRenderState,
        tiles: List<HistoryRenderTile>,
        scaleBucket: Float,
        priority: HistoryPrefetchPriority,
        cacheTier: HistoryPrefetchTier,
        viewport: HistoryPrefetchRect,
        documentBounds: RectF,
        limit: Int,
    ): List<HistoryPrefetchWorkItem> {
        val candidates = tiles.map { tile ->
            val item = HistoryPrefetchWorkItem(tile, scaleBucket, priority, cacheTier)
            HistoryPrefetchCandidate(
                value = item,
                id = item.id,
                centerX = tile.documentRect.centerX(),
                centerY = tile.documentRect.centerY(),
                hasInk = shouldPrefetchHistoryTile(state, tile),
                exactCurrent = hasExactCurrentTileSnapshot(state, tile, documentBounds, scaleBucket),
            )
        }.sortedBy { candidate ->
            val dx = candidate.centerX - viewport.centerX
            val dy = candidate.centerY - viewport.centerY
            dx * dx + dy * dy
        }
        return HistoryTilePrefetchPlanner.filterMissingBeforeLimit(candidates, limit).map { it.value }
    }

    private fun hasQualifiedCurrentScaleCoverage(
        state: InkHistoryRenderState,
        tile: HistoryRenderTile,
    ): Boolean {
        return synchronized(cache) {
            cache.snapshot().values.any { snapshot ->
                !snapshot.bitmap.isRecycled &&
                    snapshot.pageId == tile.pageId &&
                    containsDocumentRect(snapshot.coreDocumentRect, tile.documentRect) &&
                    isSnapshotCurrentForReuse(state, snapshot) &&
                    displayQualityPolicy.isVisibleDensityQualified(
                        snapshot.scaleBucket,
                        state.viewportTransform.safeScale,
                    )
            }
        }
    }

    private fun runPrefetchSessionSlice(
        state: InkHistoryRenderState,
        documentBounds: RectF,
        session: HistoryTilePrefetchSession<HistoryPrefetchWorkItem>,
        allowedPriorities: Set<HistoryPrefetchPriority>,
    ): HistoryPrefetchSliceResult {
        val p0Result = runPriorityIfAvailable(
            state,
            documentBounds,
            session,
            HistoryPrefetchPriority.VisibleExact,
            allowedPriorities,
        )
        if (p0Result != null) return p0Result

        // Once visible exact work is complete, prepare the higher-density zoom safety band before
        // spending the next slice on the broader zoom-out coverage rings.
        val zoomSafetyResult = runPriorityIfAvailable(
            state,
            documentBounds,
            session,
            HistoryPrefetchPriority.ZoomSafetyVisible,
            allowedPriorities,
        )
        if (zoomSafetyResult != null &&
            (zoomSafetyResult.selectedCount > 0 || session.hasRemaining(HistoryPrefetchPriority.ZoomSafetyVisible))
        ) {
            return zoomSafetyResult
        }

        val corePriorities = if (serveMinimumOverviewNext) {
            listOf(HistoryPrefetchPriority.ZoomOutMinimumOverview, HistoryPrefetchPriority.ZoomOutNearCoverage)
        } else {
            listOf(HistoryPrefetchPriority.ZoomOutNearCoverage, HistoryPrefetchPriority.ZoomOutMinimumOverview)
        }
        for (priority in corePriorities) {
            val result = runPriorityIfAvailable(state, documentBounds, session, priority, allowedPriorities)
            if (result != null && (result.selectedCount > 0 || session.hasRemaining(priority))) {
                serveMinimumOverviewNext = priority == HistoryPrefetchPriority.ZoomOutNearCoverage
                return result
            }
        }
        // Admission of a core tile failed. Keep the old active core protected and do not let
        // progressive or optional work consume the remaining cache while the condition persists.
        if (zoomOutCoverageAdmissionBlocked) {
            return emptyPrefetchSliceResult(blockedByCacheProtection = true, hasMoreCandidates = false)
        }
        val progressiveResult = runPriorityIfAvailable(
            state, documentBounds, session, HistoryPrefetchPriority.ZoomOutProgressiveCoverage, allowedPriorities,
        )
        if (progressiveResult != null &&
            (progressiveResult.selectedCount > 0 || session.hasRemaining(HistoryPrefetchPriority.ZoomOutProgressiveCoverage))
        ) {
            return progressiveResult
        }

        val coverageResult = runPriorityIfAvailable(
            state,
            documentBounds,
            session,
            HistoryPrefetchPriority.CurrentScaleCoverage,
            allowedPriorities,
        )
        if (coverageResult != null &&
            (coverageResult.selectedCount > 0 || session.hasRemaining(HistoryPrefetchPriority.CurrentScaleCoverage))
        ) {
            return coverageResult
        }

        val preferredP1Priority = when (state.prefetchInteractionHint) {
            HistoryPrefetchInteractionHint.PostPanOrFling -> HistoryPrefetchPriority.DirectionalHigh
            HistoryPrefetchInteractionHint.PostZoom -> HistoryPrefetchPriority.ZoomSafetyVisible
            HistoryPrefetchInteractionHint.Idle -> if (state.viewportMotion.isReliable) {
                HistoryPrefetchPriority.DirectionalHigh
            } else {
                HistoryPrefetchPriority.ZoomSafetyVisible
            }
        }
        val priorities = session.orderedNonVisiblePriorities(preferredP1Priority)
        var lastTerminalResult: HistoryPrefetchSliceResult? = null
        for (priority in priorities) {
            if (priority !in allowedPriorities) continue
            if (priority != HistoryPrefetchPriority.DirectionalHigh &&
                priority != HistoryPrefetchPriority.ZoomSafetyVisible &&
                state.settledIdleDurationMs < CURRENT_PAGE_PREFETCH_IDLE_DELAY_MS
            ) {
                if (session.hasRemaining(priority)) {
                    lastPrefetchPriority = priority
                    nextPrefetchDelayMs = (CURRENT_PAGE_PREFETCH_IDLE_DELAY_MS - state.settledIdleDurationMs)
                        .coerceAtLeast(P2_PREFETCH_DELAY_MS)
                    return emptyPrefetchSliceResult(hasMoreCandidates = true)
                }
                continue
            }
            val result = runPriorityIfAvailable(state, documentBounds, session, priority, allowedPriorities)
                ?: continue
            lastTerminalResult = result
            if (result.blockedByCacheProtection) {
                session.stopPriority(priority, reason = "cache-admission-blocked")
                continue
            }
            if (session.isPriorityStopped(priority)) {
                continue
            }
            if (result.selectedCount == 0 && !session.hasRemaining(priority)) {
                continue
            }
            return result.copy(hasMoreCandidates = session.hasPendingWork(allowedPriorities))
        }
        return lastTerminalResult?.copy(hasMoreCandidates = session.hasPendingWork(allowedPriorities))
            ?: emptyPrefetchSliceResult(hasMoreCandidates = session.hasPendingWork(allowedPriorities))
    }

    private fun runPriorityIfAvailable(
        state: InkHistoryRenderState,
        documentBounds: RectF,
        session: HistoryTilePrefetchSession<HistoryPrefetchWorkItem>,
        priority: HistoryPrefetchPriority,
        allowedPriorities: Set<HistoryPrefetchPriority>,
    ): HistoryPrefetchSliceResult? {
        if (priority !in allowedPriorities || !session.hasRemaining(priority)) return null
        lastPrefetchPriority = priority
        if (priority != HistoryPrefetchPriority.VisibleExact && cache.size() > cache.maxSize()) {
            nonVisiblePrefetchSuppressedByOverflow = true
            if (priority == HistoryPrefetchPriority.ZoomOutNearCoverage ||
                priority == HistoryPrefetchPriority.ZoomOutMinimumOverview ||
                    priority == HistoryPrefetchPriority.ZoomOutProgressiveCoverage
            ) {
                zoomOutCoverageAdmissionBlocked = true
            }
            nextPrefetchDelayMs = LOW_PRIORITY_PREFETCH_DELAY_MS
            return emptyPrefetchSliceResult(blockedByCacheProtection = true, hasMoreCandidates = false)
        }
        nextPrefetchDelayMs = when (priority) {
            HistoryPrefetchPriority.VisibleExact,
            HistoryPrefetchPriority.ZoomOutNearCoverage,
            HistoryPrefetchPriority.ZoomOutMinimumOverview,
            HistoryPrefetchPriority.ZoomOutProgressiveCoverage,
            HistoryPrefetchPriority.CurrentScaleCoverage,
            HistoryPrefetchPriority.DirectionalHigh -> P1_PREFETCH_DELAY_MS
            HistoryPrefetchPriority.ZoomSafetyVisible -> P2_PREFETCH_DELAY_MS
            HistoryPrefetchPriority.CurrentPageHigh -> P2_PREFETCH_DELAY_MS
            HistoryPrefetchPriority.SamePageFallback,
            HistoryPrefetchPriority.FarLow -> LOW_PRIORITY_PREFETCH_DELAY_MS
        }
        val maxTiles = if (priority == HistoryPrefetchPriority.VisibleExact) {
            MAX_VISIBLE_HIGH_PREFETCH_SLICE_TILES
        } else {
            1
        }
        val timeBudgetNanos = if (priority == HistoryPrefetchPriority.VisibleExact) {
            VISIBLE_EXACT_PREFETCH_BUDGET_NANOS
        } else {
            NON_VISIBLE_PREFETCH_BUDGET_NANOS
        }
        val startNanos = nanoTime()
        val sameOrHigherEvictionsBefore = cacheEvictionCountAtOrAbove(
            if (priority == HistoryPrefetchPriority.VisibleExact) HistoryPrefetchTier.VisibleExact else priority.cacheTier()
        )
        val missingBefore = session.remainingCount(priority)
        var selected = 0
        var rendered = 0
        var coverageAdded = 0
        var timeExpired = false
        var admissionBlocked = false
        while (selected < maxTiles) {
            val elapsedNanos = nanoTime() - startNanos
            val remainingNanos = timeBudgetNanos - elapsedNanos
            // Near and Primary are required coverage, not optional refinement. The budget still
            // limits every slice to one tile, but an over-budget historical estimate must not
            // prevent the sole tile from ever starting.
            if (shouldDeferPrefetchStartForBudget(
                    priority = priority,
                    remainingNanos = remainingNanos,
                    averageTileRenderNanos = averageTileRenderDurationNanos,
                )
            ) {
                timeExpired = true
                break
            }
            // Admission must happen before advancing the persistent session cursor. Otherwise a
            // candidate rejected for this slice's time budget is marked visited and can never be
            // retried, allowing VisibleExact to appear complete while exact coverage is missing.
            val item = session.nextCandidate(priority) { candidate ->
                if (priority == HistoryPrefetchPriority.ZoomOutNearCoverage ||
                    priority == HistoryPrefetchPriority.ZoomOutMinimumOverview ||
                        priority == HistoryPrefetchPriority.ZoomOutProgressiveCoverage
                ) {
                    !hasReadyZoomOutCoverageSnapshot(
                        state = state,
                        item = candidate,
                        documentBounds = documentBounds,
                    )
                } else {
                    !hasExactCurrentTileSnapshot(
                        state = state,
                        tile = candidate.tile,
                        documentBounds = documentBounds,
                        scaleBucket = candidate.scaleBucket,
                    )
                }
            } ?: break
            selected += 1
            val renderStartNanos = nanoTime()
            val rejectedAdmissionsBefore = prefetchAdmissionRejectedCount
            val obtained = obtainTileBitmap(
                state = state,
                tile = item.tile,
                documentBounds = documentBounds,
                scaleBucket = item.scaleBucket,
                strokeDrawer = null,
                allowSynchronousRender = true,
                diagnostics = RenderPassDiagnostics(),
                cacheTier = item.cacheTier,
                requireDisplayQuality = false,
                requestClass = item.priority.requestClass(),
            )
            if (prefetchAdmissionRejectedCount != rejectedAdmissionsBefore) {
                session.retryCandidate(priority, item)
                admissionBlocked = true
                nextPrefetchDelayMs = LOW_PRIORITY_PREFETCH_DELAY_MS
                break
            }
            if (obtained?.displayPath == HistoryTileDisplayPath.RenderedCurrent) {
                rendered += 1
                recordTileRenderDuration(nanoTime() - renderStartNanos)
            }
            if (hasExactCurrentTileSnapshot(state, item.tile, documentBounds, item.scaleBucket)) {
                coverageAdded += 1
            }
        }
        val deferredByEstimatedCost = !priority.isRequiredZoomOutCoverage() && selected == 0 && timeExpired &&
            averageTileRenderDurationNanos > timeBudgetNanos
        if (deferredByEstimatedCost) {
            // A non-preemptible tile that is predictably larger than this tier's complete slice
            // budget must not cause a 16 ms wake-up loop forever. Visible exact work remains owned
            // by the settled onDraw convergence path; lower prefetch tiers are simply abandoned
            // for this session and can be reconsidered after a new viewport/session key.
            session.stopPriority(
                priority = priority,
                stopSession = priority == HistoryPrefetchPriority.VisibleExact,
            )
        }
        val missingAfter = session.remainingCount(priority)
        val sameOrHigherTierEvictedCount = (
            cacheEvictionCountAtOrAbove(
                if (priority == HistoryPrefetchPriority.VisibleExact) HistoryPrefetchTier.VisibleExact else priority.cacheTier()
            ) - sameOrHigherEvictionsBefore
            ).coerceAtLeast(0L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val hasMore = session.hasRemaining(priority) || hasPendingAllowedSessionWork(session, allowedPriorities)
        val result = HistoryPrefetchSliceResult(
            selectedCount = selected,
            renderedCount = rendered,
            exactCoverageAdded = coverageAdded,
            sameOrHigherTierEvictedCount = sameOrHigherTierEvictedCount,
            missingBefore = missingBefore,
            missingAfter = missingAfter,
            timeExpired = timeExpired,
            blockedByCacheProtection = admissionBlocked,
            hasMoreCandidates = hasMore,
        )
        if (result.renderedCount > 0 && result.netProgress <= 0) {
            prefetchRasterWithoutNetProgressCount += 1L
        }
        session.recordSlice(priority, result)
        return result.copy(hasMoreCandidates = hasMore && !session.stopped)
    }

    private fun hasPendingAllowedSessionWork(
        session: HistoryTilePrefetchSession<HistoryPrefetchWorkItem>,
        allowedPriorities: Set<HistoryPrefetchPriority>,
    ): Boolean {
        return HistoryPrefetchPriority.entries.any { priority ->
            priority in allowedPriorities && session.hasRemaining(priority)
        }
    }

    private fun emptyPrefetchSliceResult(
        blockedByCacheProtection: Boolean = false,
        hasMoreCandidates: Boolean,
    ) = HistoryPrefetchSliceResult(
        selectedCount = 0,
        renderedCount = 0,
        exactCoverageAdded = 0,
        sameOrHigherTierEvictedCount = 0,
        missingBefore = 0,
        missingAfter = 0,
        timeExpired = false,
        blockedByCacheProtection = blockedByCacheProtection,
        hasMoreCandidates = hasMoreCandidates,
    )

    private fun HistoryPrefetchPriority.cacheTier(): HistoryPrefetchTier = when (this) {
        HistoryPrefetchPriority.VisibleExact -> HistoryPrefetchTier.VisibleExact
        HistoryPrefetchPriority.ZoomOutNearCoverage,
        HistoryPrefetchPriority.ZoomOutMinimumOverview,
        HistoryPrefetchPriority.ZoomOutProgressiveCoverage -> HistoryPrefetchTier.ZoomOutCoverage
        HistoryPrefetchPriority.CurrentScaleCoverage -> HistoryPrefetchTier.CurrentScaleCoverage
        HistoryPrefetchPriority.DirectionalHigh -> HistoryPrefetchTier.DirectionalHigh
        HistoryPrefetchPriority.ZoomSafetyVisible -> HistoryPrefetchTier.ZoomSafetyHigh
        HistoryPrefetchPriority.CurrentPageHigh -> HistoryPrefetchTier.CurrentPageHigh
        HistoryPrefetchPriority.SamePageFallback -> HistoryPrefetchTier.SamePageFallback
        HistoryPrefetchPriority.FarLow -> HistoryPrefetchTier.FarLow
    }

    private fun HistoryPrefetchPriority.requestClass(): HistoryRenderRequestClass = when (this) {
        HistoryPrefetchPriority.VisibleExact -> HistoryRenderRequestClass.VisibleExact
        HistoryPrefetchPriority.ZoomOutNearCoverage -> HistoryRenderRequestClass.ZoomOutNear
        HistoryPrefetchPriority.ZoomOutMinimumOverview -> HistoryRenderRequestClass.ZoomOutMinimumOverview
        HistoryPrefetchPriority.ZoomOutProgressiveCoverage -> HistoryRenderRequestClass.ZoomOutProgressive
        HistoryPrefetchPriority.DirectionalHigh -> HistoryRenderRequestClass.DirectionalPrefetch
        HistoryPrefetchPriority.ZoomSafetyVisible -> HistoryRenderRequestClass.ZoomSafety
        HistoryPrefetchPriority.CurrentScaleCoverage,
        HistoryPrefetchPriority.CurrentPageHigh,
        HistoryPrefetchPriority.SamePageFallback,
        HistoryPrefetchPriority.FarLow,
        -> HistoryRenderRequestClass.OtherPrefetch
    }

    private fun HistoryPrefetchPriority.isRequiredZoomOutCoverage(): Boolean =
        this == HistoryPrefetchPriority.ZoomOutNearCoverage ||
            this == HistoryPrefetchPriority.ZoomOutMinimumOverview ||
            this == HistoryPrefetchPriority.ZoomOutProgressiveCoverage

    /** Required zoom-out coverage gets one bounded tile attempt per slice despite an over-budget estimate. */
    internal fun shouldDeferPrefetchStartForBudget(
        priority: HistoryPrefetchPriority,
        remainingNanos: Long,
        averageTileRenderNanos: Long,
    ): Boolean {
        if (remainingNanos <= 0L) return true
        return !priority.isRequiredZoomOutCoverage() &&
            averageTileRenderNanos > 0L && averageTileRenderNanos > remainingNanos
    }

    private fun cacheEvictionCountAtOrAbove(tier: HistoryPrefetchTier): Long {
        val thresholdRank = HistoryTileCacheValuePolicy.evictionRank(tier, cacheValueInteractionHint)
        return cacheEvictionCountByTier.entries.sumOf { (candidateTier, count) ->
            if (HistoryTileCacheValuePolicy.evictionRank(candidateTier, cacheValueInteractionHint) >= thresholdRank) {
                count
            } else {
                0L
            }
        }
    }

    private fun selectPrefetchCurrentPage(
        state: InkHistoryRenderState,
        visibleDocumentRect: RectF,
        documentBounds: RectF,
    ): Long? {
        val pages = state.pageLayout?.pageSpecs?.map { pageSpec ->
            HistoryPrefetchPage(pageSpec.pageId, state.pageLayout.pageRect(pageSpec).toPrefetchRect())
        } ?: listOf(HistoryPrefetchPage(0L, documentBounds.toPrefetchRect()))
        return HistoryTilePrefetchPlanner.selectCurrentPage(pages, visibleDocumentRect.toPrefetchRect())
    }

    private fun currentPageDocumentRect(
        state: InkHistoryRenderState,
        currentPageId: Long?,
        documentBounds: RectF,
    ): RectF? {
        if (currentPageId == null) return null
        val layout = state.pageLayout ?: return RectF(documentBounds)
        return layout.pageSpecById(currentPageId)?.let(layout::pageRect)
    }

    private fun RectF.toPrefetchRect() = HistoryPrefetchRect(left, top, right, bottom)
    private fun HistoryPrefetchRect.toRectF() = RectF(left, top, right, bottom)

    override fun hasPendingPrefetchWork(): Boolean {
        return pendingPrefetchWork
    }

    override fun cancelPrefetch(reason: String) {
        if (prefetchSession != null || pendingPrefetchWork) {
            historyTileExperimentLog {
                "historyTilePrefetchSession: action=cancel reason=$reason key=${prefetchSession?.key} visited=${prefetchSession?.visitedCount() ?: 0}"
            }
        }
        prefetchSession = null
        prefetchSessionsByKey.clear()
        pendingPrefetchWork = false
        currentZoomOutCoveragePlan = null
        activeZoomOutCoveragePlan = null
        buildingZoomOutCoveragePlan = null
        serveMinimumOverviewNext = false
        currentZoomOutCoverageReadiness = null
        zoomOutCoverageReadinessState = null
        zoomOutCoverageReadinessViewport = null
        zoomOutCoverageReadinessBounds = null
        zoomOutCoverageAdmissionBlocked = false
        lastPrefetchPriority = null
        lastPrefetchSliceResult = null
        nextPrefetchDelayMs = P1_PREFETCH_DELAY_MS
    }

    override fun nextPrefetchDelayMs(): Long = nextPrefetchDelayMs

    override fun cacheRevision(): Long = cacheMutationRevision

    override fun residentBitmapBytes(): Long {
        val cacheBytes = synchronized(cache) {
            cache.snapshot().values.sumOf { snapshot ->
                if (snapshot.bitmap.isRecycled) 0L else snapshot.bitmap.allocationByteCount.toLong()
            }
        }
        val detachedPresentationBytes = detachedPresentationBitmaps.keys.sumOf { bitmap ->
            if (bitmap.isRecycled) 0L else bitmap.allocationByteCount.toLong()
        }
        return cacheBytes + detachedPresentationBytes + scratchBitmapPool.currentSizeBytes() + retiredDisplayBitmaps.residentBytes() +
            deferredProtectedDisplayBitmapBytes.get()
    }

    override fun clearCache() {
        cancelPrefetch("clearCache")
        clearAppendPresentationLatch(reason = "cacheClear")
        tilePresentationState.clear()
        releaseUnprotectedDetachedPresentationBitmaps(reason = "clearCache")
        currentVisibleProtectionSet = null
        previousVisibleProtectionSet = null
        currentScaleCoverageProtectionSet = null
        currentZoomOutCoveragePlan = null
        activeZoomOutCoveragePlan = null
        buildingZoomOutCoveragePlan = null
        serveMinimumOverviewNext = false
        currentZoomOutCoverageReadiness = null
        zoomOutCoverageReadinessState = null
        zoomOutCoverageReadinessViewport = null
        zoomOutCoverageReadinessBounds = null
        zoomOutCoverageAdmissionBlocked = false
        activeProtectionContentRevision = Long.MIN_VALUE
        activeProtectionReuseContextKey = null
        activeProtectionInvalidation = null
        cache.evictAll(reason = "clearCache")
        zoomGapRecoveryKeys.clear()
        recordCacheTrimResult(
            CacheTrimResult(0, 0, cache.maxSize(), 0, false),
            reason = "clearCache",
        )
        scratchBitmapPool.clear()
        drainRetiredDisplayBitmaps(force = true, trigger = "clearCache")
    }

    @Suppress("DEPRECATION")
    override fun trimMemory(level: Int) {
        cancelPrefetch("trimMemory:$level")
        historyTileExperimentLog {
            "historyTileTrimMemory: phase=before level=$level cacheSizeKb=${cache.size()}/${cache.maxSize()} cacheByTier=${cacheTierSummary()} cacheBytesByTier=${cacheTierBytesSummary()} scratchPoolBytes=${scratchBitmapPool.currentSizeBytes()} retiredDisplayBitmaps=${retiredDisplayBitmaps.size}"
        }
        when (level) {
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE,
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                clearAppendPresentationLatch(reason = "trimMemoryProcessSurvival")
                tilePresentationState.clear()
                releaseUnprotectedDetachedPresentationBitmaps(reason = "trimMemoryProcessSurvival")
                cache.evictAll(reason = "trimMemoryProcessSurvival")
                currentVisibleProtectionSet = null
                previousVisibleProtectionSet = null
                currentScaleCoverageProtectionSet = null
                activeProtectionContentRevision = Long.MIN_VALUE
                activeProtectionReuseContextKey = null
                activeProtectionInvalidation = null
                recordCacheTrimResult(
                    CacheTrimResult(0, 0, cache.maxSize(), 0, false),
                    reason = "trimMemoryProcessSurvival",
                )
                scratchBitmapPool.clear()
                drainRetiredDisplayBitmaps(force = true, trigger = "trimMemoryCritical")
            }

            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                drainRetiredDisplayBitmaps(
                    trigger = "trimMemoryRunning-beforeTrim",
                    minRenderFrameAge = LOW_MEMORY_RETIRED_DISPLAY_BITMAP_MIN_RENDER_FRAME_AGE,
                )
                synchronized(cache) {
                    previousVisibleProtectionSet = null
                    recordCacheTrimResult(
                        cache.trimToSize(0, reason = "trimMemoryRunningNonVisible"),
                        reason = "trimMemoryRunningNonVisible",
                    )
                }
                scratchBitmapPool.trimToHalf()
                drainRetiredDisplayBitmaps(
                    trigger = "trimMemoryRunning-afterTrim",
                    minRenderFrameAge = LOW_MEMORY_RETIRED_DISPLAY_BITMAP_MIN_RENDER_FRAME_AGE,
                )
                releaseUnprotectedDetachedPresentationBitmaps(reason = "trimMemoryRunning")
            }
        }
        historyTileExperimentLog {
            "historyTileTrimMemory: phase=after level=$level cacheSizeKb=${cache.size()}/${cache.maxSize()} cacheByTier=${cacheTierSummary()} cacheBytesByTier=${cacheTierBytesSummary()} scratchPoolBytes=${scratchBitmapPool.currentSizeBytes()} retiredDisplayBitmaps=${retiredDisplayBitmaps.size}"
        }
        refreshZoomOutCoverageReadiness()
    }

    private fun hasRenderableInkForTile(
        state: InkHistoryRenderState,
        tile: HistoryRenderTile,
        documentBounds: RectF,
        scaleBucket: Float,
        coreTileStrokeIds: Set<Int>,
    ): Boolean {
        if (state.drawingData == null) {
            // Some lightweight/test renderers do not expose DrawingData and must retain the
            // historical behavior of treating planned tiles as renderable.
            return true
        }
        if (coreTileStrokeIds.isNotEmpty()) {
            return true
        }
        val renderDocumentRect = paddedRenderDocumentRect(
            tile.documentRect,
            tileBounds(state, tile, documentBounds),
            scaleBucket,
        )
        return renderableStrokesForTile(state, renderDocumentRect).isNotEmpty()
    }

    private fun removeCurrentTileSnapshotForEmptyTile(
        state: InkHistoryRenderState,
        tile: HistoryRenderTile,
        documentBounds: RectF,
        scaleBucket: Float,
    ) {
        val renderDocumentRect = paddedRenderDocumentRect(
            tile.documentRect,
            tileBounds(state, tile, documentBounds),
            scaleBucket,
        )
        val key = buildTileKey(
            state = state,
            renderDocumentRect = renderDocumentRect,
            scaleBucket = scaleBucket,
            tileX = tile.tileX,
            tileY = tile.tileY,
            pageId = tile.pageId,
        )
        synchronized(cache) {
            if (cache.remove(key, "emptyTile") != null) {
                cacheMutationRevision += 1L
                recordCacheTrimResult(
                    cache.trimToSize(cache.maxSize(), reason = "emptyTileRemoved"),
                    reason = "emptyTileRemoved",
                )
            }
        }
    }

    private fun InkHistoryRenderState.publishHistoryTileCached(
        requestClass: HistoryRenderRequestClass,
        tile: HistoryRenderTile,
        scaleBucket: Float,
    ) {
        onHistoryTileCached?.invoke(
            HistoryTileCachedEvent(
                requestClass = requestClass,
                anchorGeneration = historyCoverageAnchorGeneration,
                sceneGeneration = sceneGeneration,
                contentRevision = contentRevision,
                noteId = noteId,
                branchId = activeBranchId,
                reuseContextSignature = historyCoverageReuseContextSignature,
                pageId = tile.pageId,
                scaleBucketBits = scaleBucket.toBits(),
                tileX = tile.tileX,
                tileY = tile.tileY,
                affectsCurrentPresentation = viewportRect?.let { viewport ->
                    RectF.intersects(viewport, tile.documentRect)
                } == true,
            ),
        )
    }

    private fun recordZoomGapRecoveryCacheResult(
        requestClass: HistoryRenderRequestClass,
        key: TileKey,
        snapshot: TileSnapshot,
        diagnostics: RenderPassDiagnostics,
    ) {
        if (requestClass != HistoryRenderRequestClass.ZoomGapRecovery) return
        val retained = synchronized(cache) { cache.get(key)?.bitmap === snapshot.bitmap }
        if (retained) {
            zoomGapRecoveryKeys += key
        } else {
            diagnostics.zoomGapRecoveryCacheRejectedCount += 1
            historyTileExperimentLog {
                "historyZoomGapCacheLifecycle: action=rejected reason=notRetainedAfterPut key=${tileKeySummary(key)} snapshot=${bitmapSummary(snapshot.bitmap)}"
            }
        }
    }

    private fun isTrackedZoomGapRecoverySnapshot(snapshot: TileSnapshot): Boolean = synchronized(cache) {
        cache.snapshot().entries.any { (key, cachedSnapshot) ->
            key in zoomGapRecoveryKeys && cachedSnapshot.bitmap === snapshot.bitmap
        }
    }

    /** Removes only recovery snapshots that are no longer owned by the current/pending presentation. */
    private fun cleanupExpiredZoomGapRecoverySnapshots(reason: String): Int {
        val protectedBitmaps = IdentityHashMap<Bitmap, Boolean>().apply {
            tilePresentationState.protectedSnapshots().forEach { snapshot ->
                if (!snapshot.bitmap.isRecycled) put(snapshot.bitmap, true)
            }
        }
        var cleanedCount = 0
        zoomGapRecoveryKeys.toList().forEach { key ->
            val snapshot = synchronized(cache) { cache.get(key) }
            when {
                snapshot == null -> zoomGapRecoveryKeys.remove(key)
                protectedBitmaps.containsKey(snapshot.bitmap) -> Unit
                else -> {
                    synchronized(cache) {
                        if (cache.remove(key, reason) != null) cleanedCount += 1
                    }
                }
            }
        }
        if (cleanedCount > 0) {
            historyTileExperimentLog {
                "historyZoomGapCacheLifecycle: action=cleanup reason=$reason cleaned=$cleanedCount remaining=${zoomGapRecoveryKeys.size}"
            }
        }
        return cleanedCount
    }

    private fun obtainTileBitmap(
        state: InkHistoryRenderState,
        tile: HistoryRenderTile,
        documentBounds: RectF,
        scaleBucket: Float,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        allowSynchronousRender: Boolean,
        allowFallbacks: Boolean = true,
        diagnostics: RenderPassDiagnostics,
        protectedSnapshots: ProtectedRenderPassSnapshots? = null,
        cacheTier: HistoryPrefetchTier = HistoryPrefetchTier.VisibleExact,
        requireDisplayQuality: Boolean = true,
        requestClass: HistoryRenderRequestClass = HistoryRenderRequestClass.OtherPrefetch,
        allowZoomGapRasterization: Boolean = false,
        notifyCacheMissDeferred: Boolean = true,
    ): ObtainedTileSnapshot? {
        val liveViewportScale = state.viewportTransform.safeScale
        val synchronousRenderAllowed = allowSynchronousRender &&
            (allowZoomGapRasterization || !state.shouldSuppressNewHistoryTileRenders()) &&
            (!requireDisplayQuality || displayQualityPolicy.isVisibleDensityQualified(scaleBucket, liveViewportScale))
        val renderDocumentRect = paddedRenderDocumentRect(tile.documentRect, tileBounds(state, tile, documentBounds), scaleBucket)
        val key = buildTileKey(state, renderDocumentRect, scaleBucket, tile.tileX, tile.tileY, tile.pageId)
        val recoveryKey = synchronized(cache) { key in zoomGapRecoveryKeys }
        val protectedExactSnapshot = protectedSnapshots?.snapshotsByKey?.get(key)
            ?.takeUnless { it.bitmap.isRecycled || recoveryKey }
        val cachedExactSnapshot = synchronized(cache) { cache.get(key) }
            ?.takeUnless { it.bitmap.isRecycled || recoveryKey }
        val exactSnapshots = listOfNotNull(protectedExactSnapshot, cachedExactSnapshot)
            .distinctBy { it.bitmap }
        var staleExactSnapshot: TileSnapshot? = null
        val exactCandidates = exactSnapshots.mapNotNull { snapshot ->
            if (!isSnapshotCurrentForTile(state, tile, scaleBucket, snapshot)) {
                staleExactSnapshot = snapshot
                null
            } else {
                HistoryTileDisplayQualityPolicy.Candidate(
                    value = snapshot,
                    scaleBucket = snapshot.scaleBucket,
                    currentForTile = true,
                )
            }
        }
        val selectedExactCandidate = if (requireDisplayQuality) {
            displayQualityPolicy.selectCandidate(
                candidates = exactCandidates,
                targetScaleBucket = scaleBucket,
                liveViewportScale = liveViewportScale,
            )
        } else {
            exactCandidates.firstOrNull()
        }
        if (selectedExactCandidate != null) {
            val selectedSnapshot = selectedExactCandidate.value
            if (requireDisplayQuality && !displayQualityPolicy.isHighQuality(selectedSnapshot.scaleBucket, liveViewportScale)) {
                val candidateScan = collectTileDisplayCandidates(
                    state = state,
                    tile = tile,
                    protectedSnapshots = protectedSnapshots,
                )
                recordRejectedDisplayCandidates(diagnostics, candidateScan)
                val bestVisibleCandidate = displayQualityPolicy.selectCandidate(
                    candidates = candidateScan.candidates,
                    targetScaleBucket = scaleBucket,
                    liveViewportScale = liveViewportScale,
                )
                if (bestVisibleCandidate != null && bestVisibleCandidate.value.bitmap !== selectedSnapshot.bitmap) {
                    val betterSnapshot = bestVisibleCandidate.value
                    historyTileExperimentLog {
                        "historyTileQualityDowngrade: frame=${state.historyFrameId} action=blocked reason=higherEffectiveQualityExactAlternative ${tileSummary(tile)} selectedBucket=${selectedSnapshot.scaleBucket} betterBucket=${betterSnapshot.scaleBucket} liveViewportScale=$liveViewportScale"
                    }
                    return ObtainedTileSnapshot(
                        snapshot = betterSnapshot,
                        currentForRequestedKey = false,
                        displayPath = HistoryTileDisplayPath.CurrentScaleFallback,
                        publishedBitmapScope = "currentRevisionCache",
                        exactCandidateEligible = !isTrackedZoomGapRecoverySnapshot(betterSnapshot),
                    )
                }
            }
            if (cacheTier == HistoryPrefetchTier.VisibleExact) {
                synchronized(cache) {
                    cache.promoteTier(key, HistoryPrefetchTier.VisibleExact)
                }
            }
            diagnostics.exactHitCount += 1
            logHistoryTile("frame=${state.historyFrameId} historyTile: exactHit ${tileSummary(tile)} revision=${selectedSnapshot.contentRevision}")
            historyTileExperimentLog {
                "historyTileCacheHit: frame=${state.historyFrameId} path=ExactCurrent ${tileSummary(tile)} key=${tileKeySummary(key)} bitmap=${bitmapSummary(selectedSnapshot.bitmap)} bitmapFp=${bitmapFingerprint(selectedSnapshot.bitmap)} snapshotRevision=${selectedSnapshot.contentRevision} stateRevision=${state.contentRevision} effectiveDensity=${displayQualityPolicy.effectiveDensity(selectedSnapshot.scaleBucket, liveViewportScale)}"
            }
            return ObtainedTileSnapshot(
                snapshot = selectedSnapshot,
                currentForRequestedKey = true,
                displayPath = HistoryTileDisplayPath.ExactCurrent,
                publishedBitmapScope = "cache",
            )
        }
        val displayCandidateScan by lazy {
            collectTileDisplayCandidates(
                state = state,
                tile = tile,
                protectedSnapshots = protectedSnapshots,
            ).also { recordRejectedDisplayCandidates(diagnostics, it) }
        }
        if (allowFallbacks) {
            val requestedQualityCandidates = displayCandidateScan.candidates.filter { candidate ->
                displayQualityPolicy.meetsRequestedBitmapQuality(candidate.scaleBucket, scaleBucket)
            }
            val selectedRequestedQualityCandidate = if (requireDisplayQuality) {
                displayQualityPolicy.selectCandidate(
                    candidates = requestedQualityCandidates,
                    targetScaleBucket = scaleBucket,
                    liveViewportScale = liveViewportScale,
                )
            } else {
                requestedQualityCandidates.maxByOrNull { it.scaleBucket }
            }
            selectedRequestedQualityCandidate?.let { candidate ->
                val snapshot = candidate.value
                historyTileExperimentLog {
                    "historyTileCandidateReuse: frame=${state.historyFrameId} path=requestedQualityCandidate ${tileSummary(tile)} requestedScaleBucket=$scaleBucket candidateScaleBucket=${snapshot.scaleBucket} liveViewportScale=$liveViewportScale bitmap=${bitmapSummary(snapshot.bitmap)} bitmapFp=${bitmapFingerprint(snapshot.bitmap)} snapshotRevision=${snapshot.contentRevision} stateRevision=${state.contentRevision}"
                }
                return ObtainedTileSnapshot(
                    snapshot = snapshot,
                    currentForRequestedKey = false,
                    displayPath = HistoryTileDisplayPath.CurrentScaleFallback,
                    publishedBitmapScope = "currentRevisionCache",
                    exactCandidateEligible = !isTrackedZoomGapRecoverySnapshot(snapshot),
                )
            }
        }
        if (!synchronousRenderAllowed) {
            val candidateScan = displayCandidateScan
            val selectedCachedCandidate = displayQualityPolicy.selectCandidate(
                candidates = candidateScan.candidates,
                targetScaleBucket = scaleBucket,
                liveViewportScale = liveViewportScale,
            )
            if (notifyCacheMissDeferred && state.deferCacheMisses) {
                state.onCacheMissDeferred?.invoke()
            }
            if (allowFallbacks) {
                selectedCachedCandidate?.let { fallbackCandidate ->
                    val fallbackSnapshot = fallbackCandidate.value
                    historyTileExperimentLog {
                        "historyTileFallbackDraw: frame=${state.historyFrameId} path=CurrentScaleFallback requestedScaleBucket=$scaleBucket fallbackScaleBucket=${fallbackSnapshot.scaleBucket} liveViewportScale=$liveViewportScale effectiveDensity=${displayQualityPolicy.effectiveDensity(fallbackSnapshot.scaleBucket, liveViewportScale)} ${tileSummary(tile)} fallbackTile=(${fallbackSnapshot.tileX},${fallbackSnapshot.tileY}) fallbackCore=${fallbackSnapshot.coreDocumentRect} bitmap=${bitmapSummary(fallbackSnapshot.bitmap)} bitmapFp=${bitmapFingerprint(fallbackSnapshot.bitmap)} snapshotRevision=${fallbackSnapshot.contentRevision} stateRevision=${state.contentRevision}"
                    }
                    if (notifyCacheMissDeferred && !state.deferCacheMisses) {
                        state.onCacheMissDeferred?.invoke()
                    }
                    return ObtainedTileSnapshot(
                        snapshot = fallbackSnapshot,
                        currentForRequestedKey = false,
                        displayPath = HistoryTileDisplayPath.CurrentScaleFallback,
                        publishedBitmapScope = "currentRevisionCache",
                        exactCandidateEligible = !isTrackedZoomGapRecoverySnapshot(fallbackSnapshot),
                    )
                }
            } else {
                historyTileExperimentLog {
                    "historyTileFallbackDisabled: frame=${state.historyFrameId} ${tileSummary(tile)} renderScaleBucket=$scaleBucket allowSyncRequested=$allowSynchronousRender allowSyncEffective=$synchronousRenderAllowed"
                }
            }
            if (notifyCacheMissDeferred && !state.deferCacheMisses) {
                state.onCacheMissDeferred?.invoke()
            }
            diagnostics.cacheMissSkipCount += 1
            logHistoryTile(
                "frame=${state.historyFrameId} historyTile: cacheMissSkip ${tileSummary(tile)} stateRevision=${state.contentRevision} renderScaleBucket=$scaleBucket interacting=${state.isInteracting} interaction=${state.viewportInteraction} fastScroll=${state.isFastScrolling} zoomOut=${state.pdfZoomingOutActive} scaleUnsettled=${state.viewportScaleUnsettled} deferCacheMisses=${state.deferCacheMisses} allowSyncRequested=$allowSynchronousRender allowSyncEffective=$synchronousRenderAllowed"
            )
            historyTileExperimentLog {
                "historyTileCacheMiss: frame=${state.historyFrameId} path=cacheMissSkip ${tileSummary(tile)} key=${tileKeySummary(key)} stateRevision=${state.contentRevision} renderScaleBucket=$scaleBucket interacting=${state.isInteracting} interaction=${state.viewportInteraction} fastScroll=${state.isFastScrolling} zoomOut=${state.pdfZoomingOutActive} scaleUnsettled=${state.viewportScaleUnsettled} deferCacheMisses=${state.deferCacheMisses} allowSyncRequested=$allowSynchronousRender allowSyncEffective=$synchronousRenderAllowed"
            }
            return null
        }

        if (staleExactSnapshot != null) {
            diagnostics.staleResultCount += 1
            diagnostics.visibleStaleRejectedTileCount += 1
        }

        val cacheAdmission = if (cacheTier != HistoryPrefetchTier.VisibleExact) {
            synchronized(cache) {
                cache.admit(
                    key = key,
                    incomingSizeKb = estimateTileSnapshotSizeKb(renderDocumentRect, scaleBucket),
                    tier = cacheTier,
                )
            }
        } else {
            null
        }
        if (cacheAdmission?.accepted == false) {
            prefetchAdmissionRejectedCount += 1L
            if (cacheTier == HistoryPrefetchTier.ZoomOutCoverage) {
                zoomOutCoverageAdmissionBlocked = true
            }
            historyTileExperimentLog {
                "historyTilePrefetchAdmission: frame=${state.historyFrameId} action=rejected tier=${cacheTier.label} incomingKb=${cacheAdmission.incomingSizeKb} requiredEvictionKb=${cacheAdmission.requiredEvictionKb} ${tileSummary(tile)} key=${tileKeySummary(key)} cacheSizeKb=${cache.size()}/${cache.maxSize()}"
            }
            return null
        }

        staleExactSnapshot?.let { snapshot ->
            tryAppendToSnapshot(
                state = state,
                tile = tile,
                renderDocumentRect = renderDocumentRect,
                scaleBucket = scaleBucket,
                snapshot = snapshot,
            )?.let { updatedSnapshot ->
                var replacedSnapshot: TileSnapshot? = null
                synchronized(cache) {
                    val putResult = cache.put(
                        key = key,
                        snapshot = updatedSnapshot.snapshot,
                        tier = cacheTier,
                        admission = cacheAdmission,
                        trimToBudget = requestClass != HistoryRenderRequestClass.ZoomGapRecovery,
                    )
                    replacedSnapshot = putResult.replacedSnapshot
                    recordCacheTrimResult(
                        result = putResult.trimResult,
                        reason = "put:${cacheTier.label}",
                        releasePreviousProtection = requestClass != HistoryRenderRequestClass.ZoomGapRecovery,
                    )
                    cacheMutationRevision += 1L
                }
                recordZoomGapRecoveryCacheResult(requestClass, key, updatedSnapshot.snapshot, diagnostics)
                historyTileExperimentLog {
                    "historyTileCachePut: frame=${state.historyFrameId} path=${updatedSnapshot.mode} ${tileSummary(tile)} key=${tileKeySummary(key)} old=${replacedSnapshot?.bitmap?.let(::bitmapSummary) ?: "none"} oldFp=${bitmapFingerprintOrNone(replacedSnapshot?.bitmap)} new=${bitmapSummary(updatedSnapshot.snapshot.bitmap)} newFp=${bitmapFingerprint(updatedSnapshot.snapshot.bitmap)} snapshotRevision=${updatedSnapshot.snapshot.contentRevision} stateRevision=${state.contentRevision} tier=${cacheTier.label}"
                }
                state.historyTileInvalidation?.onTileRendered(
                    pageId = tile.pageId,
                    tileX = tile.tileX,
                    tileY = tile.tileY,
                    tileDocumentRect = tile.documentRect,
                    scaleBucket = scaleBucket,
                    renderedContentRevision = state.contentRevision,
                )
                state.publishHistoryTileCached(
                    requestClass = requestClass,
                    tile = tile,
                    scaleBucket = scaleBucket,
                )
                logHistoryTile(
                    "frame=${state.historyFrameId} historyTile: ${updatedSnapshot.mode} ${tileSummary(tile)} revision=${updatedSnapshot.snapshot.contentRevision} renderedStrokeCount=${updatedSnapshot.snapshot.renderedStrokeIds.size}"
                )
                diagnostics.renderedCurrentCount += 1
                return ObtainedTileSnapshot(
                    snapshot = updatedSnapshot.snapshot,
                    currentForRequestedKey = true,
                    displayPath = HistoryTileDisplayPath.RenderedCurrent,
                    publishedBitmapScope = "requestedKey",
                )
            }
        }

        val tileSnapshot = renderTileBitmap(state, tile, renderDocumentRect, scaleBucket, key, strokeDrawer)
        var replacedSnapshot: TileSnapshot? = null
        synchronized(cache) {
            val putResult = cache.put(
                key = key,
                snapshot = tileSnapshot,
                tier = cacheTier,
                admission = cacheAdmission,
                trimToBudget = requestClass != HistoryRenderRequestClass.ZoomGapRecovery,
            )
            replacedSnapshot = putResult.replacedSnapshot
            recordCacheTrimResult(
                result = putResult.trimResult,
                reason = "put:${cacheTier.label}",
                releasePreviousProtection = requestClass != HistoryRenderRequestClass.ZoomGapRecovery,
            )
            cacheMutationRevision += 1L
        }
        recordZoomGapRecoveryCacheResult(requestClass, key, tileSnapshot, diagnostics)
        historyTileExperimentLog {
            "historyTileCachePut: frame=${state.historyFrameId} path=renderedCurrent ${tileSummary(tile)} key=${tileKeySummary(key)} old=${replacedSnapshot?.bitmap?.let(::bitmapSummary) ?: "none"} oldFp=${bitmapFingerprintOrNone(replacedSnapshot?.bitmap)} new=${bitmapSummary(tileSnapshot.bitmap)} newFp=${bitmapFingerprint(tileSnapshot.bitmap)} snapshotRevision=${tileSnapshot.contentRevision} stateRevision=${state.contentRevision} tier=${cacheTier.label} cacheSizeKb=${cache.size()}/${cache.maxSize()} cacheByScale=${cacheScaleSummary()} cacheByTier=${cacheTierSummary()} cacheBytesByTier=${cacheTierBytesSummary()}"
        }
        state.historyTileInvalidation?.onTileRendered(
            pageId = tile.pageId,
            tileX = tile.tileX,
            tileY = tile.tileY,
            tileDocumentRect = tile.documentRect,
            scaleBucket = scaleBucket,
            renderedContentRevision = state.contentRevision,
        )
        state.publishHistoryTileCached(
            requestClass = requestClass,
            tile = tile,
            scaleBucket = scaleBucket,
        )
        logHistoryTile(
            "frame=${state.historyFrameId} historyTile: renderedCurrent ${tileSummary(tile)} revision=${tileSnapshot.contentRevision} renderedStrokeCount=${tileSnapshot.renderedStrokeIds.size}"
        )
        diagnostics.renderedCurrentCount += 1
        return ObtainedTileSnapshot(
            snapshot = tileSnapshot,
            currentForRequestedKey = true,
            displayPath = HistoryTileDisplayPath.RenderedCurrent,
            publishedBitmapScope = "requestedKey",
        )
    }

    private fun collectTileDisplayCandidates(
        state: InkHistoryRenderState,
        tile: HistoryRenderTile,
        protectedSnapshots: ProtectedRenderPassSnapshots?,
    ): TileDisplayCandidateScan {
        val (documentWidthPx, documentHeightPx) = resolveTileDocumentDimensions(state, tile.documentRect)
        val reuseContextKey = buildTileReuseContextKey(
            state = state,
            documentWidthPx = documentWidthPx,
            documentHeightPx = documentHeightPx,
        )
        val snapshots = synchronized(cache) {
            buildList {
                addAll(cache.snapshot().values)
                protectedSnapshots?.snapshotsByKey?.values?.forEach { protectedSnapshot ->
                    if (none { it.bitmap === protectedSnapshot.bitmap }) add(protectedSnapshot)
                }
            }
        }
        var rejectedStaleSnapshot = false
        var rejectedBelowDensitySnapshot = false
        val candidates = snapshots.mapNotNull { snapshot ->
            if (snapshot.bitmap.isRecycled ||
                snapshot.reuseContextKey != reuseContextKey ||
                snapshot.pageId != tile.pageId ||
                !containsDocumentRect(snapshot.coreDocumentRect, tile.documentRect)
            ) {
                return@mapNotNull null
            }
            if (!isSnapshotCurrentForReuse(state, snapshot) || requiresAppendRevisionUpgrade(state, snapshot)) {
                rejectedStaleSnapshot = true
                return@mapNotNull null
            }
            if (!displayQualityPolicy.isVisibleDensityQualified(snapshot.scaleBucket, state.viewportTransform.safeScale)) {
                rejectedBelowDensitySnapshot = true
            }
            HistoryTileDisplayQualityPolicy.Candidate(
                value = snapshot,
                scaleBucket = snapshot.scaleBucket,
                currentForTile = true,
            )
        }
        return TileDisplayCandidateScan(
            candidates = candidates,
            rejectedStaleSnapshot = rejectedStaleSnapshot,
            rejectedBelowDensitySnapshot = rejectedBelowDensitySnapshot,
        )
    }

    private fun recordRejectedDisplayCandidates(
        diagnostics: RenderPassDiagnostics,
        scan: TileDisplayCandidateScan,
    ) {
        if (scan.rejectedStaleSnapshot) {
            diagnostics.staleResultCount += 1
            diagnostics.visibleStaleRejectedTileCount += 1
        }
        if (scan.rejectedBelowDensitySnapshot) {
            diagnostics.visibleBelowDensityTileCount += 1
        }
    }

    private fun recordVisibleEffectiveDensity(
        diagnostics: RenderPassDiagnostics,
        snapshotScaleBucket: Float,
        liveViewportScale: Float,
    ) {
        val density = displayQualityPolicy.effectiveDensity(snapshotScaleBucket, liveViewportScale)
        diagnostics.minimumVisibleEffectiveDensity = diagnostics.minimumVisibleEffectiveDensity
            ?.coerceAtMost(density)
            ?: density
        if (!displayQualityPolicy.isVisibleDensityQualified(snapshotScaleBucket, liveViewportScale)) {
            diagnostics.belowVisibleDensityFloorCount += 1
        }
    }

    private fun lowerFallbackScaleBuckets(requestedScaleBucket: Float): List<Float> {
        return HistoryTilePrefetchPolicy.lowerFallbackScaleBuckets(requestedScaleBucket, ::bucketScale)
    }

    private fun containsDocumentRect(container: RectF, contained: RectF): Boolean {
        return container.left <= contained.left + 0.001f &&
            container.top <= contained.top + 0.001f &&
            container.right >= contained.right - 0.001f &&
            container.bottom >= contained.bottom - 0.001f
    }

    private fun distanceSquaredBetweenCenters(left: RectF, right: RectF): Float {
        val dx = left.centerX() - right.centerX()
        val dy = left.centerY() - right.centerY()
        return dx * dx + dy * dy
    }

    private fun tryAppendToSnapshot(
        state: InkHistoryRenderState,
        tile: HistoryRenderTile,
        renderDocumentRect: RectF,
        scaleBucket: Float,
        snapshot: TileSnapshot,
    ): TileSnapshotUpdate? {
        val appendMutation = state.historyTileAppendMutation ?: return null
        if (appendMutation.targetContentRevision != state.contentRevision) {
            return null
        }
        if (snapshot.contentRevision != appendMutation.baseContentRevision ||
            appendMutation.baseContentRevision >= appendMutation.targetContentRevision
        ) {
            return null
        }
        val tileStrokeAppender = delegate as? TileLocalStrokeAppender ?: return null
        val candidateStrokes = appendMutation.addedStrokes.filterTo(ArrayList()) { stroke ->
            stroke.id !in snapshot.renderedStrokeIds && strokeIntersectsTile(stroke, renderDocumentRect, resolvePageRect(state, stroke))
        }
        val scratchBitmap = scratchBitmapPool.obtain(
            snapshot.bitmap.width,
            snapshot.bitmap.height,
            snapshot.bitmap.config ?: Bitmap.Config.ARGB_8888,
        )
        try {
            copyBitmap(source = snapshot.bitmap, target = scratchBitmap)
            val snapshotCanvas = Canvas(scratchBitmap)
            val renderedStrokeIds = if (candidateStrokes.isEmpty()) {
                emptySet()
            } else {
                tileStrokeAppender.appendTileLocalStrokes(
                    canvas = snapshotCanvas,
                    state = state.copy(
                        renderPageBackgrounds = false,
                        onCacheMissDeferred = null,
                        onRenderedStrokeIds = null,
                    ),
                    renderDocumentRect = renderDocumentRect,
                    tileOriginDocumentX = renderDocumentRect.left.toDouble(),
                    tileOriginDocumentY = renderDocumentRect.top.toDouble(),
                    scaleBucket = scaleBucket,
                    strokes = candidateStrokes,
                )
            }
            clearBitmapOutsideCoreSourceRect(
                canvas = snapshotCanvas,
                bitmap = scratchBitmap,
                coreSourceRect = coreSourceRect(tile.documentRect, renderDocumentRect, scratchBitmap),
            )
            if (historyTileExperimentLogsEnabled) {
                drawHistoryTileBitmapWatermark(
                    canvas = snapshotCanvas,
                    coreSourceRect = coreSourceRect(tile.documentRect, renderDocumentRect, scratchBitmap),
                    tile = tile,
                    contentRevision = state.contentRevision,
                    pathTag = "A",
                )
            }
            val mode = when {
                candidateStrokes.isEmpty() -> "appendAdvanceRevision"
                renderedStrokeIds.isEmpty() -> "appendNoVisibleStroke"
                else -> "appendApplied"
            }
            val publishedBitmap = publishBitmapForDisplay(
                source = scratchBitmap,
                traceContext = "frame=${state.historyFrameId} path=$mode ${tileSummary(tile)} priorBitmap=${bitmapSummary(snapshot.bitmap)} candidateStrokeCount=${candidateStrokes.size} renderedStrokeCount=${renderedStrokeIds.size}",
            )
            historyTileExperimentLog {
                "historyTileAppend: frame=${state.historyFrameId} path=$mode ${tileSummary(tile)} sourceBitmap=${bitmapSummary(snapshot.bitmap)} sourceFp=${bitmapFingerprint(snapshot.bitmap)} publishedBitmap=${bitmapSummary(publishedBitmap)} publishedFp=${bitmapFingerprint(publishedBitmap)} snapshotRevision=${snapshot.contentRevision} stateRevision=${state.contentRevision} candidateStrokeCount=${candidateStrokes.size} renderedStrokeCount=${renderedStrokeIds.size}"
            }
            return TileSnapshotUpdate(
                snapshot = snapshot.copy(
                    bitmap = publishedBitmap,
                    renderedStrokeIds = snapshot.renderedStrokeIds + renderedStrokeIds,
                    contentRevision = state.contentRevision,
                    sceneGeneration = state.sceneGeneration,
                ),
                mode = mode,
            )
        } finally {
            scratchBitmapPool.recycle(scratchBitmap)
        }
    }

    private fun isSnapshotCurrentForTile(
        state: InkHistoryRenderState,
        tile: HistoryRenderTile,
        scaleBucket: Float,
        snapshot: TileSnapshot,
    ): Boolean {
        if (snapshot.bitmap.isRecycled || snapshot.reuseContextKey != tileReuseContextKey(state, tile.documentRect)) {
            return false
        }
        if (requiresAppendRevisionUpgrade(state, snapshot)) {
            return false
        }
        val invalidation = state.historyTileInvalidation
        return if (invalidation != null) {
            !invalidation.isTileDirty(
                pageId = tile.pageId,
                tileX = tile.tileX,
                tileY = tile.tileY,
                tileDocumentRect = tile.documentRect,
                scaleBucket = scaleBucket,
                snapshotContentRevision = snapshot.contentRevision,
            )
        } else {
            snapshot.contentRevision == state.contentRevision ||
                snapshot.contentRevision == appendPresentationTransition(state)?.baseContentRevision
        }
    }

    private fun shouldRenderPriorityTile(state: InkHistoryRenderState, tileStrokeIds: Set<Int>): Boolean {
        val appendMutation = state.historyTileAppendMutation ?: return false
        if (state.viewportInteraction != HistoryViewportInteraction.Settled ||
            state.isInteracting || state.isFastScrolling || state.pdfZoomingOutActive || state.viewportScaleUnsettled
        ) {
            return false
        }
        return appendMutation.addedStrokes.any { it.id in tileStrokeIds }
    }

    private fun shouldRenderViewportCatchUpTile(state: InkHistoryRenderState): Boolean {
        if (state.deferCacheMisses || state.isFastScrolling || state.shouldSuppressNewHistoryTileRenders()) {
            return false
        }
        return state.viewportInteraction == HistoryViewportInteraction.Settled &&
            !state.isInteracting && !state.pdfZoomingOutActive && !state.viewportScaleUnsettled
    }

    private fun selectViewportCatchUpPriorityTiles(
        state: InkHistoryRenderState,
        visibleTiles: List<HistoryRenderTile>,
        visibleBounds: RectF,
        documentBounds: RectF,
        scaleBucket: Float,
        reusableCoverageAtRequestedQualityTileCoordinates: Set<Triple<Long, Int, Int>> = emptySet(),
        allowDeferredCatchUp: Boolean = false,
    ): ViewportCatchUpPriorityPlan {
        if (state.shouldSuppressNewHistoryTileRenders() ||
            (state.deferCacheMisses && !allowDeferredCatchUp) ||
            state.isInteracting ||
            state.isFastScrolling ||
            visibleTiles.isEmpty()
        ) {
            return ViewportCatchUpPriorityPlan(
                tileCoordinates = emptySet(),
                synchronousTileBudget = 0,
            )
        }
        val missCandidates = visibleTiles.filterNot { tile ->
            hasExactCurrentTileSnapshot(
                state = state,
                tile = tile,
                documentBounds = documentBounds,
                scaleBucket = scaleBucket,
            ) || tile.coordinate() in reusableCoverageAtRequestedQualityTileCoordinates
        }
        if (missCandidates.isEmpty()) {
            return ViewportCatchUpPriorityPlan(
                tileCoordinates = emptySet(),
                synchronousTileBudget = 0,
            )
        }
        val visiblePriorityTiles = rankViewportCatchUpPriorityTiles(
            visibleTiles = missCandidates,
            bounds = visibleBounds,
        ).take(
            if (allowDeferredCatchUp) {
                HistoryTileRasterPolicy.resolve(state.copy(deferCacheMisses = false)).maxTiles
            } else {
                HistoryTileRasterPolicy.resolve(state).maxTiles
            },
        )
        return ViewportCatchUpPriorityPlan(
            tileCoordinates = visiblePriorityTiles.mapTo(linkedSetOf()) { it.coordinate() },
            synchronousTileBudget = visiblePriorityTiles.size,
        )
    }

    private fun rankViewportCatchUpPriorityTiles(
        visibleTiles: List<HistoryRenderTile>,
        bounds: RectF,
    ): List<HistoryRenderTile> {
        if (visibleTiles.size <= 1) {
            return visibleTiles
        }

        val edgePriorityIndexByCoordinate = viewportCatchUpEdgePriorityTiles(visibleTiles)
            .mapIndexed { index, tile -> tile.coordinate() to index }
            .toMap()
        return visibleTiles.sortedWith(
            compareByDescending<HistoryRenderTile> {
                visibleIntersectionArea(
                    screenRect = it.screenRect,
                    visibleBounds = bounds,
                )
            }
                .thenBy { edgePriorityIndexByCoordinate[it.coordinate()] ?: Int.MAX_VALUE }
                .thenBy { it.tileX }
                .thenBy { it.tileY }
        )
    }

    private fun prefetchVisibleHighTiles(
        state: InkHistoryRenderState,
        visibleTiles: List<HistoryRenderTile>,
        visibleBounds: RectF,
        documentBounds: RectF,
        scaleBucket: Float,
        sliceDeadlineMs: Long,
    ): PrefetchTierResult {
        val tierStartMs = SystemClock.uptimeMillis()
        val tierCacheBeforeKb = cache.size()
        val rankedVisibleTargets = rankViewportCatchUpPriorityTiles(
            visibleTiles = visibleTiles.filter { tile -> shouldPrefetchHistoryTile(state, tile) },
            bounds = visibleBounds,
        ).take(MAX_VISIBLE_HIGH_PREFETCH_TARGET_TILES)
        val missingTargets = rankedVisibleTargets.filterNot { tile ->
            hasExactCurrentTileSnapshot(
                state = state,
                tile = tile,
                documentBounds = documentBounds,
                scaleBucket = scaleBucket,
            )
        }
        var selected = 0
        var obtainedCount = 0
        var renderedCount = 0
        for (tile in missingTargets.take(MAX_VISIBLE_HIGH_PREFETCH_SLICE_TILES)) {
            if (isIdlePrefetchSliceExpired(sliceDeadlineMs)) {
                break
            }
            debugHistoryTileLog {
                "historyTilePrefetch: frame=${state.historyFrameId} ${tileSummary(tile)}"
            }
            val obtained = obtainTileBitmap(
                state = state,
                tile = tile,
                documentBounds = documentBounds,
                scaleBucket = scaleBucket,
                strokeDrawer = null,
                allowSynchronousRender = true,
                diagnostics = RenderPassDiagnostics(),
                cacheTier = HistoryPrefetchTier.VisibleExact,
                requireDisplayQuality = false,
            )
            selected += 1
            if (obtained != null) {
                obtainedCount += 1
                if (obtained.displayPath == HistoryTileDisplayPath.RenderedCurrent) {
                    renderedCount += 1
                }
            }
        }
        val pending = missingTargets.size > selected
        val timeExpired = isIdlePrefetchSliceExpired(sliceDeadlineMs)
        historyTileExperimentLog {
            "historyTileVisiblePrefetchSummary: frame=${state.historyFrameId} scaleBucket=$scaleBucket visible=${visibleTiles.size} target=${rankedVisibleTargets.size} missingTargets=${missingTargets.size} selected=$selected obtained=$obtainedCount rendered=$renderedCount budget=$MAX_VISIBLE_HIGH_PREFETCH_TARGET_TILES sliceBudget=$MAX_VISIBLE_HIGH_PREFETCH_SLICE_TILES pending=$pending timeExpired=$timeExpired durationMs=${SystemClock.uptimeMillis() - tierStartMs} cacheBeforeKb=$tierCacheBeforeKb cacheAfterKb=${cache.size()} cacheMaxKb=${cache.maxSize()} cacheByTier=${cacheTierSummary()} cacheBytesByTier=${cacheTierBytesSummary()}"
        }
        return PrefetchTierResult(
            selected = selected,
            obtained = obtainedCount,
            rendered = renderedCount,
            pending = pending,
            timeExpired = timeExpired,
        )
    }

    private fun prefetchSliceTileBudget(tier: HistoryPrefetchTier): Int {
        return when (tier) {
            HistoryPrefetchTier.SamePageFallback -> SAME_PAGE_FALLBACK_PREFETCH_SLICE_TILES
            HistoryPrefetchTier.CurrentPageHigh,
            HistoryPrefetchTier.ZoomSafetyHigh,
            HistoryPrefetchTier.DirectionalHigh -> NEARBY_HIGH_PREFETCH_SLICE_TILES
            HistoryPrefetchTier.IdleFallback,
            HistoryPrefetchTier.AdjacentCoverage -> ADJACENT_MEDIUM_PREFETCH_SLICE_TILES
            HistoryPrefetchTier.VisibleExact,
            HistoryPrefetchTier.CurrentScaleCoverage,
            HistoryPrefetchTier.ZoomOutCoverage,
            HistoryPrefetchTier.ProjectedLandingExact,
            HistoryPrefetchTier.CurrentPresentation -> MAX_VISIBLE_HIGH_PREFETCH_SLICE_TILES
            HistoryPrefetchTier.FarLow -> ADJACENT_MEDIUM_PREFETCH_SLICE_TILES
        }
    }

    private fun isIdlePrefetchSliceExpired(sliceDeadlineMs: Long): Boolean {
        return SystemClock.uptimeMillis() >= sliceDeadlineMs
    }

    private fun prefetchCoverageTiers(
        scaleBucket: Float,
        stableScaleBucket: Float,
        @Suppress("UNUSED_PARAMETER") viewportScale: Float,
    ): List<PrefetchCoverageTier> {
        val tiers = ArrayList<PrefetchCoverageTier>(5)
        val fallbackScaleBuckets = zoomOutFallbackPrefetchScaleBuckets(stableScaleBucket)
        tiers += PrefetchCoverageTier(
            tier = HistoryPrefetchTier.CurrentPageHigh,
            overscanMultiplier = VIEWPORT_CATCH_UP_SCREEN_OVERSCAN_MULTIPLIER,
            synchronousTileBudget = MAX_NEARBY_VIEWPORT_CATCH_UP_SYNCHRONOUS_TILES,
            scaleBuckets = listOf(scaleBucket),
            innerOverscanMultiplier = 0f,
        )
        val lowerScaleBuckets = lowerFallbackScaleBuckets(scaleBucket)
        lowerScaleBuckets.firstOrNull()?.let { mediumScaleBucket ->
            tiers += PrefetchCoverageTier(
                tier = HistoryPrefetchTier.IdleFallback,
                overscanMultiplier = PREFETCH_ADJACENT_MEDIUM_SCREEN_OVERSCAN_MULTIPLIER,
                synchronousTileBudget = MAX_ADJACENT_MEDIUM_PREFETCH_SYNCHRONOUS_TILES,
                scaleBuckets = listOf(mediumScaleBucket),
                innerOverscanMultiplier = VIEWPORT_CATCH_UP_SCREEN_OVERSCAN_MULTIPLIER,
            )
        }
        lowerScaleBuckets.lastOrNull()
            ?.takeIf { it < (lowerScaleBuckets.firstOrNull() ?: scaleBucket) - 0.0001f }
            ?.let { lowScaleBucket ->
                tiers += PrefetchCoverageTier(
                    tier = HistoryPrefetchTier.FarLow,
                    overscanMultiplier = PREFETCH_FAR_LOW_SCREEN_OVERSCAN_MULTIPLIER,
                    synchronousTileBudget = MAX_FAR_LOW_PREFETCH_SYNCHRONOUS_TILES,
                    scaleBuckets = listOf(lowScaleBucket),
                    innerOverscanMultiplier = PREFETCH_ADJACENT_MEDIUM_SCREEN_OVERSCAN_MULTIPLIER,
                )
            }
        if (fallbackScaleBuckets.isNotEmpty()) {
            tiers += PrefetchCoverageTier(
                tier = HistoryPrefetchTier.SamePageFallback,
                overscanMultiplier = SAME_PAGE_FALLBACK_SCREEN_OVERSCAN_MULTIPLIER,
                synchronousTileBudget = MAX_SAME_PAGE_FALLBACK_PREFETCH_SYNCHRONOUS_TILES,
                scaleBuckets = fallbackScaleBuckets,
                restrictToVisiblePages = true,
            )
        }
        return tiers
    }

    internal fun zoomOutFallbackPrefetchScaleBuckets(stableScaleBucket: Float): List<Float> {
        return HistoryTilePrefetchPolicy.zoomOutFallbackScaleBuckets(
            stableScaleBucket,
            scaleBucketStep,
            ::bucketScale,
        )
    }

    private fun prefetchExpandedViewportTiles(
        state: InkHistoryRenderState,
        visibleDocumentRect: RectF,
        visibleBounds: RectF,
        documentBounds: RectF,
        scaleBucket: Float,
        prefetchedTileCoordinates: MutableSet<PrefetchedTileId>,
        tier: PrefetchCoverageTier,
        sliceDeadlineMs: Long,
    ): PrefetchTierResult {
        if (cache.size() > cache.maxSize()) {
            nonVisiblePrefetchSuppressedByOverflow = true
            return PrefetchTierResult(selected = 0, obtained = 0, rendered = 0, pending = false, timeExpired = false)
        }
        val expandedDocumentRect = expandVisibleDocumentRectForOverscan(
            visibleDocumentRect = visibleDocumentRect,
            documentBounds = documentBounds,
            viewportTransform = state.viewportTransform,
            visibleBounds = visibleBounds,
            overscanMultiplier = tier.overscanMultiplier,
        )
        if (expandedDocumentRect == visibleDocumentRect) {
            debugHistoryTileLog {
                "historyTilePrefetchTierSkip: frame=${state.historyFrameId} tier=${tier.tier.label} reason=no_document_expansion scaleBucket=$scaleBucket visibleRange=${visibleDocumentRect} overscan=${tier.overscanMultiplier}"
            }
            return PrefetchTierResult(selected = 0, obtained = 0, rendered = 0, pending = false, timeExpired = false)
        }
        val expandedBounds = expandVisibleBoundsForOverscan(
            visibleBounds = visibleBounds,
            overscanMultiplier = tier.overscanMultiplier,
        )
        val innerBounds = tier.innerOverscanMultiplier?.let { innerOverscanMultiplier ->
            expandVisibleBoundsForOverscan(
                visibleBounds = visibleBounds,
                overscanMultiplier = innerOverscanMultiplier,
            )
        }
        val visiblePageRects = if (tier.restrictToVisiblePages) {
            visiblePageRectsForPrefetch(state, visibleDocumentRect, documentBounds)
        } else {
            emptyList()
        }
        val sliceTileBudget = prefetchSliceTileBudget(tier.tier)
        var remainingSliceBudget = sliceTileBudget
        var remainingTierTargetBudget = tier.synchronousTileBudget
        var tierSelectedCount = 0
        var tierRenderedCount = 0
        var tierObtainedCount = 0
        var pendingCount = 0
        var timeExpired = false
        var unvisitedScaleBuckets = false
        val tierStartMs = SystemClock.uptimeMillis()
        val tierCacheBeforeKb = cache.size()
        for (prefetchScaleBucket in tier.scaleBuckets) {
            if (remainingTierTargetBudget <= 0) {
                unvisitedScaleBuckets = true
                break
            }
            if (remainingSliceBudget <= 0) {
                unvisitedScaleBuckets = true
                historyTileExperimentLog {
                    "historyTilePrefetchTierBudgetExhausted: frame=${state.historyFrameId} tier=${tier.tier.label} scaleBucket=$prefetchScaleBucket selectedSoFar=$tierSelectedCount budget=${tier.synchronousTileBudget} sliceBudget=$sliceTileBudget cacheByTier=${cacheTierSummary()} cacheBytesByTier=${cacheTierBytesSummary()}"
                }
                break
            }
            if (isIdlePrefetchSliceExpired(sliceDeadlineMs)) {
                timeExpired = true
                break
            }
            val plannedTiles = planTiles(state,
                visibleDocumentRect = expandedDocumentRect,
                documentBounds = documentBounds,
                viewportTransform = state.viewportTransform,
                scaleBucket = prefetchScaleBucket,
                tileSizePx = tileSizePx,
                snapToPixels = false,
            )
            val notAlreadyPrefetchedTiles = plannedTiles.filter { tile ->
                PrefetchedTileId(tile.pageId, prefetchScaleBucket.toBits(), tile.tileX, tile.tileY) !in prefetchedTileCoordinates
            }
            val screenCandidateTiles = notAlreadyPrefetchedTiles.filter { tile ->
                RectF.intersects(tile.screenRect, expandedBounds) &&
                    (innerBounds == null || !RectF.intersects(tile.screenRect, innerBounds))
            }
            val samePageCandidateTiles = screenCandidateTiles.filter { tile ->
                !tier.restrictToVisiblePages || tileIntersectsAny(tile.documentRect, visiblePageRects)
            }
            val tierCandidateTiles = samePageCandidateTiles.filter { tile ->
                shouldPrefetchHistoryTile(state, tile)
            }
            val skippedAlreadyPrefetched = plannedTiles.size - notAlreadyPrefetchedTiles.size
            val skippedOutsideExpandedBounds = notAlreadyPrefetchedTiles.size - screenCandidateTiles.size
            val skippedOtherPage = screenCandidateTiles.size - samePageCandidateTiles.size
            val skippedEmptyStroke = samePageCandidateTiles.size - tierCandidateTiles.size
            if (tierCandidateTiles.isEmpty()) {
                debugHistoryTileLog {
                    "historyTilePrefetchTierSkip: frame=${state.historyFrameId} tier=${tier.tier.label} reason=no_candidates scaleBucket=$prefetchScaleBucket expandedRange=${expandedDocumentRect} expandedBounds=$expandedBounds planned=${plannedTiles.size} alreadyPrefetched=$skippedAlreadyPrefetched outsideExpandedBounds=$skippedOutsideExpandedBounds otherPage=$skippedOtherPage emptyStroke=$skippedEmptyStroke prefetched=${prefetchedTileCoordinates.size}"
                }
                continue
            }
            val missingCandidateTiles = tierCandidateTiles.filterNot { tile ->
                hasExactCurrentTileSnapshot(
                    state = state,
                    tile = tile,
                    documentBounds = documentBounds,
                    scaleBucket = prefetchScaleBucket,
                )
            }
            if (missingCandidateTiles.isEmpty()) {
                debugHistoryTileLog {
                    "historyTilePrefetchTierSkip: frame=${state.historyFrameId} tier=${tier.tier.label} reason=exact_coverage scaleBucket=$prefetchScaleBucket candidates=${tierCandidateTiles.size} expandedRange=$expandedDocumentRect expandedBounds=$expandedBounds"
                }
                continue
            }
            val rankedTargetTiles = rankViewportCatchUpPriorityTiles(
                visibleTiles = missingCandidateTiles,
                bounds = expandedBounds,
            ).take(remainingTierTargetBudget)
            remainingTierTargetBudget -= rankedTargetTiles.size
            pendingCount += missingCandidateTiles.size
            val missingTargetTiles = rankedTargetTiles
            val selectedTiles = missingTargetTiles.take(remainingSliceBudget)
            debugHistoryTileLog {
                "historyTileVisualPrefetchBatch: frame=${state.historyFrameId} tier=${tier.tier.label} scaleBucket=$prefetchScaleBucket overscan=${tier.overscanMultiplier} budget=${tier.synchronousTileBudget} sliceBudget=$remainingSliceBudget planned=${plannedTiles.size} alreadyPrefetched=$skippedAlreadyPrefetched outsideExpandedBounds=$skippedOutsideExpandedBounds otherPage=$skippedOtherPage emptyStroke=$skippedEmptyStroke candidates=${tierCandidateTiles.size} missingCandidates=${missingCandidateTiles.size} target=${rankedTargetTiles.size} candidateRange=${tierCandidateTiles.tileRangeSummary()} selected=${selectedTiles.size} selectedRange=${selectedTiles.tileRangeSummary()} expandedRange=$expandedDocumentRect expandedBounds=$expandedBounds cacheByScale=${cacheScaleSummary()} cacheByTier=${cacheTierSummary()} cacheBytesByTier=${cacheTierBytesSummary()}"
            }
            for (tile in selectedTiles) {
                if (isIdlePrefetchSliceExpired(sliceDeadlineMs)) {
                    timeExpired = true
                    break
                }
                debugHistoryTileLog {
                    "historyTilePrefetch${tier.tier.label}: frame=${state.historyFrameId} ${tileSummary(tile)} scaleBucket=$prefetchScaleBucket"
                }
                prefetchedTileCoordinates += PrefetchedTileId(tile.pageId, prefetchScaleBucket.toBits(), tile.tileX, tile.tileY)
                val obtained = obtainTileBitmap(
                    state = state,
                    tile = tile,
                    documentBounds = documentBounds,
                    scaleBucket = prefetchScaleBucket,
                    strokeDrawer = null,
                    allowSynchronousRender = true,
                    diagnostics = RenderPassDiagnostics(),
                    cacheTier = tier.tier,
                    requireDisplayQuality = false,
                )
                tierSelectedCount += 1
                if (obtained != null) {
                    tierObtainedCount += 1
                    if (obtained.displayPath == HistoryTileDisplayPath.RenderedCurrent) {
                        tierRenderedCount += 1
                    }
                }
                remainingSliceBudget -= 1
            }
            if (tier.tier == HistoryPrefetchTier.SamePageFallback) {
                logSamePageFallbackCoverage(
                    state = state,
                    visibleDocumentRect = visibleDocumentRect,
                    visibleBounds = visibleBounds,
                    documentBounds = documentBounds,
                    fallbackScaleBucket = prefetchScaleBucket,
                    ring1OverscanMultiplier = SAME_PAGE_FALLBACK_RING1_OVERSCAN_MULTIPLIER,
                    ring2OverscanMultiplier = SAME_PAGE_FALLBACK_SCREEN_OVERSCAN_MULTIPLIER,
                )
            }
            if (timeExpired) {
                break
            }
        }
        val pending = pendingCount > tierSelectedCount || timeExpired || unvisitedScaleBuckets
        historyTileExperimentLog {
            "historyTilePrefetchTierSummary: frame=${state.historyFrameId} tier=${tier.tier.label} scaleBuckets=${tier.scaleBuckets} selected=$tierSelectedCount obtained=$tierObtainedCount rendered=$tierRenderedCount budget=${tier.synchronousTileBudget} remainingTargetBudget=$remainingTierTargetBudget sliceBudget=$sliceTileBudget pendingTargets=$pendingCount unvisitedScaleBuckets=$unvisitedScaleBuckets pending=$pending timeExpired=$timeExpired durationMs=${SystemClock.uptimeMillis() - tierStartMs} cacheBeforeKb=$tierCacheBeforeKb cacheAfterKb=${cache.size()} cacheMaxKb=${cache.maxSize()} cacheByTier=${cacheTierSummary()} cacheBytesByTier=${cacheTierBytesSummary()}"
        }
        return PrefetchTierResult(
            selected = tierSelectedCount,
            obtained = tierObtainedCount,
            rendered = tierRenderedCount,
            pending = pending,
            timeExpired = timeExpired,
        )
    }

    private fun visiblePageRectsForPrefetch(
        state: InkHistoryRenderState,
        visibleDocumentRect: RectF,
        documentBounds: RectF,
    ): List<RectF> {
        val pageLayout = state.pageLayout ?: return listOf(RectF(documentBounds))
        return pageLayout.visiblePageSpecs(visibleDocumentRect)
            .map { pageSpec -> pageLayout.pageRect(pageSpec) }
            .filter { pageRect -> RectF.intersects(pageRect, visibleDocumentRect) }
            .ifEmpty { listOf(RectF(documentBounds)) }
    }

    private fun tileIntersectsAny(tileRect: RectF, candidateRects: List<RectF>): Boolean {
        return candidateRects.isEmpty() || candidateRects.any { RectF.intersects(tileRect, it) }
    }

    private fun shouldPrefetchHistoryTile(state: InkHistoryRenderState, tile: HistoryRenderTile): Boolean {
        return state.drawingData == null || renderableStrokeIdsForTile(state, tile.documentRect).isNotEmpty()
    }

    private fun logSamePageFallbackCoverage(
        state: InkHistoryRenderState,
        visibleDocumentRect: RectF,
        visibleBounds: RectF,
        documentBounds: RectF,
        fallbackScaleBucket: Float,
        ring1OverscanMultiplier: Float,
        ring2OverscanMultiplier: Float,
    ) {
        if (!historyTileExperimentLogsEnabled) {
            return
        }
        val ring1 = fallbackCoverageForOverscan(
            state = state,
            visibleDocumentRect = visibleDocumentRect,
            visibleBounds = visibleBounds,
            documentBounds = documentBounds,
            fallbackScaleBucket = fallbackScaleBucket,
            overscanMultiplier = ring1OverscanMultiplier,
        )
        val ring2 = fallbackCoverageForOverscan(
            state = state,
            visibleDocumentRect = visibleDocumentRect,
            visibleBounds = visibleBounds,
            documentBounds = documentBounds,
            fallbackScaleBucket = fallbackScaleBucket,
            overscanMultiplier = ring2OverscanMultiplier,
        )
        historyTileExperimentLog {
            "historyTileFallbackCoverage: frame=${state.historyFrameId} scaleBucket=$fallbackScaleBucket samePageRing1=${ring1.ratioLabel} samePageRing2=${ring2.ratioLabel} ring1Missing=${ring1.missingTileSamples} ring2Missing=${ring2.missingTileSamples} fallbackBuckets=${zoomOutFallbackPrefetchScaleBuckets(bucketScale(state.renderScaleBucket ?: state.viewportTransform.safeScale))} cacheByTier=${cacheTierSummary()} cacheByScale=${cacheScaleSummary()} cacheBytesByTier=${cacheTierBytesSummary()}"
        }
    }

    private fun fallbackCoverageForOverscan(
        state: InkHistoryRenderState,
        visibleDocumentRect: RectF,
        visibleBounds: RectF,
        documentBounds: RectF,
        fallbackScaleBucket: Float,
        overscanMultiplier: Float,
    ): FallbackCoverageStats {
        val expandedDocumentRect = expandVisibleDocumentRectForOverscan(
            visibleDocumentRect = visibleDocumentRect,
            documentBounds = documentBounds,
            viewportTransform = state.viewportTransform,
            visibleBounds = visibleBounds,
            overscanMultiplier = overscanMultiplier,
        )
        val expandedBounds = expandVisibleBoundsForOverscan(
            visibleBounds = visibleBounds,
            overscanMultiplier = overscanMultiplier,
        )
        val visiblePageRects = visiblePageRectsForPrefetch(state, visibleDocumentRect, documentBounds)
        val candidates = planTiles(state,
            visibleDocumentRect = expandedDocumentRect,
            documentBounds = documentBounds,
            viewportTransform = state.viewportTransform,
            scaleBucket = fallbackScaleBucket,
            tileSizePx = tileSizePx,
            snapToPixels = false,
        ).filter { tile ->
            RectF.intersects(tile.screenRect, expandedBounds) &&
                tileIntersectsAny(tile.documentRect, visiblePageRects) &&
                shouldPrefetchHistoryTile(state, tile)
        }
        if (candidates.isEmpty()) {
            return FallbackCoverageStats(
                covered = 0,
                total = 0,
                missingTileSamples = emptyList(),
            )
        }
        var covered = 0
        val missingTileSamples = ArrayList<String>(8)
        candidates.forEach { tile ->
            val hasCurrentSnapshot = hasExactCurrentTileSnapshot(
                state = state,
                tile = tile,
                documentBounds = documentBounds,
                scaleBucket = fallbackScaleBucket,
            )
            if (hasCurrentSnapshot) {
                covered += 1
            } else if (missingTileSamples.size < 8) {
                missingTileSamples += "${tile.tileX},${tile.tileY}"
            }
        }
        return FallbackCoverageStats(
            covered = covered,
            total = candidates.size,
            missingTileSamples = missingTileSamples,
        )
    }

    private fun expandVisibleDocumentRectForNearbyViewportCatchUp(
        visibleDocumentRect: RectF,
        documentBounds: RectF,
        viewportTransform: CanvasViewportTransform,
        visibleBounds: RectF,
    ): RectF {
        return expandVisibleDocumentRectForOverscan(
            visibleDocumentRect = visibleDocumentRect,
            documentBounds = documentBounds,
            viewportTransform = viewportTransform,
            visibleBounds = visibleBounds,
            overscanMultiplier = VIEWPORT_CATCH_UP_SCREEN_OVERSCAN_MULTIPLIER,
        )
    }

    private fun expandVisibleDocumentRectForOverscan(
        visibleDocumentRect: RectF,
        documentBounds: RectF,
        viewportTransform: CanvasViewportTransform,
        visibleBounds: RectF,
        overscanMultiplier: Float,
    ): RectF {
        val safeScale = viewportTransform.safeScale.coerceAtLeast(0.001f)
        val horizontalPaddingDocument = (visibleBounds.width() * overscanMultiplier) / safeScale
        val verticalPaddingDocument = (visibleBounds.height() * overscanMultiplier) / safeScale
        return RectF(
            (visibleDocumentRect.left - horizontalPaddingDocument).coerceAtLeast(documentBounds.left),
            (visibleDocumentRect.top - verticalPaddingDocument).coerceAtLeast(documentBounds.top),
            (visibleDocumentRect.right + horizontalPaddingDocument).coerceAtMost(documentBounds.right),
            (visibleDocumentRect.bottom + verticalPaddingDocument).coerceAtMost(documentBounds.bottom),
        )
    }

    private fun expandVisibleBoundsForNearbyViewportCatchUp(visibleBounds: RectF): RectF {
        return expandVisibleBoundsForOverscan(
            visibleBounds = visibleBounds,
            overscanMultiplier = VIEWPORT_CATCH_UP_SCREEN_OVERSCAN_MULTIPLIER,
        )
    }

    private fun expandVisibleBoundsForOverscan(
        visibleBounds: RectF,
        overscanMultiplier: Float,
    ): RectF {
        val horizontalPadding = visibleBounds.width() * overscanMultiplier
        val verticalPadding = visibleBounds.height() * overscanMultiplier
        return RectF(
            visibleBounds.left - horizontalPadding,
            visibleBounds.top - verticalPadding,
            visibleBounds.right + horizontalPadding,
            visibleBounds.bottom + verticalPadding,
        )
    }

    private fun warmNearbyViewportCatchUpTiles(
        state: InkHistoryRenderState,
        visibleDocumentRect: RectF,
        visibleBounds: RectF,
        documentBounds: RectF,
        scaleBucket: Float,
        useCachedTilesOnly: Boolean,
        suppressNewTileRenders: Boolean,
        visibleSkippedTileCount: Int,
    ) {
        if (!useCachedTilesOnly || suppressNewTileRenders || visibleSkippedTileCount > 0 || !shouldRenderViewportCatchUpTile(state)) {
            return
        }
        val nearbyDocumentRect = expandVisibleDocumentRectForNearbyViewportCatchUp(
            visibleDocumentRect = visibleDocumentRect,
            documentBounds = documentBounds,
            viewportTransform = state.viewportTransform,
            visibleBounds = visibleBounds,
        )
        if (nearbyDocumentRect == visibleDocumentRect) {
            return
        }
        val nearbyBounds = expandVisibleBoundsForNearbyViewportCatchUp(visibleBounds)
        val nearbyTiles = planTiles(state,
            visibleDocumentRect = nearbyDocumentRect,
            documentBounds = documentBounds,
            viewportTransform = state.viewportTransform,
            scaleBucket = scaleBucket,
            tileSizePx = tileSizePx,
            snapToPixels = false,
        )
            .filter { tile ->
                !RectF.intersects(tile.screenRect, visibleBounds) &&
                    RectF.intersects(tile.screenRect, nearbyBounds)
            }
            .filterNot { tile ->
                hasExactCurrentTileSnapshot(
                    state = state,
                    tile = tile,
                    documentBounds = documentBounds,
                    scaleBucket = scaleBucket,
                )
            }
        if (nearbyTiles.isEmpty()) {
            return
        }
        rankViewportCatchUpPriorityTiles(
            visibleTiles = nearbyTiles,
            bounds = nearbyBounds,
        )
            .take(MAX_NEARBY_VIEWPORT_CATCH_UP_SYNCHRONOUS_TILES)
            .forEach { tile ->
                debugHistoryTileLog {
                    "historyTileWarmNearby: frame=${state.historyFrameId} ${tileSummary(tile)}"
                }
                obtainTileBitmap(
                    state = state,
                    tile = tile,
                    documentBounds = documentBounds,
                    scaleBucket = scaleBucket,
                    strokeDrawer = null,
                    allowSynchronousRender = true,
                    diagnostics = RenderPassDiagnostics(),
                    cacheTier = HistoryPrefetchTier.CurrentPageHigh,
                    requireDisplayQuality = false,
                )
            }
    }

    private fun viewportCatchUpEdgePriorityTiles(visibleTiles: List<HistoryRenderTile>): List<HistoryRenderTile> {
        if (visibleTiles.size <= EDGE_PRIORITY_SHORT_LIST_THRESHOLD) {
            return visibleTiles
        }

        val minTileX = visibleTiles.minOf { it.tileX }
        val maxTileX = visibleTiles.maxOf { it.tileX }
        val minTileY = visibleTiles.minOf { it.tileY }
        val maxTileY = visibleTiles.maxOf { it.tileY }
        val centerTileX = (minTileX + maxTileX) / 2f
        val centerTileY = (minTileY + maxTileY) / 2f
        val rankedTiles = ArrayList<HistoryRenderTile>(visibleTiles.size)
        val seenTileCoordinates = linkedSetOf<Pair<Int, Int>>()
        val sideCandidates = listOf(
            visibleTiles
                .filter { it.tileX == maxTileX }
                .sortedWith(compareBy<HistoryRenderTile> { abs(it.tileY - centerTileY) }.thenBy { it.tileY }),
            visibleTiles
                .filter { it.tileY == maxTileY }
                .sortedWith(compareBy<HistoryRenderTile> { abs(it.tileX - centerTileX) }.thenBy { it.tileX }),
            visibleTiles
                .filter { it.tileX == minTileX }
                .sortedWith(compareBy<HistoryRenderTile> { abs(it.tileY - centerTileY) }.thenBy { it.tileY }),
            visibleTiles
                .filter { it.tileY == minTileY }
                .sortedWith(compareBy<HistoryRenderTile> { abs(it.tileX - centerTileX) }.thenBy { it.tileX }),
        )

        while (rankedTiles.size < visibleTiles.size) {
            var addedTile = false
            for (candidates in sideCandidates) {
                val candidate = candidates.firstOrNull { (it.tileX to it.tileY) !in seenTileCoordinates } ?: continue
                seenTileCoordinates += candidate.tileX to candidate.tileY
                rankedTiles += candidate
                addedTile = true
            }
            if (!addedTile) {
                break
            }
        }

        return rankedTiles
    }

    private fun visibleIntersectionArea(screenRect: RectF, visibleBounds: RectF): Float {
        val intersectionLeft = screenRect.left.coerceAtLeast(visibleBounds.left)
        val intersectionTop = screenRect.top.coerceAtLeast(visibleBounds.top)
        val intersectionRight = screenRect.right.coerceAtMost(visibleBounds.right)
        val intersectionBottom = screenRect.bottom.coerceAtMost(visibleBounds.bottom)
        val intersectionWidth = (intersectionRight - intersectionLeft).coerceAtLeast(0f)
        val intersectionHeight = (intersectionBottom - intersectionTop).coerceAtLeast(0f)
        return intersectionWidth * intersectionHeight
    }

    private fun hasExactCurrentTileSnapshot(
        state: InkHistoryRenderState,
        tile: HistoryRenderTile,
        documentBounds: RectF,
        scaleBucket: Float,
    ): Boolean {
        return currentExactTileSnapshot(state, tile, documentBounds, scaleBucket) != null
    }

    private fun hasReadyZoomOutCoverageSnapshot(
        state: InkHistoryRenderState,
        item: HistoryPrefetchWorkItem,
        documentBounds: RectF,
    ): Boolean {
        val snapshot = currentExactTileSnapshot(
            state = state,
            tile = item.tile,
            documentBounds = documentBounds,
            scaleBucket = item.scaleBucket,
        ) ?: return false
        return snapshot.scaleBucket.toBits() == item.scaleBucket.toBits() &&
            snapshot.pageId == item.tile.pageId &&
            snapshot.tileX == item.tile.tileX &&
            snapshot.tileY == item.tile.tileY &&
            snapshot.reuseContextKey == tileReuseContextKey(state, item.tile.documentRect)
    }

    private fun currentExactTileSnapshot(
        state: InkHistoryRenderState,
        tile: HistoryRenderTile,
        documentBounds: RectF,
        scaleBucket: Float,
    ): TileSnapshot? {
        val renderDocumentRect = paddedRenderDocumentRect(tile.documentRect, tileBounds(state, tile, documentBounds), scaleBucket)
        val key = buildTileKey(state, renderDocumentRect, scaleBucket, tile.tileX, tile.tileY, tile.pageId)
        return synchronized(cache) {
            if (key in zoomGapRecoveryKeys) return@synchronized null
            cache.get(key)?.takeIf { snapshot ->
                !snapshot.bitmap.isRecycled && isSnapshotCurrentForTile(
                    state = state,
                    tile = tile,
                    scaleBucket = scaleBucket,
                    snapshot = snapshot,
                )
            }
        }
    }

    /**
     * A pure append upgrades only dirty base-revision tiles. Without invalidation data, appended
     * strokes are matched against the snapshot's page and render document rect.
     */
    private fun requiresAppendRevisionUpgrade(
        state: InkHistoryRenderState,
        snapshot: TileSnapshot,
    ): Boolean {
        val transition = appendPresentationTransition(state) ?: return false
        if (snapshot.contentRevision != transition.baseContentRevision) return false
        val invalidation = state.historyTileInvalidation
        if (invalidation != null) {
            return invalidation.isTileDirty(
                pageId = snapshot.pageId,
                tileX = snapshot.tileX,
                tileY = snapshot.tileY,
                tileDocumentRect = snapshot.coreDocumentRect,
                scaleBucket = snapshot.scaleBucket,
                snapshotContentRevision = snapshot.contentRevision,
            )
        }
        val appendMutation = state.historyTileAppendMutation ?: return true
        return appendMutation.addedStrokes.any { stroke ->
            strokeMatchesSnapshotPage(state, stroke, snapshot) &&
                strokeIntersectsTile(stroke, snapshot.renderDocumentRect, resolvePageRect(state, stroke))
        }
    }

    private fun strokeMatchesSnapshotPage(
        state: InkHistoryRenderState,
        stroke: Stroke,
        snapshot: TileSnapshot,
    ): Boolean {
        val pageLayout = state.pageLayout ?: return snapshot.pageId == 0L && stroke.pageIndex == 0
        return if (stroke.pageId != 0L) {
            stroke.pageId == snapshot.pageId
        } else {
            pageLayout.pageSpecById(snapshot.pageId)?.index == stroke.pageIndex
        }
    }

    private fun canRetainAppendPresentation(
        state: InkHistoryRenderState,
        snapshot: TileSnapshot,
    ): Boolean = appendPresentationSnapshotRejectionReason(state, snapshot) == null

    /**
     * The append handoff is deliberately narrower than normal cache reuse: it may expose only
     * the proven base revision for the active pure-append transition, with unchanged tile-reuse
     * geometry. Scene generation normally advances with a document mutation, so it is not a
     * rejection condition here. The caller may keep it until target-revision exact tiles commit.
     */
    private fun appendPresentationSnapshotRejectionReason(
        state: InkHistoryRenderState,
        snapshot: TileSnapshot,
    ): String? {
        val transition = appendPresentationTransition(state) ?: return "appendTransitionMissing"
        return when {
            snapshot.contentRevision != transition.baseContentRevision ->
                "baseRevisionMismatch(snapshot=${snapshot.contentRevision},base=${transition.baseContentRevision})"
            snapshot.bitmap.isRecycled -> "recycledBitmap"
            snapshot.reuseContextKey != tileReuseContextKey(state, snapshot.coreDocumentRect) ->
                "reuseContextOrGeometryMismatch"
            !displayQualityPolicy.isVisibleDensityQualified(
                snapshot.scaleBucket,
                state.viewportTransform.safeScale,
            ) -> "visibleQualityMismatch(snapshotScale=${snapshot.scaleBucket},viewportScale=${state.viewportTransform.safeScale})"
            else -> null
        }
    }

    private fun appendPresentationRetentionRejectionReason(
        state: InkHistoryRenderState,
        scaleBucket: Float,
        requiredTileKeys: Set<TileKey>,
    ): String? {
        val transition = appendPresentationTransition(state) ?: return "appendTransitionMissing"
        val currentKey = tilePresentationState.currentKey() ?: return "noCommittedPresentation"
        val currentSnapshots = tilePresentationState.currentSnapshots()
        return when {
            currentKey.contentRevision != transition.baseContentRevision ->
                "presentationBaseRevisionMismatch(presentation=${currentKey.contentRevision},base=${transition.baseContentRevision})"
            currentKey.scaleBucketBits != scaleBucket.toBits() ->
                "presentationScaleMismatch(presentationBits=${currentKey.scaleBucketBits},targetBits=${scaleBucket.toBits()})"
            !requiredTileKeys.containsAll(currentSnapshots.keys) ->
                "presentationGeometryMismatch(outsideRequired=${currentSnapshots.keys.count { it !in requiredTileKeys }})"
            else -> currentSnapshots.values
                .mapNotNull { snapshot -> appendPresentationSnapshotRejectionReason(state, snapshot) }
                .firstOrNull()
        }
    }

    private fun appendPresentationTransition(state: InkHistoryRenderState): HistoryTileAppendPresentationLatch? {
        val incoming = state.historyTileAppendMutation
        if (incoming != null &&
            incoming.targetContentRevision == state.contentRevision &&
            incoming.baseContentRevision < incoming.targetContentRevision
        ) {
            return HistoryTileAppendPresentationLatch(
                baseContentRevision = incoming.baseContentRevision,
                targetContentRevision = incoming.targetContentRevision,
            )
        }
        return historyTileAppendPresentationLatch?.takeIf { latch ->
            incoming == null && latch.targetContentRevision == state.contentRevision
        }
    }

    private fun synchronizeAppendPresentationLatch(state: InkHistoryRenderState) {
        val latch = historyTileAppendPresentationLatch ?: return
        val incoming = state.historyTileAppendMutation
        if (incoming != null &&
            incoming.addedStrokes.isNotEmpty() &&
            incoming.targetContentRevision == state.contentRevision &&
            incoming.baseContentRevision == latch.baseContentRevision &&
            incoming.targetContentRevision > latch.targetContentRevision
        ) {
            historyTileAppendPresentationLatch = latch.copy(
                targetContentRevision = incoming.targetContentRevision,
            )
            historyTileExperimentLog {
                "historyTileAppendPresentationLatch: action=advance frame=${state.historyFrameId} " +
                    "base=${latch.baseContentRevision} target=${incoming.targetContentRevision} " +
                    "previousTarget=${latch.targetContentRevision}"
            }
            return
        }
        val reason = when {
            state.contentRevision != latch.targetContentRevision ->
                "targetRevisionMismatch(target=${latch.targetContentRevision},state=${state.contentRevision})"
            incoming != null &&
                (incoming.baseContentRevision != latch.baseContentRevision ||
                    incoming.targetContentRevision != latch.targetContentRevision) ->
                "atomicTargetReplacement(base=${incoming.baseContentRevision},target=${incoming.targetContentRevision})"
            else -> null
        }
        if (reason != null) clearAppendPresentationLatch(reason, state)
    }

    private fun acquireAppendPresentationLatchIfSafe(
        state: InkHistoryRenderState,
        scaleBucket: Float,
        requiredTileKeys: Set<TileKey>,
        selection: HistoryTilePresentationState.Selection<TileKey, TileSnapshot>,
    ) {
        val incoming = state.historyTileAppendMutation ?: return
        if (historyTileAppendPresentationLatch != null ||
            incoming.targetContentRevision != state.contentRevision ||
            incoming.baseContentRevision >= incoming.targetContentRevision ||
            !selection.transitionHoldActive ||
            appendPresentationRetentionRejectionReason(state, scaleBucket, requiredTileKeys) != null
        ) return
        historyTileAppendPresentationLatch = HistoryTileAppendPresentationLatch(
            baseContentRevision = incoming.baseContentRevision,
            targetContentRevision = incoming.targetContentRevision,
        )
        historyTileExperimentLog {
            "historyTileAppendPresentationLatch: action=acquire frame=${state.historyFrameId} " +
                "base=${incoming.baseContentRevision} target=${incoming.targetContentRevision} " +
                "snapshots=${selection.snapshotsByTile.size} required=${requiredTileKeys.size}"
        }
    }

    private fun clearAppendPresentationLatch(
        reason: String,
        state: InkHistoryRenderState? = null,
    ) {
        val latch = historyTileAppendPresentationLatch ?: return
        historyTileAppendPresentationLatch = null
        historyTileExperimentLog {
            "historyTileAppendPresentationLatch: action=clear reason=$reason " +
                "frame=${state?.historyFrameId ?: "none"} base=${latch.baseContentRevision} " +
                "target=${latch.targetContentRevision} stateRevision=${state?.contentRevision ?: "none"}"
        }
    }

    private fun captureProtectedRenderPassSnapshots(
        state: InkHistoryRenderState,
        visibleTiles: List<HistoryRenderTile>,
        documentBounds: RectF,
        scaleBucket: Float,
    ): ProtectedRenderPassSnapshots? {
        if (visibleTiles.isEmpty()) {
            return null
        }
        val snapshotsByKey = LinkedHashMap<TileKey, TileSnapshot>()
        synchronized(cache) {
            visibleTiles.forEach { tile ->
                val renderDocumentRect = paddedRenderDocumentRect(tile.documentRect, tileBounds(state, tile, documentBounds), scaleBucket)
                val key = buildTileKey(state, renderDocumentRect, scaleBucket, tile.tileX, tile.tileY, tile.pageId)
                val snapshot = cache.get(key) ?: return@forEach
                if (!snapshot.bitmap.isRecycled && isSnapshotCurrentForTile(state, tile, scaleBucket, snapshot)) {
                    snapshotsByKey[key] = snapshot
                }
            }
        }
        if (snapshotsByKey.isEmpty()) {
            return null
        }
        return ProtectedRenderPassSnapshots(snapshotsByKey = snapshotsByKey)
    }

    private fun presentationTileKey(
        state: InkHistoryRenderState,
        tile: HistoryRenderTile,
        documentBounds: RectF,
        scaleBucket: Float,
    ): TileKey {
        val renderDocumentRect = paddedRenderDocumentRect(
            tile.documentRect,
            tileBounds(state, tile, documentBounds),
            scaleBucket,
        )
        return buildTileKey(
            state = state,
            renderDocumentRect = renderDocumentRect,
            scaleBucket = scaleBucket,
            tileX = tile.tileX,
            tileY = tile.tileY,
            pageId = tile.pageId,
        )
    }

    private fun selectTilePresentation(
        state: InkHistoryRenderState,
        scaleBucket: Float,
        requiredTileKeys: Set<TileKey>,
        coverageSnapshots: Map<TileKey, TileSnapshot>,
        exactSnapshots: Map<TileKey, TileSnapshot>,
    ): HistoryTilePresentationState.Selection<TileKey, TileSnapshot> {
        val selection = tilePresentationState.select(
            key = HistoryTilePresentationState.Key(
                contentRevision = state.contentRevision,
                sceneGeneration = state.sceneGeneration,
                viewportGeneration = state.viewportGeneration,
                scaleBucketBits = scaleBucket.toBits(),
                viewportSignature = viewportPresentationSignature(state),
            ),
            requiredTiles = requiredTileKeys,
            coverageSnapshots = coverageSnapshots,
            exactSnapshots = exactSnapshots,
            coverageMayReplaceCurrent = coverageImprovesCurrentPresentation(
                currentSnapshots = tilePresentationState.currentSnapshots(),
                coverageSnapshots = coverageSnapshots,
                liveViewportScale = state.viewportTransform.safeScale,
            ),
            retainCurrentForTransition = canRetainPresentationForTransition(
                state = state,
                scaleBucket = scaleBucket,
                requiredTileKeys = requiredTileKeys,
            ),
        )
        releaseUnprotectedDetachedPresentationBitmaps(reason = "presentationSelection")
        historyTileExperimentLog {
            "historyTilePresentationCommit: frame=${state.historyFrameId} generation=${selection.generation} mode=${selection.mode} barrier=${selection.barrierActive} required=${requiredTileKeys.size} currentRequired=${selection.currentCoverageComplete} committed=${selection.snapshotsByTile.size} presentationDrawn=deferred reuseFullyCovered=deferred composedCovered=deferred exactCandidates=${exactSnapshots.size} currentCoverageComplete=${selection.currentCoverageComplete} pendingExactComplete=${selection.pendingExactComplete}"
        }
        acquireAppendPresentationLatchIfSafe(state, scaleBucket, requiredTileKeys, selection)
        if (selection.replacementCommittedThisCall &&
            tilePresentationState.currentKey()?.contentRevision == historyTileAppendPresentationLatch?.targetContentRevision
        ) {
            clearAppendPresentationLatch(reason = "atomicTargetReplacement", state = state)
        }
        return selection
    }

    private fun invalidatePresentationFor(state: InkHistoryRenderState) {
        synchronizeAppendPresentationLatch(state)
        // Viewport, signature, and scale changes are target-request changes, not destructive
        // invalidations. Keep their display composition protected until select() atomically
        // replaces it; only content/scene/recycled invalidity may clear it before collection.
        val appendRetentionRejections = if (appendPresentationTransition(state) != null) {
            tilePresentationState.currentSnapshots().values
                .mapNotNull { snapshot -> appendPresentationSnapshotRejectionReason(state, snapshot) }
                .distinct()
        } else {
            emptyList()
        }
        if (tilePresentationState.invalidateIf { snapshot ->
                !snapshot.bitmap.isRecycled &&
                    (isSnapshotCurrentForReuse(state, snapshot) || canRetainAppendPresentation(state, snapshot))
            }
        ) {
            releaseUnprotectedDetachedPresentationBitmaps(reason = "presentationDestructiveInvalidation")
            clearAppendPresentationLatch(
                reason = appendRetentionRejections.ifEmpty { listOf("destructiveInvalidation") }.joinToString(),
                state = state,
            )
            synchronized(cache) {
                recordCacheTrimResult(
                    cache.trimToSize(cache.maxSize(), reason = "presentationDestructiveInvalidation"),
                    reason = "presentationDestructiveInvalidation",
                )
            }
        }
    }

    private fun hasQualifiedRetainedPresentation(
        state: InkHistoryRenderState,
        liveViewportScale: Float,
    ): Boolean {
        val snapshots = tilePresentationState.currentSnapshots().values
        return snapshots.isNotEmpty() && snapshots.all { snapshot ->
            !snapshot.bitmap.isRecycled &&
                isSnapshotCurrentForReuse(state, snapshot) &&
                displayQualityPolicy.isVisibleDensityQualified(snapshot.scaleBucket, liveViewportScale)
        }
    }

    private fun canRetainPresentationForTransition(
        state: InkHistoryRenderState,
        scaleBucket: Float,
        requiredTileKeys: Set<TileKey>,
    ): Boolean {
        val currentKey = tilePresentationState.currentKey() ?: return false
        val qualified = hasQualifiedRetainedPresentation(state, state.viewportTransform.safeScale)
        val cacheOnlyPan = state.cacheOnlyComposition &&
            (state.viewportInteraction == HistoryViewportInteraction.Pan ||
                state.viewportInteraction == HistoryViewportInteraction.FastPanOrFling) &&
            currentKey.scaleBucketBits == scaleBucket.toBits()
        // Immediate catch-up begins after interaction state and render-scale identity can change.
        // The retained composition is reused geometrically, so matching tile keys are not needed.
        val appendRejectionReason = appendPresentationRetentionRejectionReason(
            state = state,
            scaleBucket = scaleBucket,
            requiredTileKeys = requiredTileKeys,
        )
        val appendTransition = appendPresentationTransition(state) != null && appendRejectionReason == null
        if (appendPresentationTransition(state) != null && appendRejectionReason != null) {
            historyTileExperimentLog {
                "historyTileAppendPresentationLatch: action=reject frame=${state.historyFrameId} " +
                    "reason=$appendRejectionReason currentKey=$currentKey targetScaleBucket=$scaleBucket " +
                    "required=${requiredTileKeys.size} currentSnapshots=${tilePresentationState.currentSnapshots().size} " +
                    "stateRevision=${state.contentRevision} transition=${appendPresentationTransition(state)}"
            }
            clearAppendPresentationLatch(appendRejectionReason, state)
        }
        // The append transition has independently proved that every retained snapshot is from
        // the append base revision, has compatible geometry, and meets visible quality. Do not
        // gate it on normal reuse qualification: a document mutation advances scene generation
        // and may otherwise turn this content-safe hold into an empty frame.
        return appendTransition || (qualified && (cacheOnlyPan || state.immediateViewportCatchUp))
    }

    private fun viewportPresentationSignature(state: InkHistoryRenderState): Int {
        var result = state.viewportRect?.hashCode() ?: 0
        result = 31 * result + state.viewportTransform.safeScale.toBits()
        result = 31 * result + state.viewportTransform.screenOriginDocumentX.toFloat().toBits()
        result = 31 * result + state.viewportTransform.screenOriginDocumentY.toFloat().toBits()
        return result
    }

    private fun coverageImprovesCurrentPresentation(
        currentSnapshots: Map<TileKey, TileSnapshot>,
        coverageSnapshots: Map<TileKey, TileSnapshot>,
        liveViewportScale: Float,
    ): Boolean {
        if (currentSnapshots.isEmpty() || currentSnapshots.keys != coverageSnapshots.keys) return false
        var strictlyImproves = false
        for ((key, currentSnapshot) in currentSnapshots) {
            val coverageSnapshot = coverageSnapshots[key] ?: return false
            val currentDensity = displayQualityPolicy.effectiveDensity(currentSnapshot.scaleBucket, liveViewportScale)
            val coverageDensity = displayQualityPolicy.effectiveDensity(coverageSnapshot.scaleBucket, liveViewportScale)
            if (coverageDensity + HistoryTileQualityContract.DENSITY_EPSILON < currentDensity) return false
            if (coverageDensity > currentDensity + HistoryTileQualityContract.DENSITY_EPSILON) {
                strictlyImproves = true
            }
        }
        return strictlyImproves
    }

    private fun preparePresentationTileDraws(
        state: InkHistoryRenderState,
        documentBounds: RectF,
        scaleBucket: Float,
        requiredTiles: List<VisibleInkTile>,
        selectedSnapshots: Map<TileKey, TileSnapshot>,
        visibleBounds: RectF,
        snapToPixels: Boolean,
    ): List<PreparedTileDraw> {
        return requiredTiles.mapNotNull { required ->
            val tile = required.tile
            val snapshot = selectedSnapshots[
                presentationTileKey(state, tile, documentBounds, scaleBucket)
            ] ?: return@mapNotNull null
            val drawParams = visibleTileDrawParamsForSnapshot(
                tile = tile,
                snapshot = snapshot,
                viewportTransform = state.viewportTransform,
                visibleBounds = visibleBounds,
                snapToPixels = snapToPixels,
            ) ?: return@mapNotNull null
            val exactForRequestedTile = snapshot.scaleBucket.toBits() == scaleBucket.toBits() &&
                snapshot.pageId == tile.pageId &&
                snapshot.tileX == tile.tileX &&
                snapshot.tileY == tile.tileY &&
                isSnapshotCurrentForTile(state, tile, scaleBucket, snapshot)
            PreparedTileDraw(
                tile = tile,
                tileStrokeIds = required.tileStrokeIds,
                obtained = ObtainedTileSnapshot(
                    snapshot = snapshot,
                    currentForRequestedKey = exactForRequestedTile,
                    displayPath = if (exactForRequestedTile) {
                        HistoryTileDisplayPath.ExactCurrent
                    } else {
                        HistoryTileDisplayPath.CurrentScaleFallback
                    },
                    publishedBitmapScope = "presentation",
                ),
                drawParams = drawParams,
                fullyVisible = visibleBounds.contains(
                    drawParams.destinationRect.left,
                    drawParams.destinationRect.top,
                    drawParams.destinationRect.right,
                    drawParams.destinationRect.bottom,
                ),
            )
        }
    }

    private fun paddedRenderDocumentRect(coreDocumentRect: RectF, documentBounds: RectF, scaleBucket: Float): RectF {
        val paddingDocument = TILE_RENDER_PADDING_PX / scaleBucket.coerceAtLeast(0.001f)
        return RectF(
            (coreDocumentRect.left - paddingDocument).coerceAtLeast(documentBounds.left),
            (coreDocumentRect.top - paddingDocument).coerceAtLeast(documentBounds.top),
            (coreDocumentRect.right + paddingDocument).coerceAtMost(documentBounds.right),
            (coreDocumentRect.bottom + paddingDocument).coerceAtMost(documentBounds.bottom),
        )
    }

    private fun tileBounds(state: InkHistoryRenderState, tile: HistoryRenderTile, fallback: RectF): RectF {
        val layout = state.pageLayout ?: return fallback
        return layout.pageSpecById(tile.pageId)?.let(layout::pageRect) ?: fallback
    }

    private fun coreSourceRect(coreDocumentRect: RectF, renderDocumentRect: RectF, bitmap: Bitmap): Rect {
        val scaleX = bitmap.width / renderDocumentRect.width().coerceAtLeast(0.001f)
        val scaleY = bitmap.height / renderDocumentRect.height().coerceAtLeast(0.001f)
        val left = ((coreDocumentRect.left - renderDocumentRect.left) * scaleX).roundToInt().coerceIn(0, bitmap.width - 1)
        val top = ((coreDocumentRect.top - renderDocumentRect.top) * scaleY).roundToInt().coerceIn(0, bitmap.height - 1)
        val right = ((coreDocumentRect.right - renderDocumentRect.left) * scaleX).roundToInt().coerceIn(left + 1, bitmap.width)
        val bottom = ((coreDocumentRect.bottom - renderDocumentRect.top) * scaleY).roundToInt().coerceIn(top + 1, bitmap.height)
        return Rect(left, top, right, bottom)
    }

    private fun clearBitmapOutsideCoreSourceRect(canvas: Canvas, bitmap: Bitmap, coreSourceRect: Rect) {
        if (bitmap.width <= 0 || bitmap.height <= 0) {
            return
        }
        val keepRect = Rect(
            (coreSourceRect.left - TILE_SOURCE_EDGE_GUARD_PX).coerceIn(0, bitmap.width),
            (coreSourceRect.top - TILE_SOURCE_EDGE_GUARD_PX).coerceIn(0, bitmap.height),
            (coreSourceRect.right + TILE_SOURCE_EDGE_GUARD_PX).coerceIn(0, bitmap.width),
            (coreSourceRect.bottom + TILE_SOURCE_EDGE_GUARD_PX).coerceIn(0, bitmap.height),
        )
        if (keepRect.right < keepRect.left) {
            keepRect.right = keepRect.left
        }
        if (keepRect.bottom < keepRect.top) {
            keepRect.bottom = keepRect.top
        }

        if (keepRect.left > 0) {
            clearBitmapBand(canvas, 0, 0, keepRect.left, bitmap.height)
        }
        if (keepRect.top > 0) {
            clearBitmapBand(canvas, 0, 0, bitmap.width, keepRect.top)
        }
        if (keepRect.right < bitmap.width) {
            clearBitmapBand(canvas, keepRect.right, 0, bitmap.width, bitmap.height)
        }
        if (keepRect.bottom < bitmap.height) {
            clearBitmapBand(canvas, 0, keepRect.bottom, bitmap.width, bitmap.height)
        }
    }

    private fun clearBitmapBand(canvas: Canvas, left: Int, top: Int, right: Int, bottom: Int) {
        if (left >= right || top >= bottom) {
            return
        }
        val saveCount = canvas.save()
        try {
            canvas.clipRect(left, top, right, bottom)
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    internal fun visibleTileDrawParams(
        sourceRect: Rect,
        destinationRect: RectF,
        visibleBounds: RectF,
    ): VisibleTileDrawParams? {
        if (sourceRect.isEmpty) {
            return null
        }

        if (destinationRect.width() <= 0f || destinationRect.height() <= 0f) {
            return null
        }

        val clippedDestinationRect = RectF(destinationRect)
        if (!clippedDestinationRect.intersect(visibleBounds) ||
            clippedDestinationRect.width() <= 0f ||
            clippedDestinationRect.height() <= 0f
        ) {
            return null
        }

        fun clipSourceAxis(
            srcStart: Int,
            srcEnd: Int,
            dstStart: Float,
            dstEnd: Float,
            clippedDstStart: Float,
            clippedDstEnd: Float,
        ): Pair<Int, Int> {
            val srcSize = srcEnd - srcStart
            val dstSize = (dstEnd - dstStart).coerceAtLeast(0.001f)
            val clippedSrcStart = (srcStart + ((clippedDstStart - dstStart) / dstSize) * srcSize)
                .roundToInt()
                .coerceIn(srcStart, srcEnd - 1)
            val clippedSrcEnd = (srcEnd - ((dstEnd - clippedDstEnd) / dstSize) * srcSize)
                .roundToInt()
                .coerceIn(clippedSrcStart + 1, srcEnd)
            return clippedSrcStart to clippedSrcEnd
        }

        val (clippedSrcLeft, clippedSrcRight) = clipSourceAxis(
            srcStart = sourceRect.left,
            srcEnd = sourceRect.right,
            dstStart = destinationRect.left,
            dstEnd = destinationRect.right,
            clippedDstStart = clippedDestinationRect.left,
            clippedDstEnd = clippedDestinationRect.right,
        )
        val (clippedSrcTop, clippedSrcBottom) = clipSourceAxis(
            srcStart = sourceRect.top,
            srcEnd = sourceRect.bottom,
            dstStart = destinationRect.top,
            dstEnd = destinationRect.bottom,
            clippedDstStart = clippedDestinationRect.top,
            clippedDstEnd = clippedDestinationRect.bottom,
        )

        return VisibleTileDrawParams(
            sourceRect = Rect(clippedSrcLeft, clippedSrcTop, clippedSrcRight, clippedSrcBottom),
            destinationRect = clippedDestinationRect,
        )
    }


    private fun visibleTileDrawParamsForSnapshot(
        tile: HistoryRenderTile,
        snapshot: TileSnapshot,
        viewportTransform: CanvasViewportTransform,
        visibleBounds: RectF,
        snapToPixels: Boolean,
    ): VisibleTileDrawParams? {
        if (snapshot.bitmap.isRecycled) {
            return null
        }
        val drawDocumentRect = RectF(tile.documentRect)
        if (!drawDocumentRect.intersect(snapshot.coreDocumentRect) ||
            drawDocumentRect.width() <= 0f ||
            drawDocumentRect.height() <= 0f
        ) {
            return null
        }
        val sourceRect = coreSourceRect(
            coreDocumentRect = drawDocumentRect,
            renderDocumentRect = snapshot.renderDocumentRect,
            bitmap = snapshot.bitmap,
        )
        val destinationRect = if (sameRectF(drawDocumentRect, tile.documentRect)) {
            tile.screenRect
        } else {
            documentRectToScreenRect(
                documentRect = drawDocumentRect,
                viewportTransform = viewportTransform,
                snapToPixels = snapToPixels,
            )
        }
        return when {
            sourceRect.isEmpty || destinationRect.width() <= 0f || destinationRect.height() <= 0f -> null
            !RectF.intersects(destinationRect, visibleBounds) -> null
            else -> visibleTileDrawParams(
                sourceRect = sourceRect,
                destinationRect = destinationRect,
                visibleBounds = visibleBounds,
            )
        }
    }

    private fun sameRectF(left: RectF, right: RectF, epsilon: Float = 0.001f): Boolean {
        return abs(left.left - right.left) <= epsilon &&
            abs(left.top - right.top) <= epsilon &&
            abs(left.right - right.right) <= epsilon &&
            abs(left.bottom - right.bottom) <= epsilon
    }

    private fun drawVisibleTileBitmap(
        canvas: Canvas,
        bitmap: Bitmap,
        sourceRect: Rect,
        destinationRect: RectF,
    ) {
        if (sourceRect.isEmpty || destinationRect.width() <= 0f || destinationRect.height() <= 0f) {
            return
        }
        val drawDestinationRect = if (historyTileDestinationRectSnapOverrideEnabled) {
            snappedDestinationRectToIntegerPixels(destinationRect)
        } else {
            destinationRect
        }
        canvas.drawBitmap(bitmap, sourceRect, drawDestinationRect, bitmapPaint)
    }

    internal fun snappedDestinationRectToIntegerPixels(destinationRect: RectF): RectF {
        return RectF(
            floor(destinationRect.left.toDouble()).toFloat(),
            floor(destinationRect.top.toDouble()).toFloat(),
            ceil(destinationRect.right.toDouble()).toFloat(),
            ceil(destinationRect.bottom.toDouble()).toFloat(),
        )
    }

    private fun createBitmapPaint(): Paint {
        return if (historyTileBitmapSamplingOverrideEnabled) {
            Paint().apply {
                isFilterBitmap = false
                isAntiAlias = false
            }
        } else {
            Paint(Paint.FILTER_BITMAP_FLAG).apply {
                isFilterBitmap = true
                isAntiAlias = true
            }
        }
    }

    private fun copyBitmap(source: Bitmap, target: Bitmap) {
        Canvas(target).drawBitmap(source, 0f, 0f, null)
    }

    private fun publishBitmapForDisplay(source: Bitmap, traceContext: String): Bitmap {
        val publishedBitmap = if (presentationMode.usesImmutableDisplaySnapshots) {
            source.copy(source.config ?: Bitmap.Config.ARGB_8888, false)
        } else {
            scratchBitmapPool.obtain(
                source.width,
                source.height,
                source.config ?: Bitmap.Config.ARGB_8888,
            ).also { copyBitmap(source = source, target = it) }
        }
        publishedBitmap.prepareToDraw()
        historyTileExperimentLog {
            "historyTilePublish: mode=${presentationMode.logName} displayScratchSeparated=${presentationMode.displayScratchSeparated} immutableDisplay=${presentationMode.usesImmutableDisplaySnapshots} $traceContext sourceBitmap=${bitmapSummary(source)} sourceFp=${bitmapFingerprint(source)} publishedBitmap=${bitmapSummary(publishedBitmap)} publishedFp=${bitmapFingerprint(publishedBitmap)} publishedMutable=${publishedBitmap.isMutable}"
        }
        return publishedBitmap
    }

    private fun renderTileBitmap(
        state: InkHistoryRenderState,
        tile: HistoryRenderTile,
        renderDocumentRect: RectF,
        scaleBucket: Float,
        key: TileKey,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?
    ): TileSnapshot {
        val renderWidthPx = max(1, (renderDocumentRect.width() * scaleBucket).roundToInt())
        val renderHeightPx = max(1, (renderDocumentRect.height() * scaleBucket).roundToInt())
        val scratchBitmap = scratchBitmapPool.obtain(renderWidthPx, renderHeightPx, Bitmap.Config.ARGB_8888)
        try {
            val tileCanvas = Canvas(scratchBitmap)
            val tileLocalRenderer = delegate as? TileLocalInkHistoryRenderer
            val renderedStrokeIds = if (tileLocalRenderer != null) {
                tileLocalRenderer.renderTileLocal(
                    canvas = tileCanvas,
                    state = state.copy(
                        onCacheMissDeferred = null,
                        onRenderedStrokeIds = null,
                    ),
                    renderDocumentRect = renderDocumentRect,
                    tileOriginDocumentX = renderDocumentRect.left.toDouble(),
                    tileOriginDocumentY = renderDocumentRect.top.toDouble(),
                    scaleBucket = scaleBucket,
                    strokeDrawer = strokeDrawer,
                )
            } else {
                val renderedIds = linkedSetOf<Int>()
                val tileTransform = state.viewportTransform.copy(
                    scale = scaleBucket,
                    offsetX = -renderDocumentRect.left * scaleBucket,
                    offsetY = if (state.viewportTransform.invertYAxis) {
                        renderDocumentRect.bottom * scaleBucket
                    } else {
                        -renderDocumentRect.top * scaleBucket
                    }
                )

                delegate.render(
                    tileCanvas,
                    state.copy(
                        viewportTransform = tileTransform,
                        viewportRect = RectF(renderDocumentRect),
                        onCacheMissDeferred = null,
                        onRenderedStrokeIds = { confirmation -> renderedIds += confirmation.strokeIds },
                    ),
                    strokeDrawer
                )
                renderedIds
            }
            clearBitmapOutsideCoreSourceRect(
                canvas = tileCanvas,
                bitmap = scratchBitmap,
                coreSourceRect = coreSourceRect(tile.documentRect, renderDocumentRect, scratchBitmap),
            )
            if (historyTileExperimentLogsEnabled) {
                drawHistoryTileBitmapWatermark(
                    canvas = tileCanvas,
                    coreSourceRect = coreSourceRect(tile.documentRect, renderDocumentRect, scratchBitmap),
                    tile = tile,
                    contentRevision = state.contentRevision,
                    pathTag = "R",
                )
            }

            return TileSnapshot(
                bitmap = publishBitmapForDisplay(
                    source = scratchBitmap,
                    traceContext = "frame=${state.historyFrameId} path=renderedCurrent ${tileSummary(tile)} key=${tileKeySummary(key)} renderDocumentRect=$renderDocumentRect",
                ),
                renderedStrokeIds = renderedStrokeIds,
                contentRevision = state.contentRevision,
                sceneGeneration = state.sceneGeneration,
                coreDocumentRect = RectF(tile.documentRect),
                renderDocumentRect = RectF(renderDocumentRect),
                scaleBucket = scaleBucket,
                pageId = tile.pageId,
                tileX = tile.tileX,
                tileY = tile.tileY,
                reuseContextKey = key.fallbackKey.reuseContextKey,
            )
        } finally {
            scratchBitmapPool.recycle(scratchBitmap)
        }
    }

    private fun estimateTileSnapshotSizeKb(renderDocumentRect: RectF, scaleBucket: Float): Int {
        val widthPx = max(1, (renderDocumentRect.width() * scaleBucket).roundToInt())
        val heightPx = max(1, (renderDocumentRect.height() * scaleBucket).roundToInt())
        return ((widthPx.toLong() * heightPx.toLong() * ARGB_8888_BYTES_PER_PIXEL + 1023L) / 1024L)
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()
            .coerceAtLeast(1)
    }

    private fun snapshotForCurrentPresentation(
        state: InkHistoryRenderState,
        snapshot: TileSnapshot,
    ): TileSnapshot {
        if (snapshot.contentRevision == state.contentRevision &&
            snapshot.sceneGeneration == state.sceneGeneration
        ) {
            return snapshot
        }
        return snapshot.copy(
            contentRevision = state.contentRevision,
            sceneGeneration = state.sceneGeneration,
        )
    }

    private fun isSnapshotCurrentForReuse(
        state: InkHistoryRenderState,
        snapshot: TileSnapshot,
    ): Boolean {
        if (snapshot.bitmap.isRecycled ||
            snapshot.reuseContextKey != tileReuseContextKey(state, snapshot.coreDocumentRect)
        ) {
            return false
        }
        if (requiresAppendRevisionUpgrade(state, snapshot)) {
            return false
        }
        val invalidation = state.historyTileInvalidation
        return if (invalidation != null) {
            !invalidation.isTileDirty(
                pageId = snapshot.pageId,
                tileX = snapshot.tileX,
                tileY = snapshot.tileY,
                tileDocumentRect = snapshot.coreDocumentRect,
                scaleBucket = snapshot.scaleBucket,
                snapshotContentRevision = snapshot.contentRevision,
            )
        } else {
            snapshot.contentRevision == state.contentRevision ||
                snapshot.contentRevision == appendPresentationTransition(state)?.baseContentRevision
        }
    }

    private fun documentRectToScreenRect(
        documentRect: RectF,
        viewportTransform: CanvasViewportTransform,
        snapToPixels: Boolean,
    ): RectF {
        val scale = viewportTransform.safeScale.toDouble()
        val screenLeft = (documentRect.left - viewportTransform.screenOriginDocumentX) * scale
        val screenRight = (documentRect.right - viewportTransform.screenOriginDocumentX) * scale
        val (screenTop, screenBottom) = if (viewportTransform.invertYAxis) {
            Pair(
                (viewportTransform.screenOriginDocumentY - documentRect.bottom) * scale,
                (viewportTransform.screenOriginDocumentY - documentRect.top) * scale,
            )
        } else {
            Pair(
                (documentRect.top - viewportTransform.screenOriginDocumentY) * scale,
                (documentRect.bottom - viewportTransform.screenOriginDocumentY) * scale,
            )
        }
        return if (snapToPixels) {
            RectF(
                round(screenLeft).toFloat(),
                round(screenTop).toFloat(),
                round(screenRight).toFloat(),
                round(screenBottom).toFloat(),
            )
        } else {
            RectF(
                screenLeft.toFloat(),
                screenTop.toFloat(),
                screenRight.toFloat(),
                screenBottom.toFloat(),
            )
        }
    }

    private fun beginPresentationPass(
        phase: String,
        frameId: Long,
        advancesRetireAging: Boolean,
    ) {
        if (advancesRetireAging) {
            presentationRenderFrameId += 1
            drainRetiredDisplayBitmaps(trigger = "$phase-start")
        }
        historyTileExperimentLog {
            "historyTilePresentation: phase=$phase frame=$frameId mode=${presentationMode.logName} twoPhase=${presentationMode.collectBeforeDraw} displayScratchSeparated=${presentationMode.displayScratchSeparated} immutableDisplay=${presentationMode.usesImmutableDisplaySnapshots} retireQueue=${presentationMode.usesRetireQueue} retireQueueSize=${retiredDisplayBitmaps.size} renderFrame=$presentationRenderFrameId advancesRetireAging=$advancesRetireAging"
        }
    }

    private fun recycleDisplayBitmap(bitmap: Bitmap, reason: String) {
        val activeRefs = activeProtectedDisplayBitmapRefs
        if (activeRefs != null && activeRefs.containsKey(bitmap)) {
            val previous = deferredProtectedDisplayBitmapReleases?.put(
                bitmap,
                DeferredDisplayBitmapRelease(bitmap = bitmap, reason = reason),
            )
            if (previous == null) {
                deferredProtectedDisplayBitmapBytes.addAndGet(bitmap.allocationByteCount.toLong())
            }
            historyTileExperimentLog {
                "historyTileRenderPassProtection: action=deferRelease mode=${presentationMode.logName} reason=$reason bitmap=${bitmapSummary(bitmap)} bitmapFp=${bitmapFingerprint(bitmap)} protectedRefs=${activeRefs[bitmap]}"
            }
            return
        }
        recycleDisplayBitmapNow(bitmap = bitmap, reason = reason)
    }

    private fun recycleDisplayBitmapNow(bitmap: Bitmap, reason: String) {
        if (!presentationMode.usesRetireQueue) {
            scratchBitmapPool.recycle(bitmap)
            return
        }
        retiredDisplayBitmaps.enqueue(bitmap, presentationRenderFrameId)
        historyTileExperimentLog {
            "historyTileRetireQueue: action=enqueue mode=${presentationMode.logName} reason=$reason bitmap=${bitmapSummary(bitmap)} bitmapFp=${bitmapFingerprint(bitmap)} enqueuedRenderFrame=$presentationRenderFrameId queueSize=${retiredDisplayBitmaps.size}"
        }
    }

    private fun beginRenderPassBitmapProtection(snapshots: Collection<TileSnapshot>) {
        val activeRefs = IdentityHashMap<Bitmap, Int>()
        snapshots.forEach { snapshot ->
            val bitmap = snapshot.bitmap
            if (!bitmap.isRecycled) {
                activeRefs[bitmap] = (activeRefs[bitmap] ?: 0) + 1
            }
        }
        if (activeRefs.isEmpty()) {
            return
        }
        activeProtectedDisplayBitmapRefs = activeRefs
        deferredProtectedDisplayBitmapReleases = IdentityHashMap()
        historyTileExperimentLog {
            "historyTileRenderPassProtection: action=begin mode=${presentationMode.logName} protectedBitmaps=${activeRefs.size}"
        }
    }

    private fun endRenderPassBitmapProtection() {
        val deferredReleases = deferredProtectedDisplayBitmapReleases?.values?.toList().orEmpty()
        val protectedBitmapCount = activeProtectedDisplayBitmapRefs?.size ?: 0
        activeProtectedDisplayBitmapRefs = null
        deferredProtectedDisplayBitmapReleases = null
        deferredProtectedDisplayBitmapBytes.set(0L)
        deferredReleases.forEach { release ->
            if (!release.bitmap.isRecycled) {
                recycleDisplayBitmapNow(
                    bitmap = release.bitmap,
                    reason = "renderPassProtectionEnd ${release.reason}",
                )
            }
        }
        if (protectedBitmapCount > 0 || deferredReleases.isNotEmpty()) {
            historyTileExperimentLog {
                "historyTileRenderPassProtection: action=end mode=${presentationMode.logName} protectedBitmaps=$protectedBitmapCount deferredReleases=${deferredReleases.size}"
            }
        }
    }

    private fun drainRetiredDisplayBitmaps(
        force: Boolean = false,
        trigger: String,
        minRenderFrameAge: Long = RETIRED_DISPLAY_BITMAP_MIN_RENDER_FRAME_AGE,
    ) {
        if (!presentationMode.usesRetireQueue) {
            return
        }
        val drainedCount = retiredDisplayBitmaps.drain(presentationRenderFrameId, force, minRenderFrameAge)
        if (drainedCount > 0 || force) {
            historyTileExperimentLog {
                "historyTileRetireQueue: action=drain mode=${presentationMode.logName} trigger=$trigger force=$force drained=$drainedCount remaining=${retiredDisplayBitmaps.size} renderFrame=$presentationRenderFrameId minRenderFrameAge=$minRenderFrameAge"
            }
        }
    }

    private fun drawPreparedTile(
        canvas: Canvas,
        state: InkHistoryRenderState,
        preparedTileDraw: PreparedTileDraw,
        visibleBounds: RectF,
        staleTiles: MutableList<HistoryRenderTile>,
        renderedVisibleTileCountByStrokeId: MutableMap<Int, Int>,
        frameFingerprintSamples: MutableList<FrameFingerprintSample>?,
    ) {
        val tile = preparedTileDraw.tile
        val obtained = preparedTileDraw.obtained
        val drawParams = preparedTileDraw.drawParams
        val tileStrokeIds = preparedTileDraw.tileStrokeIds
        val fullyVisible = preparedTileDraw.fullyVisible
        val saveCount = canvas.save()
        try {
            canvas.clipRect(visibleBounds)
            drawVisibleTileBitmap(
                canvas = canvas,
                bitmap = obtained.snapshot.bitmap,
                sourceRect = drawParams.sourceRect,
                destinationRect = drawParams.destinationRect,
            )
            if (historyTileVisualOverlayEnabled) {
                drawHistoryTileVisualOverlay(
                    canvas = canvas,
                    tile = tile,
                    destinationRect = drawParams.destinationRect,
                    classification = drawClassification(obtained),
                    fullyVisible = fullyVisible,
                )
            }
        } finally {
            canvas.restoreToCount(saveCount)
        }
        debugHistoryTileLog {
            "historyTileDraw: frame=${state.historyFrameId} mode=${presentationMode.logName} class=${drawClassification(obtained)} ${tileSummary(tile)} bitmap=${bitmapSummary(obtained.snapshot.bitmap)} snapshotRevision=${obtained.snapshot.contentRevision} stateRevision=${state.contentRevision} renderedStrokeCount=${obtained.snapshot.renderedStrokeIds.size} sourceRect=${drawParams.sourceRect} destinationRect=${drawParams.destinationRect} fullyVisible=$fullyVisible clipped=${!fullyVisible} visibleBounds=$visibleBounds"
        }
        if (historyTileExperimentLogsEnabled) {
            val classification = drawClassification(obtained)
            val bitmapFp = bitmapFingerprint(obtained.snapshot.bitmap)
            val srcFp = sourceRectFingerprint(obtained.snapshot.bitmap, drawParams.sourceRect)
            val srcCoverage = sourceRectCoverageSummary(obtained.snapshot.bitmap, drawParams.sourceRect)
            val strokeHash = strokeIdHash(tileStrokeIds)
            frameFingerprintSamples?.add(
                FrameFingerprintSample(
                    classification = classification,
                    srcFingerprint = srcFp,
                    bitmapFingerprint = bitmapFp,
                    strokeIdHash = strokeHash,
                )
            )
            if (shouldSampleTileDrawTraceLog()) {
                Log.d(
                    LONG_NOTE_INK_EXPERIMENT_TAG,
                    "historyTileDrawTrace: frame=${state.historyFrameId} mode=${presentationMode.logName} class=$classification ${tileSummary(tile)} bitmap=${bitmapSummary(obtained.snapshot.bitmap)} bitmapFp=$bitmapFp srcFp=$srcFp srcCoverage=$srcCoverage strokeIdHash=$strokeHash snapshotRevision=${obtained.snapshot.contentRevision} stateRevision=${state.contentRevision} sourceRect=${drawParams.sourceRect} destinationRect=${drawParams.destinationRect} fullyVisible=$fullyVisible clipped=${!fullyVisible} visibleBounds=$visibleBounds"
                )
            }
        }
        if (!obtained.currentForRequestedKey) {
            staleTiles += tile
        }
        if (obtained.currentForRequestedKey) {
            obtained.snapshot.renderedStrokeIds.forEach { strokeId ->
                if (strokeId in tileStrokeIds) {
                    renderedVisibleTileCountByStrokeId[strokeId] = (renderedVisibleTileCountByStrokeId[strokeId] ?: 0) + 1
                }
            }
        }
    }

    private fun drawReusableCoverageCachedTiles(
        canvas: Canvas,
        state: InkHistoryRenderState,
        visibleDocumentRect: RectF,
        visibleBounds: RectF,
        documentBounds: RectF,
        currentVisibleTiles: List<HistoryRenderTile>,
        currentScaleBucket: Float,
        stableScaleBucket: Float,
        snapToPixels: Boolean,
        diagnostics: RenderPassDiagnostics,
        skipReuseDrawingForExactRequest: Boolean,
        retainedPresentationSnapshots: Collection<TileSnapshot>,
        presentationOwnedTileCoordinates: Set<Triple<Long, Int, Int>>,
    ): ViewportCatchUpPriorityPlan {
        val (documentWidthPx, documentHeightPx) = resolveTileDocumentDimensions(state, visibleDocumentRect)
        val reuseContextKey = buildTileReuseContextKey(
            state = state,
            documentWidthPx = documentWidthPx,
            documentHeightPx = documentHeightPx,
        )
        val cachedRelevantSnapshots = synchronized(cache) {
            cache.snapshot().values
                .asSequence()
                .filter { snapshot ->
                    !snapshot.bitmap.isRecycled &&
                        snapshot.reuseContextKey == reuseContextKey &&
                        RectF.intersects(snapshot.coreDocumentRect, visibleDocumentRect)
                }
                .toList()
        }
        // A retained presentation is the last known complete display composition. It must be the
        // first reuse source during a settle handoff, rather than relying on cache scan order or
        // a target tile key that necessarily changes with the exact scale bucket.
        val retainedRelevantSnapshots = retainedPresentationSnapshots.filter { snapshot ->
            !snapshot.bitmap.isRecycled &&
                snapshot.reuseContextKey == reuseContextKey &&
                RectF.intersects(snapshot.coreDocumentRect, visibleDocumentRect) &&
                isSnapshotCurrentForReuse(state, snapshot) &&
                !requiresAppendRevisionUpgrade(state, snapshot)
        }
        val relevantSnapshots = retainedRelevantSnapshots + cachedRelevantSnapshots.filter { cached ->
            retainedRelevantSnapshots.none { retained -> retained.bitmap === cached.bitmap }
        }
        val reusableCandidates = relevantSnapshots.mapNotNull { snapshot ->
                if (!isSnapshotCurrentForReuse(state, snapshot) ||
                    requiresAppendRevisionUpgrade(state, snapshot)
                ) return@mapNotNull null
                HistoryTileDisplayQualityPolicy.Candidate(
                    value = snapshot,
                    scaleBucket = snapshot.scaleBucket,
                    currentForTile = true,
                )
            }
        val retainedBitmaps = IdentityHashMap<Bitmap, Boolean>().apply {
            retainedRelevantSnapshots.forEach { snapshot -> put(snapshot.bitmap, true) }
        }
        val reusableSnapshots = displayQualityPolicy.rankCandidates(
            candidates = reusableCandidates.filter { candidate -> retainedBitmaps.containsKey(candidate.value.bitmap) },
            targetScaleBucket = currentScaleBucket,
            liveViewportScale = state.viewportTransform.safeScale,
        ).map { it.value } + displayQualityPolicy.rankCandidates(
            candidates = reusableCandidates.filterNot { candidate -> retainedBitmaps.containsKey(candidate.value.bitmap) },
            targetScaleBucket = currentScaleBucket,
            liveViewportScale = state.viewportTransform.safeScale,
        ).map { it.value }
        // [reusableSnapshots] is already ordered by effective display quality. A lower raw bucket
        // may still satisfy the shared floor, so raw scale alone must not exclude it from the union.
        val higherQualityCoverageSnapshots = reusableSnapshots
        val coveredByReusableCoverageTileCoordinates = linkedSetOf<Triple<Long, Int, Int>>()
        val fullyCoveredVisibleTileDocumentRects = linkedMapOf<Triple<Long, Int, Int>, RectF>()
        val skippedByHigherQualityOverlapTileCoordinates = linkedSetOf<Triple<Long, Int, Int>>()
        val reusableCoverageWithQualityDebtTileCoordinates = linkedSetOf<Triple<Long, Int, Int>>()
        val reusableCoverageAtRequestedQualityTileCoordinates = linkedSetOf<Triple<Long, Int, Int>>()
        val uncoveredVisibleTiles = currentVisibleTiles.filter { tile ->
            // Existing target-exact snapshots stay on normal presentation. Reusable coverage only
            // takes ownership where it prevents a target cache miss from becoming transparent.
            if (hasExactCurrentTileSnapshot(
                    state = state,
                    tile = tile,
                    documentBounds = documentBounds,
                    scaleBucket = currentScaleBucket,
                )
            ) {
                return@filter false
            }
            val visibleTileDocumentRect = documentRectIntersection(tile.documentRect, visibleDocumentRect)
                ?: return@filter false
            val tileCoordinates = tile.coordinate()
            val requestedQualityCoverage = isDocumentRectCoveredByReusableSnapshots(
                documentRect = visibleTileDocumentRect,
                reusableSnapshots = reusableSnapshots.filter { snapshot ->
                    displayQualityPolicy.meetsRequestedBitmapQuality(
                        candidateScaleBucket = snapshot.scaleBucket,
                        requestedScaleBucket = currentScaleBucket,
                    )
                },
            )
            val coveredByHigherQualityReuse = isDocumentRectCoveredByReusableSnapshots(
                documentRect = visibleTileDocumentRect,
                reusableSnapshots = higherQualityCoverageSnapshots,
            )
            if (coveredByHigherQualityReuse) {
                coveredByReusableCoverageTileCoordinates += tileCoordinates
                fullyCoveredVisibleTileDocumentRects[tileCoordinates] = RectF(visibleTileDocumentRect)
                if (requestedQualityCoverage) {
                    reusableCoverageAtRequestedQualityTileCoordinates += tileCoordinates
                } else {
                    reusableCoverageWithQualityDebtTileCoordinates += tileCoordinates
                }
                return@filter false
            }
            val overlappedByHigherQualityReuse = isDocumentRectOverlappedByReusableSnapshots(
                documentRect = visibleTileDocumentRect,
                reusableSnapshots = higherQualityCoverageSnapshots,
            )
            if (overlappedByHigherQualityReuse) {
                // A partial overlap cannot own a target tile. It remains eligible for exact
                // coverage work, and reuse drawing below is clipped away from this tile so
                // translucent ink is never composited twice.
                return@filter !hasExactCurrentTileSnapshot(
                    state = state,
                    tile = tile,
                    documentBounds = documentBounds,
                    scaleBucket = currentScaleBucket,
                )
            }
            !hasExactCurrentTileSnapshot(
                state = state,
                tile = tile,
                documentBounds = documentBounds,
                scaleBucket = currentScaleBucket,
            )
        }
        debugHistoryTileLog {
            val reusableCountByScale = reusableSnapshots.groupingBy { it.scaleBucket }.eachCount()
            "historyTileReusableCoveragePass: frame=${state.historyFrameId} mode=${presentationMode.logName} qualityFloor=${HistoryTileQualityContract.MIN_VISIBLE_EFFECTIVE_DENSITY} sourceScaleBucket<=$stableScaleBucket currentScaleBucket=$currentScaleBucket reused=${reusableSnapshots.size} reusedByScale=$reusableCountByScale visibleCurrent=${currentVisibleTiles.size} visibleCurrentRange=${currentVisibleTiles.tileRangeSummary()} covered=${coveredByReusableCoverageTileCoordinates.size} requestedQualityCovered=${reusableCoverageAtRequestedQualityTileCoordinates.size} qualityDebtCovered=${reusableCoverageWithQualityDebtTileCoordinates.size} skippedByHigherQualityOverlap=${skippedByHigherQualityOverlapTileCoordinates.size} uncoveredVisible=${uncoveredVisibleTiles.size} uncoveredVisibleRange=${uncoveredVisibleTiles.tileRangeSummary()} viewportRect=$visibleDocumentRect"
        }
        historyTileExperimentLog {
            val uncoveredSamples = uncoveredVisibleTiles.take(8).joinToString(prefix = "[", postfix = "]") { "${it.tileX},${it.tileY}" }
            val skippedByHigherQualityOverlapSamples = skippedByHigherQualityOverlapTileCoordinates.take(8).joinToString(prefix = "[", postfix = "]") { "${it.first}:${it.second},${it.third}" }
            "historyTileReusableCoverage: frame=${state.historyFrameId} coverage=visibleUnion covered=${coveredByReusableCoverageTileCoordinates.size} requestedQualityCovered=${reusableCoverageAtRequestedQualityTileCoordinates.size} qualityDebtCovered=${reusableCoverageWithQualityDebtTileCoordinates.size} skippedByHigherQualityOverlap=${skippedByHigherQualityOverlapTileCoordinates.size} skippedByHigherQualityOverlapSamples=$skippedByHigherQualityOverlapSamples uncoveredVisible=${uncoveredVisibleTiles.size} uncoveredSamples=$uncoveredSamples reusableSnapshots=${reusableSnapshots.size} cacheByTier=${cacheTierSummary()} cacheBytesByTier=${cacheTierBytesSummary()}"
        }

        val nonOverlappingDrawFragments = ArrayList<Pair<TileSnapshot, RectF>>()
        val coveredDocumentRectsByPage = linkedMapOf<Long, MutableList<RectF>>()
        val reusableSnapshotsForDrawing = if (skipReuseDrawingForExactRequest) emptyList() else reusableSnapshots
        reusableSnapshotsForDrawing.forEach { snapshot ->
            val coveredRects = coveredDocumentRectsByPage.getOrPut(snapshot.pageId) { ArrayList() }
            fullyCoveredVisibleTileDocumentRects.forEach { (tileCoordinates, fullyCoveredTileRect) ->
                if (tileCoordinates.first != snapshot.pageId) return@forEach
                if (tileCoordinates in presentationOwnedTileCoordinates) return@forEach
                val visibleSnapshotRect = documentRectIntersection(snapshot.coreDocumentRect, fullyCoveredTileRect)
                    ?: return@forEach
                subtractCoveredDocumentRects(
                    sourceRect = visibleSnapshotRect,
                    coveredRects = coveredRects,
                ).forEach { fragment ->
                    nonOverlappingDrawFragments += snapshot to fragment
                    coveredRects += RectF(fragment)
                }
            }
        }

        if (nonOverlappingDrawFragments.isNotEmpty()) {
            val saveCount = canvas.save()
            try {
                canvas.clipRect(visibleBounds)
                // Candidates are ordered from highest to lowest density. Lower-density snapshots
                // only fill document fragments not already covered, so translucent ink is never
                // accumulated by overlapping scale buckets.
                nonOverlappingDrawFragments.forEach { (snapshot, fragment) ->
                    val destinationRect = documentRectToScreenRect(
                        documentRect = fragment,
                        viewportTransform = state.viewportTransform,
                        snapToPixels = snapToPixels,
                    )
                    val sourceRect = coreSourceRect(
                        coreDocumentRect = fragment,
                        renderDocumentRect = snapshot.renderDocumentRect,
                        bitmap = snapshot.bitmap,
                    )
                    val drawParams = when {
                        sourceRect.isEmpty || destinationRect.width() <= 0f || destinationRect.height() <= 0f -> null
                        !RectF.intersects(destinationRect, visibleBounds) -> null
                        else -> visibleTileDrawParams(
                            sourceRect = sourceRect,
                            destinationRect = destinationRect,
                            visibleBounds = visibleBounds,
                        )
                    } ?: return@forEach
                    drawVisibleTileBitmap(
                        canvas = canvas,
                        bitmap = snapshot.bitmap,
                        sourceRect = drawParams.sourceRect,
                        destinationRect = drawParams.destinationRect,
                    )
                    recordVisibleEffectiveDensity(
                        diagnostics = diagnostics,
                        snapshotScaleBucket = snapshot.scaleBucket,
                        liveViewportScale = state.viewportTransform.safeScale,
                    )
                    debugHistoryTileLog {
                        "historyTileZoomReuseDraw: frame=${state.historyFrameId} mode=${presentationMode.logName} tile=(${snapshot.tileX},${snapshot.tileY}) sourceScaleBucket=${snapshot.scaleBucket} coreDocRect=${snapshot.coreDocumentRect} fragmentDocRect=$fragment sourceRect=${drawParams.sourceRect} destinationRect=${drawParams.destinationRect}"
                    }
                }
            } finally {
                canvas.restoreToCount(saveCount)
            }
        }

        return ViewportCatchUpPriorityPlan(
            tileCoordinates = emptySet(),
            synchronousTileBudget = 0,
            coveredByReusableCoverageTileCoordinates = coveredByReusableCoverageTileCoordinates,
            skippedByHigherQualityOverlapTileCoordinates = skippedByHigherQualityOverlapTileCoordinates,
            reusableCoverageWithQualityDebtTileCoordinates = reusableCoverageWithQualityDebtTileCoordinates,
            reusableCoverageAtRequestedQualityTileCoordinates = reusableCoverageAtRequestedQualityTileCoordinates,
        )
    }

    private fun subtractCoveredDocumentRects(
        sourceRect: RectF,
        coveredRects: List<RectF>,
    ): List<RectF> {
        var remaining = listOf(RectF(sourceRect))
        coveredRects.forEach { coveredRect ->
            if (remaining.isEmpty()) return emptyList()
            remaining = remaining.flatMap { fragment ->
                subtractDocumentRect(fragment, coveredRect)
            }
        }
        return remaining
    }

    private fun subtractDocumentRect(sourceRect: RectF, coveredRect: RectF): List<RectF> {
        val overlap = documentRectIntersection(sourceRect, coveredRect) ?: return listOf(RectF(sourceRect))
        if (overlap.width() <= 0.001f || overlap.height() <= 0.001f) {
            return listOf(RectF(sourceRect))
        }
        return buildList(4) {
            addNonEmptyDocumentRect(sourceRect.left, sourceRect.top, sourceRect.right, overlap.top)
            addNonEmptyDocumentRect(sourceRect.left, overlap.bottom, sourceRect.right, sourceRect.bottom)
            addNonEmptyDocumentRect(sourceRect.left, overlap.top, overlap.left, overlap.bottom)
            addNonEmptyDocumentRect(overlap.right, overlap.top, sourceRect.right, overlap.bottom)
        }
    }

    private fun MutableList<RectF>.addNonEmptyDocumentRect(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
    ) {
        if (right - left > 0.001f && bottom - top > 0.001f) {
            add(RectF(left, top, right, bottom))
        }
    }

    private fun isDocumentRectCoveredByReusableSnapshots(
        documentRect: RectF,
        reusableSnapshots: List<TileSnapshot>,
    ): Boolean {
        if (documentRect.width() <= 0f || documentRect.height() <= 0f) {
            return true
        }
        val clippedSnapshotRects = reusableSnapshots.mapNotNull { snapshot ->
            documentRectIntersection(snapshot.coreDocumentRect, documentRect)
        }
        if (clippedSnapshotRects.isEmpty()) {
            return false
        }
        val xEdges = ArrayList<Float>(clippedSnapshotRects.size * 2 + 2)
        xEdges += documentRect.left
        xEdges += documentRect.right
        clippedSnapshotRects.forEach { rect ->
            xEdges += rect.left
            xEdges += rect.right
        }
        val sortedXEdges = sortedDistinctEdges(xEdges)
        for (index in 0 until sortedXEdges.lastIndex) {
            val slabLeft = sortedXEdges[index]
            val slabRight = sortedXEdges[index + 1]
            if (slabRight <= slabLeft + 0.001f) {
                continue
            }
            val yIntervals = clippedSnapshotRects
                .asSequence()
                .filter { rect -> rect.left <= slabLeft + 0.001f && rect.right >= slabRight - 0.001f }
                .map { rect -> rect.top to rect.bottom }
                .sortedBy { it.first }
                .toList()
            var coveredBottom = documentRect.top
            for ((top, bottom) in yIntervals) {
                if (bottom <= coveredBottom + 0.001f) {
                    continue
                }
                if (top > coveredBottom + 0.001f) {
                    return false
                }
                coveredBottom = coveredBottom.coerceAtLeast(bottom)
                if (coveredBottom >= documentRect.bottom - 0.001f) {
                    break
                }
            }
            if (coveredBottom < documentRect.bottom - 0.001f) {
                return false
            }
        }
        return true
    }

    private fun isDocumentRectOverlappedByReusableSnapshots(
        documentRect: RectF,
        reusableSnapshots: List<TileSnapshot>,
    ): Boolean {
        if (documentRect.width() <= 0f || documentRect.height() <= 0f) {
            return false
        }
        return reusableSnapshots.any { snapshot ->
            RectF.intersects(snapshot.coreDocumentRect, documentRect)
        }
    }

    private fun documentRectIntersection(left: RectF, right: RectF): RectF? {
        val intersectionLeft = left.left.coerceAtLeast(right.left)
        val intersectionTop = left.top.coerceAtLeast(right.top)
        val intersectionRight = left.right.coerceAtMost(right.right)
        val intersectionBottom = left.bottom.coerceAtMost(right.bottom)
        if (intersectionRight <= intersectionLeft + 0.001f || intersectionBottom <= intersectionTop + 0.001f) {
            return null
        }
        return RectF(intersectionLeft, intersectionTop, intersectionRight, intersectionBottom)
    }

    private fun sortedDistinctEdges(edges: List<Float>): List<Float> {
        return edges.sorted().fold(ArrayList<Float>(edges.size)) { distinctEdges, edge ->
            if (distinctEdges.isEmpty() || abs(edge - distinctEdges.last()) > 0.001f) {
                distinctEdges += edge
            }
            distinctEdges
        }
    }
    /**
     * Retains a finer current snapshot only when it covers the visible portion of the requested
     * tile. This preserves quality monotonicity without using a partial overlap as composition
     * ownership.
     */
    private fun findQualifiedSnapshotCoveringVisibleTile(
        state: InkHistoryRenderState,
        tile: HistoryRenderTile,
        selectedSnapshot: TileSnapshot,
        visibleDocumentRect: RectF,
    ): TileSnapshot? {
        val requiredRect = documentRectIntersection(tile.documentRect, visibleDocumentRect) ?: return null
        return synchronized(cache) {
            cache.snapshot().values
                .asSequence()
                .filter { snapshot ->
                    !snapshot.bitmap.isRecycled &&
                        snapshot.pageId == tile.pageId &&
                        snapshot.scaleBucket > selectedSnapshot.scaleBucket + 0.0001f &&
                        containsDocumentRect(snapshot.coreDocumentRect, requiredRect) &&
                        isSnapshotCurrentForReuse(state, snapshot) &&
                        displayQualityPolicy.isVisibleDensityQualified(
                            snapshot.scaleBucket,
                            state.viewportTransform.safeScale,
                        )
                }
                .maxByOrNull { it.scaleBucket }
        }
    }

    internal fun retiredDisplayBitmapCountForTest(): Int {
        return retiredDisplayBitmaps.size
    }

    internal fun detachedPresentationBitmapCountForTest(): Int {
        return detachedPresentationBitmaps.size
    }

    /** Exercises the cache-replacement ownership path with a currently presented snapshot. */
    internal fun replaceProtectedPresentationBitmapForTest(): Bitmap? {
        val (key, snapshot) = tilePresentationState.currentSnapshots().entries.firstOrNull { (key, snapshot) ->
            synchronized(cache) { cache.get(key)?.bitmap === snapshot.bitmap }
        } ?: return null
        val replacement = snapshot.bitmap.copy(
            snapshot.bitmap.config ?: Bitmap.Config.ARGB_8888,
            snapshot.bitmap.isMutable,
        )
        synchronized(cache) {
            cache.put(
                key = key,
                snapshot = snapshot.copy(bitmap = replacement),
                tier = HistoryPrefetchTier.CurrentPresentation,
            )
        }
        return snapshot.bitmap
    }

    private fun cacheScaleSummary(): Map<Float, Int> {
        return synchronized(cache) {
            cache.snapshot().values
                .groupingBy { it.scaleBucket }
                .eachCount()
                .toSortedMap()
        }
    }

    private fun cacheTierSummary(): Map<String, Int> {
        return synchronized(cache) {
            cache.tierSnapshot().values
                .groupingBy { it.label }
                .eachCount()
                .toSortedMap()
        }
    }

    internal fun cacheTierSummaryForTest(): Map<String, Int> {
        return cacheTierSummary()
    }

    internal fun cacheScaleSummaryForTest(): Map<Float, Int> {
        return cacheScaleSummary()
    }

    internal fun lastPrefetchPriorityForTest(): HistoryPrefetchPriority? = lastPrefetchPriority

    internal fun lastPrefetchSliceResultForTest(): HistoryPrefetchSliceResult? = lastPrefetchSliceResult

    internal fun prefetchSessionKeyForTest(): HistoryPrefetchSessionKey? = prefetchSession?.key

    internal fun prefetchSessionVisitedCountForTest(): Int = prefetchSession?.visitedCount() ?: 0

    internal fun prefetchSessionStopReasonForTest(): String? = prefetchSession?.stopReason

    internal fun prefetchAdmissionRejectedCountForTest(): Long = prefetchAdmissionRejectedCount

    internal fun prefetchRasterWithoutNetProgressCountForTest(): Long = prefetchRasterWithoutNetProgressCount

    internal fun zoomOutCoverageReadinessForTest(): HistoryZoomOutCoverageReadiness? =
        currentZoomOutCoverageReadiness

    internal fun zoomOutCoverageGuaranteedMinimumLiveScaleRatioForTest(): Float =
        currentZoomOutCoverageReadiness?.guaranteedMinimumLiveScaleRatio ?: 1f

    internal fun activeZoomOutCoverageGenerationForTest(): Long? =
        activeZoomOutCoveragePlan?.generationKey?.coverageAnchorGeneration

    internal fun buildingZoomOutCoverageGenerationForTest(): Long? =
        buildingZoomOutCoveragePlan?.generationKey?.coverageAnchorGeneration

    internal fun activeZoomOutCoverageAnchorForTest(): RectF? =
        activeZoomOutCoveragePlan?.anchorViewportRect?.toRectF()

    private fun cacheTierBytesSummary(): Map<String, Long> {
        return synchronized(cache) {
            val snapshotsByKey = cache.snapshot()
            val tiersByKey = cache.tierSnapshot()
            snapshotsByKey.entries
                .groupBy { (key, _) -> tiersByKey[key]?.label ?: "unknown" }
                .mapValues { (_, entries) ->
                    entries.sumOf { (_, snapshot) ->
                        runCatching { snapshot.bitmap.allocationByteCount.toLong() }.getOrDefault(0L)
                    }
                }
                .toSortedMap()
        }
    }

    private fun logHistoryTile(message: String) {
        if (historyTileExperimentLogsEnabled) {
            Log.d("LongNoteInk", message)
        }
    }

    private fun logStrokeQueryMetrics(message: String) {
        if (historyTileExperimentLogsEnabled && shouldSampleStrokeQueryLog()) {
            Log.d(LONG_NOTE_INK_EXPERIMENT_TAG, message)
        }
    }

    private fun shouldSampleStrokeQueryLog(): Boolean {
        strokeQueryLogCounter += 1
        return strokeQueryLogCounter == 1 || strokeQueryLogCounter % VERBOSE_STROKE_QUERY_LOG_SAMPLE_RATE == 0
    }

    private fun shouldSampleTileDrawTraceLog(): Boolean {
        tileDrawTraceLogCounter += 1
        return tileDrawTraceLogCounter == 1 || tileDrawTraceLogCounter % VERBOSE_TILE_DRAW_TRACE_LOG_SAMPLE_RATE == 0
    }

    private inline fun historyTileExperimentLog(crossinline message: () -> String) {
        if (historyTileExperimentLogsEnabled) {
            Log.d(LONG_NOTE_INK_EXPERIMENT_TAG, message())
        }
    }

    private inline fun debugHistoryTileLog(crossinline message: () -> String) {
        if (historyTileExperimentLogsEnabled) {
            Log.d(LONG_NOTE_INK_EXPERIMENT_TAG, message())
        }
    }

    private fun drawClassification(obtained: ObtainedTileSnapshot): String {
        return "${obtained.displayPath}/${if (obtained.currentForRequestedKey) "exact" else "fallback"}/${obtained.publishedBitmapScope}"
    }

    private fun bitmapSummary(bitmap: Bitmap): String {
        return HistoryTileDiagnostics.bitmapSummary(bitmap)
    }

    private fun bitmapFingerprint(bitmap: Bitmap): String {
        return HistoryTileDiagnostics.bitmapFingerprint(bitmap)
    }

    private fun sourceRectFingerprint(bitmap: Bitmap, sourceRect: Rect): String {
        val generationId = runCatching { bitmap.generationId }.getOrDefault(-1)
        if (bitmap.isRecycled) {
            return "g=$generationId/sr=recycled/a=?"
        }
        if (sourceRect.isEmpty) {
            return "g=$generationId/sr=empty/a=0/0"
        }
        val left = sourceRect.left.coerceIn(0, bitmap.width - 1)
        val top = sourceRect.top.coerceIn(0, bitmap.height - 1)
        val right = sourceRect.right.coerceIn(left + 1, bitmap.width)
        val bottom = sourceRect.bottom.coerceIn(top + 1, bitmap.height)
        val width = right - left
        val height = bottom - top
        val sampleXs = listOf(0, width / 4, width / 2, (width * 3) / 4, width - 1)
            .map { left + it.coerceIn(0, width - 1) }
            .distinct()
        val sampleYs = listOf(0, height / 4, height / 2, (height * 3) / 4, height - 1)
            .map { top + it.coerceIn(0, height - 1) }
            .distinct()
        var hash = 0x811C9DC5.toInt()
        var transparentCount = 0
        var sampleCount = 0
        for (sampleY in sampleYs) {
            for (sampleX in sampleXs) {
                val pixel = runCatching { bitmap.getPixel(sampleX, sampleY) }
                    .getOrElse {
                        return "g=$generationId/sr=err/a=?"
                    }
                hash = (hash xor pixel) * 16777619
                if (Color.alpha(pixel) == 0) {
                    transparentCount += 1
                }
                sampleCount += 1
            }
        }
        return "g=$generationId/sr=${unsignedHex(hash)}/a=$transparentCount/$sampleCount"
    }

    private fun sourceRectCoverageSummary(bitmap: Bitmap, sourceRect: Rect): String {
        if (bitmap.isRecycled) {
            return "cov=recycled"
        }
        if (sourceRect.isEmpty) {
            return "cov=empty"
        }
        val left = sourceRect.left.coerceIn(0, bitmap.width - 1)
        val top = sourceRect.top.coerceIn(0, bitmap.height - 1)
        val right = sourceRect.right.coerceIn(left + 1, bitmap.width)
        val bottom = sourceRect.bottom.coerceIn(top + 1, bitmap.height)
        var minX = Int.MAX_VALUE
        var minY = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE
        var maxY = Int.MIN_VALUE
        var opaqueCount = 0
        val sampleXs = listOf(0, (right - left) / 4, (right - left) / 2, ((right - left) * 3) / 4, right - left - 1)
            .map { left + it.coerceIn(0, right - left - 1) }
            .distinct()
        val sampleYs = listOf(0, (bottom - top) / 4, (bottom - top) / 2, ((bottom - top) * 3) / 4, bottom - top - 1)
            .map { top + it.coerceIn(0, bottom - top - 1) }
            .distinct()
        for (sampleY in sampleYs) {
            for (sampleX in sampleXs) {
                val pixel = runCatching { bitmap.getPixel(sampleX, sampleY) }.getOrNull() ?: return "cov=err"
                if (Color.alpha(pixel) != 0) {
                    opaqueCount += 1
                    minX = minOf(minX, sampleX - left)
                    minY = minOf(minY, sampleY - top)
                    maxX = maxOf(maxX, sampleX - left)
                    maxY = maxOf(maxY, sampleY - top)
                }
            }
        }
        return if (opaqueCount == 0) {
            "cov=transparent"
        } else {
            "cov=l$minX,t$minY,r$maxX,b$maxY,o=$opaqueCount/${sampleXs.size * sampleYs.size}"
        }
    }

    private fun bitmapFingerprintOrNone(bitmap: Bitmap?): String {
        return bitmap?.let(::bitmapFingerprint) ?: "none"
    }

    private fun strokeIdHash(strokeIds: Set<Int>): String {
        if (strokeIds.isEmpty()) {
            return "count=0/h=00000000"
        }
        var hash = 0x811C9DC5.toInt()
        strokeIds.toList().sorted().forEach { strokeId ->
            hash = (hash xor strokeId) * 16777619
        }
        return "count=${strokeIds.size}/h=${unsignedHex(hash)}"
    }

    private fun unsignedHex(value: Int): String {
        return java.lang.Long.toHexString(value.toLong() and 0xffffffffL).padStart(8, '0')
    }

    private fun buildFrameFingerprintSummary(
        frameId: Long,
        visibleTileCount: Int,
        samples: List<FrameFingerprintSample>,
    ): String {
        fun uniqueCount(selector: (FrameFingerprintSample) -> String): Int {
            return samples.map(selector).toSet().size
        }

        fun uniqueCountForClass(prefix: String, selector: (FrameFingerprintSample) -> String): Int {
            return samples.filter { it.classification.startsWith(prefix) }.map(selector).toSet().size
        }

        fun duplicateSummary(selector: (FrameFingerprintSample) -> String): String {
            val duplicates = samples.groupingBy(selector).eachCount()
                .filterValues { it > 1 }
                .entries
                .sortedByDescending { it.value }
                .take(3)
            return if (duplicates.isEmpty()) {
                "none"
            } else {
                duplicates.joinToString("|") { (key, count) -> "$key*$count" }
            }
        }

        return "historyTileFrameFingerprintSummary: frame=$frameId visible=$visibleTileCount samples=${samples.size} srcFpUnique=${uniqueCount { it.srcFingerprint }} bitmapFpUnique=${uniqueCount { it.bitmapFingerprint }} strokeHashUnique=${uniqueCount { it.strokeIdHash }} renderedCurrentSrcFpUnique=${uniqueCountForClass("renderedCurrent") { it.srcFingerprint }} exactHitSrcFpUnique=${uniqueCountForClass("exactHit") { it.srcFingerprint }} duplicateSrcFp=${duplicateSummary { it.srcFingerprint }} duplicateBitmapFp=${duplicateSummary { it.bitmapFingerprint }} duplicateStrokeHash=${duplicateSummary { it.strokeIdHash }}"
    }

    private fun tileKeySummary(key: TileKey): String {
        return "tile=(${key.fallbackKey.tileX},${key.fallbackKey.tileY}) scaleBucket=${Float.fromBits(key.fallbackKey.scaleBucketBits)} render=${Float.fromBits(key.fallbackKey.tileDocWidthBits)}x${Float.fromBits(key.fallbackKey.tileDocHeightBits)}"
    }

    private fun logViewportTileAnomalies(
        canvas: Canvas,
        state: InkHistoryRenderState,
        visibleTiles: List<HistoryRenderTile>,
        skippedTiles: List<HistoryRenderTile>,
        staleTiles: List<HistoryRenderTile>,
        useCachedTilesOnly: Boolean,
        scaleBucket: Float,
    ) {
        if (skippedTiles.isEmpty() && staleTiles.isEmpty()) {
            return
        }
        val leftEdgeSkipped = skippedTiles.filter { it.screenRect.intersectsVerticalEdge(0f) }
        val rightEdgeSkipped = skippedTiles.filter { it.screenRect.intersectsVerticalEdge(canvas.width.toFloat()) }
        val leftEdgeStale = staleTiles.filter { it.screenRect.intersectsVerticalEdge(0f) }
        val rightEdgeStale = staleTiles.filter { it.screenRect.intersectsVerticalEdge(canvas.width.toFloat()) }
        val visibleRangeSummary = visibleTiles.tileRangeSummary()
        val skippedSummary = skippedTiles.take(4).joinToString(" | ") { tileSummary(it) }
        val staleSummary = staleTiles.take(4).joinToString(" | ") { tileSummary(it) }
        logHistoryTile(
            "frame=${state.historyFrameId} historyViewportTiles: visible=${visibleTiles.size} range=$visibleRangeSummary skipped=${skippedTiles.size} stale=${staleTiles.size} leftSkipped=${leftEdgeSkipped.size} rightSkipped=${rightEdgeSkipped.size} leftStale=${leftEdgeStale.size} rightStale=${rightEdgeStale.size} cacheOnly=$useCachedTilesOnly interacting=${state.isInteracting} interaction=${state.viewportInteraction} fastScroll=${state.isFastScrolling} zoomOut=${state.pdfZoomingOutActive} scaleUnsettled=${state.viewportScaleUnsettled} deferCacheMisses=${state.deferCacheMisses} renderScaleBucket=$scaleBucket viewportRect=${state.viewportRect} skippedTiles=$skippedSummary staleTiles=$staleSummary"
        )
    }

    private fun logHistoryTileFrameSummary(
        state: InkHistoryRenderState,
        visibleTiles: List<HistoryRenderTile>,
        skippedTiles: List<HistoryRenderTile>,
        staleTiles: List<HistoryRenderTile>,
        diagnostics: RenderPassDiagnostics,
        protectedVisibleTileCount: Int,
        protectedVisibleBytesKb: Int,
        cacheOverBudgetKb: Int,
    ) {
        val protectedPageCount = buildSet {
            addAll(currentVisibleProtectionSet?.fencesByPage?.keys.orEmpty())
            addAll(previousVisibleProtectionSet?.fencesByPage?.keys.orEmpty())
        }.size
        logHistoryTile(
            "historyQualitySummary: frame=${state.historyFrameId} qualityFloor=${HistoryTileQualityContract.MIN_VISIBLE_EFFECTIVE_DENSITY} minimumVisibleEffectiveDensity=${diagnostics.minimumVisibleEffectiveDensity} belowQualityFloorVisibleCount=${diagnostics.belowVisibleDensityFloorCount} rejectedBelowDensity=${diagnostics.visibleBelowDensityTileCount}"
        )
        logHistoryTile(
            "historyZoomGapSummary: frame=${state.historyFrameId} direction=${diagnostics.zoomDirection} candidates=${diagnostics.zoomGapCandidateCount} reusable=${diagnostics.reusableCoverageCount} fallback=${diagnostics.fallbackCoverageCount} noDisplayCandidate=${diagnostics.noDisplayCandidateCount} recoveryAttempted=${diagnostics.zoomGapRecoveryAttemptedCount} recoverySkippedReason=${diagnostics.zoomGapRecoverySkippedReason} recoveryRendered=${diagnostics.zoomGapRecoveryRenderedCount} recoveryScaleBucket=${diagnostics.zoomGapRecoveryScaleBucket} cacheRejected=${diagnostics.zoomGapRecoveryCacheRejectedCount} cacheCleaned=${diagnostics.zoomGapRecoveryCacheCleanedCount}"
        )
        logHistoryTile(
            "historyFrameSummary: frame=${state.historyFrameId} mode=${presentationMode.logName} visible=${visibleTiles.size} range=${visibleTiles.tileRangeSummary()} ink=${diagnostics.visibleInkTileCount} empty=${diagnostics.visibleEmptyTileCount} renderedCurrent=${diagnostics.renderedCurrentCount} exactHit=${diagnostics.exactHitCount} fallback075=${diagnostics.fallback075Count} fallback05=${diagnostics.fallback05Count} coverageCriticalPan=${diagnostics.coverageCriticalPanRenderCount} rasterDeferredEstimated=${diagnostics.rasterDeferredByEstimatedCostCount} cacheMissSkip=${diagnostics.cacheMissSkipCount} staleRejected=${diagnostics.visibleStaleRejectedTileCount} belowDensity=${diagnostics.visibleBelowDensityTileCount} transparentForCorrectness=${diagnostics.visibleTransparentForCorrectnessTileCount} qualityMiss=${diagnostics.visibleQualityMissTileCount} minimumVisibleEffectiveDensity=${diagnostics.minimumVisibleEffectiveDensity} appendSafeComposite=${diagnostics.appendSafeCompositeTileCount} uncovered=${diagnostics.visibleUncoveredTileCount} fallbackVisible=${diagnostics.visibleFallbackTileCount} exactMiss=${diagnostics.visibleExactMissTileCount} protectedPages=$protectedPageCount protectedVisibleTiles=$protectedVisibleTileCount protectedVisibleBytesKb=$protectedVisibleBytesKb cacheSizeKb=${cache.size()} cacheSoftBudgetKb=${cache.maxSize()} cacheOverBudgetKb=$cacheOverBudgetKb cacheTrimBlockedByProtection=${lastCacheTrimResult.blockedByProtectedEntries} nonVisiblePrefetchSuppressedByOverflow=$nonVisiblePrefetchSuppressedByOverflow skipped=${skippedTiles.size} stale=${staleTiles.size} interacting=${state.isInteracting} interaction=${state.viewportInteraction} fastScroll=${state.isFastScrolling} zoomOut=${state.pdfZoomingOutActive} scaleUnsettled=${state.viewportScaleUnsettled} newTileRendersSuppressed=${state.shouldSuppressNewHistoryTileRenders()} historyRenderScaleBucket=${state.historyRenderScaleBucket ?: state.renderScaleBucket ?: state.viewportTransform.safeScale} stableRenderScaleBucket=${state.renderScaleBucket} viewportRect=${state.viewportRect}"
        )
        historyTileExperimentLog {
            "historyTileCacheByTier: frame=${state.historyFrameId} cacheByTier=${cacheTierSummary()} cacheByScale=${cacheScaleSummary()} cacheBytesByTier=${cacheTierBytesSummary()} bytes=${cache.size() * 1024L}/${cache.maxSize() * 1024L}"
        }
    }

    private fun buildTileKey(
        state: InkHistoryRenderState,
        renderDocumentRect: RectF,
        scaleBucket: Float,
        tileX: Int,
        tileY: Int,
        pageId: Long = 0L,
    ): TileKey {
        val (documentWidthPx, documentHeightPx) = resolveTileDocumentDimensions(state, renderDocumentRect)
        return TileKey(
            fallbackKey = TileFallbackKey(
                reuseContextKey = buildTileReuseContextKey(state, documentWidthPx, documentHeightPx),
                pageId = pageId,
                scaleBucketBits = scaleBucket.toBits(),
                tileX = tileX,
                tileY = tileY,
                tileDocWidthBits = renderDocumentRect.width().toBits(),
                tileDocHeightBits = renderDocumentRect.height().toBits(),
            )
        )
    }

    private fun resolveTileDocumentDimensions(state: InkHistoryRenderState, fallbackRenderDocumentRect: RectF): Pair<Float, Float> {
        val pageLayout = state.pageLayout
        val canvasDimensions = state.canvasDimensions
        val documentWidthPx = pageLayout?.documentWidthPx
            ?: canvasDimensions?.width?.toFloat()
            ?: state.canvasConfig.dimensions?.width?.toFloat()
            ?: fallbackRenderDocumentRect.right
        val documentHeightPx = pageLayout?.documentHeightPx
            ?: canvasDimensions?.height?.toFloat()
            ?: state.canvasConfig.dimensions?.height?.toFloat()
            ?: fallbackRenderDocumentRect.bottom
        return documentWidthPx to documentHeightPx
    }

    private fun buildTileReuseContextKey(
        state: InkHistoryRenderState,
        documentWidthPx: Float,
        documentHeightPx: Float,
    ): TileReuseContextKey {
        return TileReuseContextKey(
            hiddenStrokeIdsHash = state.hiddenStrokeIds.hashCode(),
            drawingDataIdentityHash = state.drawingData?.let { System.identityHashCode(it) } ?: 0,
            hiddenStrokeIds = state.hiddenStrokeIds.toSet(),
            documentWidthBits = documentWidthPx.toBits(),
            documentHeightBits = documentHeightPx.toBits(),
            pageLayoutRenderSignature = state.pageLayout?.renderSignature ?: 0,
            canvasGeometrySignature = 31 * state.canvasConfig.hashCode() + (state.canvasDimensions?.hashCode() ?: 0),
        )
    }

    private fun tileReuseContextKey(
        state: InkHistoryRenderState,
        documentRect: RectF,
    ): TileReuseContextKey {
        val (documentWidthPx, documentHeightPx) = resolveTileDocumentDimensions(state, documentRect)
        return buildTileReuseContextKey(state, documentWidthPx, documentHeightPx)
    }

    private fun bucketScale(scale: Float): Float {
        val stepped = ceil(scale / scaleBucketStep).toInt().coerceAtLeast(1) * scaleBucketStep
        return stepped.coerceAtLeast(scaleBucketStep)
    }

    private fun resolvePageRect(state: InkHistoryRenderState, stroke: Stroke): RectF? {
        return StrokeSpaceHelper.resolvePageRect(
            stroke = stroke,
            pageLayout = state.pageLayout,
            canvasDimensions = state.canvasDimensions,
            canvasConfig = state.canvasConfig,
        )
    }

    private fun renderableStrokeIdsForTile(state: InkHistoryRenderState, renderDocumentRect: RectF): Set<Int> {
        return renderableStrokesForTile(state, renderDocumentRect).mapTo(linkedSetOf()) { it.id }
    }

    private fun renderableStrokesForTile(state: InkHistoryRenderState, renderDocumentRect: RectF): List<Stroke> {
        val drawingData = state.drawingData ?: return emptyList()
        val readLock = drawingData.lock.readLock()
        readLock.lock()
        try {
            val pageLayout = state.pageLayout
            if (pageLayout != null) {
                val strokes = ArrayList<Stroke>()
                var candidateStrokeCount = 0
                // Long notes should avoid scanning every page for each visible tile.
                pageLayout.visiblePageSpecs(renderDocumentRect).forEach { pageSpec ->
                    val pageRect = pageLayout.pageRect(pageSpec)
                    if (!intersects(pageRect, renderDocumentRect)) {
                        return@forEach
                    }
                    val pageStrokeViewport = RectF(renderDocumentRect).apply { intersect(pageRect) }
                    val pageCandidates = drawingData.strokesInPage(
                        pageId = pageSpec.pageId,
                        pageIndexFallback = pageSpec.index,
                        viewportRect = pageStrokeViewport,
                        pageRect = pageRect,
                    )
                    candidateStrokeCount += pageCandidates.size
                    pageCandidates.forEach { stroke ->
                        if (stroke.id !in state.hiddenStrokeIds && strokeIntersectsTile(stroke, renderDocumentRect, pageRect)) {
                            strokes += stroke
                        }
                    }
                }
                logStrokeQueryMetrics(
                    "historyStrokeQuery tileRect=$renderDocumentRect candidateCount=$candidateStrokeCount renderableCount=${strokes.size}"
                )
                return strokes
            }

            val pageRect = StrokeSpaceHelper.resolvePageRect(
                pageIndex = 0,
                pageLayout = null,
                canvasDimensions = state.canvasDimensions,
                canvasConfig = state.canvasConfig,
            )
            val pageCandidates = drawingData.strokesInPage(
                pageIndex = 0,
                viewportRect = renderDocumentRect,
                pageRect = pageRect,
            )
            val renderable = pageCandidates
                .filter { stroke -> stroke.id !in state.hiddenStrokeIds && strokeIntersectsTile(stroke, renderDocumentRect, pageRect) }
            logStrokeQueryMetrics(
                "historyStrokeQuery tileRect=$renderDocumentRect candidateCount=${pageCandidates.size} renderableCount=${renderable.size}"
            )
            return renderable
        } finally {
            readLock.unlock()
        }
    }

    private fun strokeIntersectsTile(stroke: Stroke, renderDocumentRect: RectF, pageRect: RectF?): Boolean {
        val bounds = StrokeSpaceHelper.inflatedStrokeBoundsInDocument(stroke, pageRect) ?: return false
        return intersects(bounds, renderDocumentRect)
    }

    private fun tileSummary(tile: HistoryRenderTile): String {
        return "pageId=${tile.pageId} tile=(${tile.tileX},${tile.tileY}) localRect=${tile.pageLocalRect} docRect=${tile.documentRect} screenRect=${tile.screenRect} origin=(${tile.tileOriginDocumentX},${tile.tileOriginDocumentY})"
    }

    private fun HistoryRenderTile.coordinate(): Triple<Long, Int, Int> = Triple(pageId, tileX, tileY)

    private fun RectF.intersectsVerticalEdge(edgeX: Float): Boolean {
        return left <= edgeX && right >= edgeX
    }

    private fun List<HistoryRenderTile>.tileRangeSummary(): String {
        if (isEmpty()) {
            return "empty"
        }
        val minTileX = minOf { it.tileX }
        val maxTileX = maxOf { it.tileX }
        val minTileY = minOf { it.tileY }
        val maxTileY = maxOf { it.tileY }
        return "x=$minTileX..$maxTileX,y=$minTileY..$maxTileY"
    }
}
