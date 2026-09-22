package com.lavacrafter.notes.ink.history

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import android.os.Build
import com.lavacrafter.notes.BuildConfig
import androidx.ink.brush.ExperimentalInkCustomBrushApi
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.ink.HistoryRenderRequestClass
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.ink.HistoryTileCachedEvent
import com.lavacrafter.notes.ink.HistoryTileFrameDiagnostics
import com.lavacrafter.notes.ink.HistoryTileQualityContract
import com.lavacrafter.notes.ink.HistoryPrefetchEnvironment
import com.lavacrafter.notes.ink.HistoryPrefetchThermalLevel
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.ink.InkHistoryRenderer
import com.lavacrafter.notes.ink.RenderMemoryCoordinator
import com.lavacrafter.notes.ink.RenderMemoryAllocator
import com.lavacrafter.notes.ink.confirmRenderedStrokes
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.performance.CanvasPerformanceMetrics
import java.util.concurrent.atomic.AtomicLong

/** BASE continuity plus atomically committed HIGH detail; [render] never starts raster work. */
@OptIn(ExperimentalInkCustomBrushApi::class)
internal class BaseHighInkHistoryRenderer(
    baseCacheBytes: Long,
    highCacheBytes: Long,
    transitionHeadroomBytes: Long = highCacheBytes,
    rasterizer: HistoryRasterizer = AndroidHistoryRasterizer(),
    memoryAllocator: RenderMemoryAllocator? = null,
    memoryOwnerId: String = "history-test-${OWNER_SEQUENCE.incrementAndGet()}",
) : InkHistoryRenderer {
    private data class MutationAnalysis(
        val dirtyBoundsByPageId: Map<Long, List<HistoryRect>>,
        val appendStrokeIds: Set<Int> = emptySet(),
    )

    private data class AppendedStroke(
        val page: HistoryPageSnapshot,
        val stroke: HistoryStrokeSnapshot,
    )

    private data class RemovedStroke(
        val page: HistoryPageSnapshot,
        val stroke: HistoryStrokeSnapshot,
    )

    companion object {
        private const val BASE_CACHE_RATIO = 0.45f
        private val OWNER_SEQUENCE = AtomicLong(0L)

        fun create(context: Context): BaseHighInkHistoryRenderer {
            val memoryBudget = RenderMemoryCoordinator.resolveBudget(context)
            val sharedCap = memoryBudget.totalBytes.toLong()
            return BaseHighInkHistoryRenderer(
                // BASE/HIGH ratios remain planning hints only; the shared broker owns admission.
                baseCacheBytes = sharedCap,
                highCacheBytes = sharedCap,
                transitionHeadroomBytes = memoryBudget.historyScratchBytes.toLong(),
                memoryAllocator = RenderMemoryCoordinator.allocator(context),
                memoryOwnerId = "history-${OWNER_SEQUENCE.incrementAndGet()}",
            )
        }
    }

    private val demandRevision = AtomicLong(0L)
    private val stableScaleBucket = HistoryStableScaleBucket()
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val vectorRenderer by lazy(LazyThreadSafetyMode.NONE) { CanvasStrokeRenderer.create() }
    private val coordinator = HistoryRenderCoordinator(
        rasterizer = rasterizer,
        baseCacheBytes = baseCacheBytes,
        highCacheBytes = highCacheBytes,
        transitionHeadroomBytes = transitionHeadroomBytes,
        onResourceReady = ::onResourceReady,
        memoryAllocator = memoryAllocator,
        memoryOwnerId = memoryOwnerId,
    )

    private var scene: HistoryInkSceneSnapshot? = null
    private var mutationSourceScene: HistoryInkSceneSnapshot? = null
    private var sourceMutationKind: HistoryMutationKind = HistoryMutationKind.NONE
    private var demand: HistoryTileDemand? = null
    @Volatile private var readyCallback: ((HistoryTileCachedEvent) -> Unit)? = null

    override fun usesEventDrivenDemand(): Boolean = true

    override fun prepare(state: InkHistoryRenderState) {
        readyCallback = state.onHistoryTileCached
        val viewport = state.viewportRect?.let(HistoryRect::from)
        val identity = HistorySceneSnapshotFactory.identityFor(state)
        if (viewport == null || identity == null) {
            demand = null
            coordinator.clearDemand()
            return
        }
        val currentScene = scene
        if (mutationSourceScene != null && !coordinator.mutationTransitionKind().isBoundedTransition) {
            clearMutationSource()
        }
        val captured = if (currentScene?.identity == identity) {
            currentScene.copy(
                sceneGeneration = state.sceneGeneration,
                invertYAxis = state.viewportTransform.invertYAxis,
            )
        } else {
            HistorySceneSnapshotFactory.capture(state, previous = currentScene)
        } ?: run {
            demand = null
            coordinator.clearDemand()
            return
        }
        scene = captured
        var stepMutationKind = mutationKind(currentScene, captured, state.historyInvalidationScope)
        when (stepMutationKind) {
            HistoryMutationKind.APPEND,
            HistoryMutationKind.REMOVE,
            -> if (mutationSourceScene == null) {
                mutationSourceScene = currentScene
                sourceMutationKind = stepMutationKind
            } else if (sourceMutationKind != stepMutationKind) {
                clearMutationSource()
                stepMutationKind = HistoryMutationKind.DESTRUCTIVE
            }
            HistoryMutationKind.DESTRUCTIVE -> clearMutationSource()
            HistoryMutationKind.NONE -> Unit
        }
        val mutationAnalysis = mutationSourceScene?.let { source ->
            when (sourceMutationKind) {
                HistoryMutationKind.APPEND -> analyzeAppend(source, captured)
                HistoryMutationKind.REMOVE -> analyzeRemoval(source, captured)
                else -> null
            }
        }
        if (mutationSourceScene != null && mutationAnalysis == null) clearMutationSource()
        val mutationKind = if (mutationAnalysis != null) sourceMutationKind else stepMutationKind

        val motionState = HistoryMotionPolicy.stateFor(state.viewportInteraction, state.deferCacheMisses)
        val motionPlan = HistoryMotionPolicy.planFor(motionState)
        val requestedHighBucket = stableScaleBucket.select(
            requiredScale = state.stableRenderScale,
            holdStable = motionPlan.holdStableHighBucket,
        )
        val completionStamp = HistoryCompletionStamp(
            anchorGeneration = state.historyCoverageAnchorGeneration,
            sceneGeneration = state.sceneGeneration,
            contentRevision = state.contentRevision,
            noteId = state.noteId,
            branchId = state.activeBranchId,
            reuseContextSignature = state.historyCoverageReuseContextSignature,
        )
        val revision = demandRevision.incrementAndGet()
        val candidateBuckets = feasibleBucketCandidates(requestedHighBucket)
        val planned = candidateBuckets.asSequence().map { highBucket ->
            HistoryTilePlanner.plan(
                scene = captured,
                viewport = viewport,
                targetHighBucket = highBucket,
                includeVisibleHigh = motionPlan.enqueueVisibleHigh,
                guardPolicy = if (motionPlan.includeHighGuard && state.prefetchEnvironment.allowsSpeculativeWork) {
                    HistoryHighGuardPolicy.ONE_RING
                } else {
                    HistoryHighGuardPolicy.NONE
                },
                includeAdjacentBase = motionPlan.includeAdjacentBase && state.prefetchEnvironment.allowsSpeculativeWork,
                completionStamp = completionStamp,
                demandRevision = revision,
                mutationKind = mutationKind,
                mutationDirtyBoundsByPageId = mutationAnalysis?.dirtyBoundsByPageId.orEmpty(),
                appendStrokeIds = mutationAnalysis?.appendStrokeIds.orEmpty(),
            )
        }.firstOrNull { candidate ->
            val visibleBytes = candidate.visibleHigh.sumOf(HistoryRasterRequest::estimatedBytes)
            val dirtyBytes = candidate.visibleHigh.asSequence()
                .filter { it.key in candidate.mutationDirtyVisibleHighKeys }
                .sumOf(HistoryRasterRequest::estimatedBytes)
            visibleBytes <= coordinator.highCacheBudgetBytes() &&
                (!mutationKind.isBoundedTransition || dirtyBytes <= coordinator.transitionHeadroomBytes())
        } ?: HistoryTilePlanner.plan(
            scene = captured,
            viewport = viewport,
            targetHighBucket = candidateBuckets.last(),
            includeVisibleHigh = motionPlan.enqueueVisibleHigh,
            guardPolicy = HistoryHighGuardPolicy.NONE,
            includeAdjacentBase = motionPlan.includeAdjacentBase && state.prefetchEnvironment.allowsSpeculativeWork,
            completionStamp = completionStamp,
            demandRevision = revision,
            mutationKind = mutationKind,
            mutationDirtyBoundsByPageId = mutationAnalysis?.dirtyBoundsByPageId.orEmpty(),
            appendStrokeIds = mutationAnalysis?.appendStrokeIds.orEmpty(),
        )
        demand = coordinator.publishDemand(planned)
        if (!coordinator.mutationTransitionKind().isBoundedTransition) clearMutationSource()
        state.onHistoryInvalidationConsumed?.invoke(state.contentRevision)
    }

    override fun render(
        canvas: Canvas,
        state: InkHistoryRenderState,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
    ) {
        val viewport = state.viewportRect?.let(HistoryRect::from) ?: return
        val stateIdentity = HistorySceneSnapshotFactory.identityFor(state) ?: return
        val currentScene = scene?.takeIf { it.identity == stateIdentity } ?: run {
            val currentFallbackScene = HistorySceneSnapshotFactory.capture(state) ?: return
            drawCurrentVectorFallback(canvas, state, currentFallbackScene, viewport, strokeDrawer)
            return
        }
        val currentDemand = demand?.takeIf { it.contentIdentity == currentScene.identity } ?: run {
            drawCurrentVectorFallback(canvas, state, currentScene, viewport, strokeDrawer)
            return
        }
        val visiblePages = HistoryTilePlanner.visiblePages(currentScene, viewport)
        val presentation = coordinator.highPresentation()
        val committedKeys = presentation.currentKeys
        val fallbackKeys = presentation.fallbackKeys
        val renderedStrokeIds = linkedSetOf<Int>()
        var drawnHighCount = 0
        var baseFallbackCount = 0
        var continuityBaseCount = 0
        var minimumVisibleEffectiveDensity: Float? = null
        var belowVisibleDensityFloorCount = 0

        coordinator.acquireDrawPass().use {
            val rootSave = canvas.save()
            try {
                canvas.concat(state.viewportTransform.documentToScreenMatrix())
                canvas.clipRect(viewport.toRectF())
                visiblePages.forEach { page ->
                    val highSnapshots = committedKeys.asSequence()
                        .filter { key ->
                            key.pageIdentity.sameStablePage(page.identity) &&
                                key.coreDocumentRectOrNull()?.intersects(viewport) == true
                        }
                        .mapNotNull(coordinator::getHigh)
                        .toList()
                    val fallbackSnapshots = fallbackKeys.asSequence()
                        .filter { key ->
                            key.pageIdentity.sameStablePage(page.identity) &&
                                key.coreDocumentRectOrNull()?.intersects(viewport) == true
                        }
                        .mapNotNull(coordinator::getHigh)
                        .filter { it.isDrawable }
                        .sortedByDescending { it.renderScale }
                        .toList()
                    val currentHighCoreRects = highSnapshots.filter { it.isDrawable }.map { it.coreDocumentRect }
                    val highCoreRects = currentHighCoreRects + fallbackSnapshots.map { it.coreDocumentRect }
                    val baseRequest = currentDemand.visibleBase.firstOrNull { it.key.pageIdentity == page.identity }
                    val currentBaseSnapshot = (baseRequest?.key as? HistoryBaseKey)?.let(coordinator::getBase)
                    val continuityBaseSnapshot = coordinator.getContinuityBase(page.identity)
                    val mutationDirtyRects = currentDemand.mutationDirtyBoundsByPageId[page.identity.pageId].orEmpty()
                    var displayedBaseSnapshot: HistoryBitmapSnapshot<HistoryBaseKey>? = null
                    var needsRemovalVectorFallback = false
                    when (presentation.mutationKind) {
                        HistoryMutationKind.REMOVE -> {
                            if (continuityBaseSnapshot != null) {
                                continuityBaseCount += 1
                                displayedBaseSnapshot = continuityBaseSnapshot
                                drawBase(
                                    canvas,
                                    continuityBaseSnapshot,
                                    excludedRects = highCoreRects + mutationDirtyRects,
                                )
                                renderedStrokeIds += continuityBaseSnapshot.confirmableBaseStrokeIds(page)
                            } else if (currentBaseSnapshot != null) {
                                displayedBaseSnapshot = currentBaseSnapshot
                                drawBase(
                                    canvas,
                                    currentBaseSnapshot,
                                    excludedRects = highCoreRects + mutationDirtyRects,
                                )
                                renderedStrokeIds += currentBaseSnapshot.confirmableBaseStrokeIds(page)
                            } else {
                                baseFallbackCount += 1
                                drawVectorFallback(
                                    canvas,
                                    state,
                                    page,
                                    highCoreRects + mutationDirtyRects,
                                    strokeDrawer,
                                    renderedStrokeIds,
                                )
                                needsRemovalVectorFallback = mutationDirtyRects.isNotEmpty()
                            }
                            if (currentBaseSnapshot != null && mutationDirtyRects.isNotEmpty()) {
                                displayedBaseSnapshot = currentBaseSnapshot
                                drawBase(
                                    canvas,
                                    currentBaseSnapshot,
                                    excludedRects = currentHighCoreRects,
                                    includedClipRects = mutationDirtyRects,
                                )
                                renderedStrokeIds += currentBaseSnapshot.confirmableBaseStrokeIds(page)
                            } else if (continuityBaseSnapshot != null) {
                                needsRemovalVectorFallback = true
                            }
                        }

                        else -> {
                            val baseSnapshot = if (presentation.mutationKind == HistoryMutationKind.APPEND) {
                                continuityBaseSnapshot
                            } else {
                                currentBaseSnapshot ?: continuityBaseSnapshot
                            }
                            if (baseSnapshot == null) {
                                baseFallbackCount += 1
                                if (presentation.mutationKind != HistoryMutationKind.APPEND) {
                                    drawVectorFallback(canvas, state, page, highCoreRects, strokeDrawer, renderedStrokeIds)
                                } else {
                                    mutationSourceScene?.pagesById?.get(page.identity.pageId)?.let { sourcePage ->
                                        drawVectorFallback(
                                            canvas,
                                            state,
                                            sourcePage,
                                            highCoreRects,
                                            strokeDrawer,
                                            renderedStrokeIds,
                                        )
                                    }
                                }
                            } else {
                                if (baseSnapshot === continuityBaseSnapshot) continuityBaseCount += 1
                                displayedBaseSnapshot = baseSnapshot
                                drawBase(canvas, baseSnapshot, excludedRects = highCoreRects)
                                renderedStrokeIds += baseSnapshot.confirmableBaseStrokeIds(page)
                            }
                        }
                    }
                    val pageDemandHigh = currentDemand.visibleHighKeys.filter { it.pageIdentity == page.identity }
                    val baseContributesVisiblePixels = pageDemandHigh.isEmpty() ||
                        !pageDemandHigh.all { it in committedKeys }
                    if (baseContributesVisiblePixels && displayedBaseSnapshot != null) {
                        val density = displayedBaseSnapshot.renderScale / state.viewportTransform.safeScale
                        minimumVisibleEffectiveDensity = minOf(minimumVisibleEffectiveDensity ?: density, density)
                        if (density + HistoryTileQualityContract.DENSITY_EPSILON <
                            HistoryTileQualityContract.MIN_VISIBLE_EFFECTIVE_DENSITY
                        ) belowVisibleDensityFloorCount += 1
                    }
                    val claimedFallbackRects = currentHighCoreRects.toMutableList()
                    fallbackSnapshots.forEach { snapshot ->
                        val mutationExclusions = if (presentation.mutationKind == HistoryMutationKind.REMOVE) {
                            mutationDirtyRects
                        } else {
                            emptyList()
                        }
                        if (drawHigh(canvas, snapshot, claimedFallbackRects + mutationExclusions)) {
                            drawnHighCount += 1
                            val density = snapshot.renderScale / state.viewportTransform.safeScale
                            minimumVisibleEffectiveDensity = minOf(minimumVisibleEffectiveDensity ?: density, density)
                            if (density + HistoryTileQualityContract.DENSITY_EPSILON <
                                HistoryTileQualityContract.MIN_VISIBLE_EFFECTIVE_DENSITY
                            ) belowVisibleDensityFloorCount += 1
                        }
                        claimedFallbackRects += snapshot.coreDocumentRect
                        renderedStrokeIds += snapshot.confirmableStrokeIds(page)
                    }
                    highSnapshots.forEach { snapshot ->
                        if (drawHigh(canvas, snapshot)) {
                            drawnHighCount += 1
                            val density = snapshot.renderScale / state.viewportTransform.safeScale
                            minimumVisibleEffectiveDensity = minOf(minimumVisibleEffectiveDensity ?: density, density)
                            if (density + HistoryTileQualityContract.DENSITY_EPSILON <
                                HistoryTileQualityContract.MIN_VISIBLE_EFFECTIVE_DENSITY
                            ) belowVisibleDensityFloorCount += 1
                        }
                        renderedStrokeIds += snapshot.confirmableStrokeIds(page)
                    }
                    if (presentation.mutationKind == HistoryMutationKind.APPEND) {
                        drawAppendVectorTail(
                            canvas = canvas,
                            state = state,
                            page = page,
                            appendStrokeIds = currentDemand.appendStrokeIds,
                            strokeDrawer = strokeDrawer,
                            renderedStrokeIds = renderedStrokeIds,
                        )
                    } else if (presentation.mutationKind == HistoryMutationKind.REMOVE && needsRemovalVectorFallback) {
                        drawMutationVectorFallback(
                            canvas = canvas,
                            state = state,
                            page = page,
                            dirtyRects = mutationDirtyRects,
                            excludedCoreRects = currentHighCoreRects,
                            strokeDrawer = strokeDrawer,
                            renderedStrokeIds = renderedStrokeIds,
                        )
                    }
                }
            } finally {
                canvas.restoreToCount(rootSave)
            }
        }
        state.confirmRenderedStrokes(renderedStrokeIds)

        val visibleHighKeys = currentDemand.visibleHighKeys
        val committedCurrentCount = visibleHighKeys.count { it in committedKeys && coordinator.getHigh(it) != null }
        val coordinatorSnapshot = coordinator.snapshot()
        val exactMissCount = (visibleHighKeys.size - committedCurrentCount).coerceAtLeast(0)
        val visibleInkTileCount = currentDemand.visibleHigh.count { request ->
            request.page.strokes.any { stroke ->
                stroke.documentBounds?.intersects(request.renderDocumentRect) != false
            }
        }
        val visibleEmptyTileCount = visibleHighKeys.count { key ->
            key in committedKeys && coordinator.getHigh(key)?.bitmap == null
        }
        val frameDiagnostics = HistoryTileFrameDiagnostics(
                frameId = state.historyFrameId,
                visibleTileCount = visibleHighKeys.size,
                visibleTileRange = visibleHighKeys.boundsLabel(),
                // Draw-only BASE/HIGH never performs a synchronous current-frame raster.
                renderedCurrentCount = 0,
                exactHitCount = committedCurrentCount,
                cacheMissSkipCount = exactMissCount,
                staleResultCount = coordinatorSnapshot.staleCompletionCount.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                skippedTileCount = coordinatorSnapshot.budgetBlockedVisibleHighCount,
                staleTileCount = coordinatorSnapshot.failedRequestCount,
                interacting = state.isInteracting,
                scaleUnsettled = state.viewportScaleUnsettled,
                zoomOut = state.pdfZoomingOutActive,
                viewportRect = RectF(state.viewportRect),
                fallback075Count = baseFallbackCount,
                visiblePageIds = visiblePages.mapTo(linkedSetOf()) { it.identity.pageId },
                visibleInkTileCount = visibleInkTileCount,
                visibleEmptyTileCount = visibleEmptyTileCount,
                nonExactTileCount = exactMissCount,
                // A missing BASE is synchronously covered by the current immutable vector scene.
                visibleUncoveredTileCount = 0,
                visibleFallbackTileCount = baseFallbackCount,
                visibleExactMissTileCount = exactMissCount,
                protectedVisibleTileCount = committedCurrentCount,
                presentationMode = if (drawnHighCount > 0) "BASE+HIGH" else "BASE",
                presentationGeneration = coordinatorSnapshot.presentationGeneration,
                presentationBarrierActive = exactMissCount > 0,
                currentCoverageComplete = visiblePages.all { page ->
                    val request = currentDemand.visibleBase.firstOrNull { it.key.pageIdentity == page.identity }
                    val key = request?.key as? HistoryBaseKey
                    key != null && (coordinator.getBase(key) != null || coordinator.getContinuityBase(page.identity) != null)
                },
                pendingExactComplete = exactMissCount == 0,
                targetRequiredTileCount = visibleHighKeys.size,
                targetExactCandidateCount = committedCurrentCount,
                replacementCommitted = visibleHighKeys.isNotEmpty() && exactMissCount == 0,
                minimumReachableViewportScale = state.minimumReachableViewportScale,
                visibleQualityMissTileCount = coordinatorSnapshot.budgetBlockedVisibleHighCount +
                    belowVisibleDensityFloorCount,
                visibleBelowDensityTileCount = belowVisibleDensityFloorCount,
                minimumVisibleEffectiveDensity = minimumVisibleEffectiveDensity,
                belowVisibleDensityFloorCount = belowVisibleDensityFloorCount,
                continuityBasePageCount = continuityBaseCount,
                protectedVisibleBytesKb = (coordinatorSnapshot.committedHighBytes / 1024L).toInt(),
                cacheOverBudgetKb = ((coordinatorSnapshot.highCacheBytes - coordinatorSnapshot.highCacheBudgetBytes)
                    .coerceAtLeast(0L) / 1024L).toInt(),
                cacheTrimBlockedByProtection = coordinatorSnapshot.budgetBlockedVisibleHighCount > 0,
                nonVisiblePrefetchSuppressedByOverflow = coordinatorSnapshot.budgetBlockedVisibleHighCount > 0,
        )
        if (BuildConfig.DEBUG) {
            HistoryRenderDebugDiagnostics.publish(state, frameDiagnostics, coordinatorSnapshot)
        }
        state.onHistoryTileFrameDiagnostics?.invoke(frameDiagnostics)
    }

    override fun prefetch(state: InkHistoryRenderState) = Unit
    override fun hasPendingPrefetchWork(): Boolean = coordinator.hasPendingWork()
    override fun cacheRevision(): Long = coordinator.snapshot().presentationGeneration

    override fun cancelPrefetch(reason: String) = Unit

    override fun clearDemand() = coordinator.clearDemand()

    override fun clearCache() {
        scene = null
        clearMutationSource()
        demand = null
        stableScaleBucket.reset()
        coordinator.clear()
    }

    @Suppress("DEPRECATION")
    override fun trimMemory(level: Int) {
        if (level == ComponentCallbacks2.TRIM_MEMORY_COMPLETE ||
            level == ComponentCallbacks2.TRIM_MEMORY_MODERATE ||
            level == ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        ) {
            scene = null
            clearMutationSource()
            demand = null
            stableScaleBucket.reset()
        }
        coordinator.trimMemory(level)
    }
    override fun residentBitmapBytes(): Long = coordinator.residentBitmapBytes()
    override fun close() {
        readyCallback = null
        coordinator.close()
        RenderMemoryCoordinator.unregisterHistoryRenderer(this)
    }

    private fun drawBase(
        canvas: Canvas,
        snapshot: HistoryBitmapSnapshot<HistoryBaseKey>,
        excludedRects: List<HistoryRect>,
        includedClipRects: List<HistoryRect>? = null,
    ) {
        val bitmap = snapshot.bitmap?.takeUnless(Bitmap::isRecycled) ?: return
        val save = canvas.save()
        try {
            canvas.clipRect(snapshot.coreDocumentRect.toRectF())
            if (includedClipRects != null) canvas.clipHistoryRects(includedClipRects)
            excludedRects.forEach { canvas.clipOutHistoryRect(it.toRectF()) }
            canvas.drawBitmap(bitmap, null, snapshot.renderDocumentRect.toRectF(), bitmapPaint)
        } finally {
            canvas.restoreToCount(save)
        }
    }

    private fun drawHigh(
        canvas: Canvas,
        snapshot: HistoryBitmapSnapshot<HistoryHighKey>,
        excludedCoreRects: List<HistoryRect> = emptyList(),
    ): Boolean {
        val bitmap = snapshot.bitmap?.takeUnless(Bitmap::isRecycled) ?: return false
        val source = sourceRect(snapshot, bitmap) ?: return false
        val save = canvas.save()
        return try {
            canvas.clipRect(snapshot.coreDocumentRect.toRectF())
            excludedCoreRects.forEach { canvas.clipOutHistoryRect(it.toRectF()) }
            canvas.drawBitmap(bitmap, source, snapshot.coreDocumentRect.toRectF(), bitmapPaint)
            true
        } finally {
            canvas.restoreToCount(save)
        }
    }

    private fun drawVectorFallback(
        canvas: Canvas,
        state: InkHistoryRenderState,
        page: HistoryPageSnapshot,
        highCoreRects: List<HistoryRect>,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        renderedStrokeIds: MutableSet<Int>,
    ) {
        CanvasPerformanceMetrics.recordHistoryRenderFallback()
        drawPageVectorStrokes(
            canvas = canvas,
            state = state,
            page = page,
            excludedCoreRects = highCoreRects,
            includedClipRects = null,
            includedStrokeIds = null,
            strokeDrawer = strokeDrawer,
            renderedStrokeIds = renderedStrokeIds,
        )
    }

    /**
     * Keeps newly finished strokes in the history View while their dirty HIGH tiles are built.
     * The old tiles and this vector tail are replaced together by one later history draw, so the
     * realtime View never has to hand directly to a differently sampled bitmap.
     */
    private fun drawAppendVectorTail(
        canvas: Canvas,
        state: InkHistoryRenderState,
        page: HistoryPageSnapshot,
        appendStrokeIds: Set<Int>,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        renderedStrokeIds: MutableSet<Int>,
    ) {
        if (appendStrokeIds.isEmpty()) return
        drawPageVectorStrokes(
            canvas = canvas,
            state = state,
            page = page,
            excludedCoreRects = emptyList(),
            includedClipRects = null,
            includedStrokeIds = appendStrokeIds,
            strokeDrawer = strokeDrawer,
            renderedStrokeIds = renderedStrokeIds,
        )
    }

    /** Replaces only pixels invalidated by a removal while safe source bitmaps cover the rest. */
    private fun drawMutationVectorFallback(
        canvas: Canvas,
        state: InkHistoryRenderState,
        page: HistoryPageSnapshot,
        dirtyRects: List<HistoryRect>,
        excludedCoreRects: List<HistoryRect>,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        renderedStrokeIds: MutableSet<Int>,
    ) {
        if (dirtyRects.isEmpty()) return
        CanvasPerformanceMetrics.recordHistoryRenderFallback()
        drawPageVectorStrokes(
            canvas = canvas,
            state = state,
            page = page,
            excludedCoreRects = excludedCoreRects,
            includedClipRects = dirtyRects,
            includedStrokeIds = null,
            strokeDrawer = strokeDrawer,
            renderedStrokeIds = renderedStrokeIds,
        )
    }

    private fun drawPageVectorStrokes(
        canvas: Canvas,
        state: InkHistoryRenderState,
        page: HistoryPageSnapshot,
        excludedCoreRects: List<HistoryRect>,
        includedClipRects: List<HistoryRect>?,
        includedStrokeIds: Set<Int>?,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        renderedStrokeIds: MutableSet<Int>,
    ) {
        val pageRect = page.identity.documentRect.toRectF()
        val pageSave = canvas.save()
        try {
            canvas.clipRect(pageRect)
            if (includedClipRects != null) {
                canvas.clipHistoryRects(includedClipRects)
            }
            excludedCoreRects.forEach { canvas.clipOutHistoryRect(it.toRectF()) }
            page.strokes.asSequence()
                .filter { includedStrokeIds == null || it.stroke.id in includedStrokeIds }
                .filter { snapshot ->
                    includedClipRects == null || snapshot.documentBounds?.let { bounds ->
                        includedClipRects.any(bounds::intersects)
                    } != false
                }
                .forEach { snapshot ->
                    val stroke = snapshot.stroke
                    val matrix = StrokeSpaceHelper.strokeToScreenMatrix(stroke, pageRect, state.viewportTransform)
                        ?: return@forEach
                    val strokeSave = canvas.save()
                    try {
                        if (stroke.coordinateSpace == StrokeCoordinateSpace.PageLocal) {
                            canvas.translate(pageRect.left, pageRect.top)
                        }
                        if (strokeDrawer != null) strokeDrawer(stroke.inkStroke)
                        else vectorRenderer.draw(canvas, stroke.inkStroke, matrix)
                        renderedStrokeIds += stroke.id
                    } catch (_: RuntimeException) {
                        // A malformed stroke must not prevent the rest of history from drawing.
                    } finally {
                        canvas.restoreToCount(strokeSave)
                    }
                }
        } finally {
            canvas.restoreToCount(pageSave)
        }
    }

    private fun drawCurrentVectorFallback(
        canvas: Canvas,
        state: InkHistoryRenderState,
        currentScene: HistoryInkSceneSnapshot,
        viewport: HistoryRect,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
    ) {
        val renderedStrokeIds = linkedSetOf<Int>()
        val visiblePages = HistoryTilePlanner.visiblePages(currentScene, viewport)
        val save = canvas.save()
        try {
            canvas.concat(state.viewportTransform.documentToScreenMatrix())
            canvas.clipRect(viewport.toRectF())
            visiblePages.forEach { page ->
                drawVectorFallback(canvas, state, page, emptyList(), strokeDrawer, renderedStrokeIds)
            }
        } finally {
            canvas.restoreToCount(save)
        }
        state.confirmRenderedStrokes(renderedStrokeIds)
        val frameDiagnostics = HistoryTileFrameDiagnostics(
                frameId = state.historyFrameId,
                visibleTileCount = 0,
                visibleTileRange = "vector",
                renderedCurrentCount = 0,
                exactHitCount = 0,
                cacheMissSkipCount = 0,
                staleResultCount = 0,
                skippedTileCount = 0,
                staleTileCount = 0,
                interacting = state.isInteracting,
                scaleUnsettled = state.viewportScaleUnsettled,
                zoomOut = state.pdfZoomingOutActive,
                viewportRect = RectF(state.viewportRect),
                fallback075Count = visiblePages.size,
                visiblePageIds = visiblePages.mapTo(linkedSetOf()) { it.identity.pageId },
                visibleUncoveredTileCount = 0,
                visibleFallbackTileCount = visiblePages.size,
                presentationMode = "VectorFallback",
                currentCoverageComplete = false,
                minimumReachableViewportScale = state.minimumReachableViewportScale,
        )
        if (BuildConfig.DEBUG) {
            HistoryRenderDebugDiagnostics.publish(state, frameDiagnostics, coordinator.snapshot())
        }
        state.onHistoryTileFrameDiagnostics?.invoke(frameDiagnostics)
    }

    private fun onResourceReady(event: HistoryResourceReady) {
        val key = event.key
        val scale = when (key) {
            is HistoryBaseKey -> key.rasterScale.rasterScale
            is HistoryHighKey -> key.scaleBucket.rasterScale
        }
        readyCallback?.invoke(
            HistoryTileCachedEvent(
                requestClass = HistoryRenderRequestClass.VisibleExact,
                anchorGeneration = event.completionStamp.anchorGeneration,
                sceneGeneration = event.completionStamp.sceneGeneration,
                contentRevision = event.completionStamp.contentRevision,
                noteId = event.completionStamp.noteId,
                branchId = event.completionStamp.branchId,
                reuseContextSignature = event.completionStamp.reuseContextSignature,
                pageId = key.pageIdentity.pageId,
                scaleBucketBits = scale.toBits(),
                tileX = (key as? HistoryHighKey)?.tileX ?: -1,
                tileY = (key as? HistoryHighKey)?.tileY ?: -1,
                affectsCurrentPresentation = event.affectsCurrentPresentation,
            ),
        )
    }

    private fun sourceRect(snapshot: HistoryBitmapSnapshot<HistoryHighKey>, bitmap: Bitmap): Rect? {
        val core = snapshot.coreBitmapRect
        val left = core.left.coerceIn(0, bitmap.width)
        val top = core.top.coerceIn(0, bitmap.height)
        val right = core.right.coerceIn(left, bitmap.width)
        val bottom = core.bottom.coerceIn(top, bitmap.height)
        return Rect(left, top, right, bottom).takeIf { it.width() > 0 && it.height() > 0 }
    }

    private fun HistoryHighKey.coreDocumentRectOrNull(): HistoryRect? = HistoryTilePlanner.coreRectFor(this)

    @Suppress("DEPRECATION")
    private fun Canvas.clipOutHistoryRect(rect: RectF) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            clipOutRect(rect)
        } else {
            clipRect(rect, Region.Op.DIFFERENCE)
        }
    }

    private fun Canvas.clipHistoryRects(rects: List<HistoryRect>) {
        val path = Path().apply {
            rects.forEach { addRect(it.toRectF(), Path.Direction.CW) }
        }
        clipPath(path)
    }

    private fun Set<HistoryHighKey>.boundsLabel(): String {
        if (isEmpty()) return "empty"
        return "x=${minOf { it.tileX }}..${maxOf { it.tileX }},y=${minOf { it.tileY }}..${maxOf { it.tileY }}"
    }

    private fun mutationKind(
        previous: HistoryInkSceneSnapshot?,
        current: HistoryInkSceneSnapshot,
        invalidationScope: HistoryInvalidationScope,
    ): HistoryMutationKind {
        if (previous == null || previous.identity == current.identity) return HistoryMutationKind.NONE
        val mutation = invalidationScope as? HistoryInvalidationScope.StrokeMutation
            ?: return HistoryMutationKind.DESTRUCTIVE
        if (previous.identity.copy(contentRevision = current.identity.contentRevision) != current.identity) {
            return HistoryMutationKind.DESTRUCTIVE
        }
        if (mutation.appendSafeBaseAllowed && mutation.removedStrokes.isEmpty() && mutation.addedStrokes.isNotEmpty()) {
            val appended = strictAppendedStrokes(previous, current) ?: return HistoryMutationKind.DESTRUCTIVE
            val actualIds = appended.mapTo(hashSetOf()) { it.stroke.stroke.id }
            val declaredIds = mutation.addedStrokes.mapTo(hashSetOf()) { it.id }
            return if (actualIds == declaredIds) HistoryMutationKind.APPEND else HistoryMutationKind.DESTRUCTIVE
        }
        if (mutation.addedStrokes.isEmpty() && mutation.removedStrokes.isNotEmpty()) {
            val removed = strictRemovedStrokes(previous, current) ?: return HistoryMutationKind.DESTRUCTIVE
            val actualIds = removed.mapTo(hashSetOf()) { it.stroke.stroke.id }
            val declaredIds = mutation.removedStrokes.mapTo(hashSetOf()) { it.id }
            return if (actualIds == declaredIds) HistoryMutationKind.REMOVE else HistoryMutationKind.DESTRUCTIVE
        }
        return HistoryMutationKind.DESTRUCTIVE
    }

    private fun analyzeAppend(
        source: HistoryInkSceneSnapshot,
        current: HistoryInkSceneSnapshot,
    ): MutationAnalysis? {
        if (source.identity.copy(contentRevision = current.identity.contentRevision) != current.identity) return null
        val appended = strictAppendedStrokes(source, current) ?: return null
        val dirtyBounds = linkedMapOf<Long, MutableList<HistoryRect>>()
        appended.forEach { appendedStroke ->
            val page = appendedStroke.page
            val stroke = appendedStroke.stroke
            val brushRadius = (stroke.stroke.brush.size.takeIf { it.isFinite() && it > 0f } ?: 0f) * 0.5f + 2f
            dirtyBounds.getOrPut(page.identity.pageId, ::mutableListOf) +=
                (stroke.documentBounds?.takeIf(HistoryRect::isValid)?.expanded(brushRadius)
                    ?.takeIf(HistoryRect::isValid) ?: page.identity.documentRect)
        }
        return MutationAnalysis(
            dirtyBoundsByPageId = dirtyBounds.mapValues { it.value.toList() },
            appendStrokeIds = appended.mapTo(linkedSetOf()) { it.stroke.stroke.id },
        )
    }

    private fun analyzeRemoval(
        source: HistoryInkSceneSnapshot,
        current: HistoryInkSceneSnapshot,
    ): MutationAnalysis? {
        if (source.identity.copy(contentRevision = current.identity.contentRevision) != current.identity) return null
        val removed = strictRemovedStrokes(source, current) ?: return null
        val dirtyBounds = linkedMapOf<Long, MutableList<HistoryRect>>()
        removed.forEach { removedStroke ->
            val page = removedStroke.page
            val stroke = removedStroke.stroke
            val brushRadius = (stroke.stroke.brush.size.takeIf { it.isFinite() && it > 0f } ?: 0f) * 0.5f + 2f
            dirtyBounds.getOrPut(page.identity.pageId, ::mutableListOf) +=
                (stroke.documentBounds?.takeIf(HistoryRect::isValid)?.expanded(brushRadius)
                    ?.takeIf(HistoryRect::isValid) ?: page.identity.documentRect)
        }
        return MutationAnalysis(dirtyBoundsByPageId = dirtyBounds.mapValues { it.value.toList() })
    }

    /**
     * A reusable append must preserve page order and every existing per-page stroke prefix.
     * Comparing maps by stroke ID is insufficient because compositing order is part of the pixels.
     */
    private fun strictAppendedStrokes(
        source: HistoryInkSceneSnapshot,
        current: HistoryInkSceneSnapshot,
    ): List<AppendedStroke>? {
        if (source.pages.size != current.pages.size) return null
        val appended = ArrayList<AppendedStroke>()
        source.pages.indices.forEach { pageIndex ->
            val sourcePage = source.pages[pageIndex]
            val currentPage = current.pages[pageIndex]
            if (!sourcePage.identity.sameStablePage(currentPage.identity) ||
                sourcePage.strokes.size > currentPage.strokes.size
            ) return null
            sourcePage.strokes.indices.forEach { strokeIndex ->
                val sourceStroke = sourcePage.strokes[strokeIndex]
                val currentStroke = currentPage.strokes[strokeIndex]
                if (sourceStroke.stroke.id != currentStroke.stroke.id ||
                    sourceStroke.sourceInstanceId != currentStroke.sourceInstanceId
                ) return null
            }
            currentPage.strokes.drop(sourcePage.strokes.size).forEach { stroke ->
                appended += AppendedStroke(currentPage, stroke)
            }
        }
        return appended.takeIf { it.isNotEmpty() }
    }

    /** A bounded removal keeps every surviving stroke instance in its original relative order. */
    private fun strictRemovedStrokes(
        source: HistoryInkSceneSnapshot,
        current: HistoryInkSceneSnapshot,
    ): List<RemovedStroke>? {
        if (source.pages.size != current.pages.size) return null
        val removed = ArrayList<RemovedStroke>()
        source.pages.indices.forEach { pageIndex ->
            val sourcePage = source.pages[pageIndex]
            val currentPage = current.pages[pageIndex]
            if (!sourcePage.identity.sameStablePage(currentPage.identity) ||
                sourcePage.strokes.size < currentPage.strokes.size
            ) return null
            var currentIndex = 0
            sourcePage.strokes.forEach { sourceStroke ->
                val currentStroke = currentPage.strokes.getOrNull(currentIndex)
                if (currentStroke != null && sourceStroke.sameStrokeInstance(currentStroke)) {
                    currentIndex += 1
                } else {
                    removed += RemovedStroke(sourcePage, sourceStroke)
                }
            }
            if (currentIndex != currentPage.strokes.size) return null
        }
        return removed.takeIf { it.isNotEmpty() }
    }

    private fun feasibleBucketCandidates(requested: HistoryScaleBucketId): List<HistoryScaleBucketId> {
        val configured = HistoryScaleBucketPolicy.DEFAULT_BUCKETS.filter { it <= requested }.asReversed()
        val candidates = if (configured.firstOrNull() == requested) configured else listOf(requested) + configured
        if (candidates.isNotEmpty() && candidates.last().permille <= 1) return candidates.distinct()
        val dynamicLower = generateSequence((candidates.lastOrNull()?.permille ?: requested.permille) / 2) { previous ->
            (previous / 2).takeIf { it >= 1 }
        }.map(::HistoryScaleBucketId).toList()
        return (candidates + dynamicLower + HistoryScaleBucketId(1)).distinct()
    }

    private fun HistoryPageIdentity.sameStablePage(other: HistoryPageIdentity): Boolean =
        pageId == other.pageId && pageIndex == other.pageIndex && documentRect == other.documentRect &&
            content.copy(contentRevision = other.content.contentRevision) == other.content

    private fun HistoryStrokeSnapshot.sameStrokeInstance(other: HistoryStrokeSnapshot): Boolean =
        stroke.id == other.stroke.id && sourceInstanceId == other.sourceInstanceId

    private fun HistoryRect.expanded(amount: Float): HistoryRect = HistoryRect(
        left = left - amount,
        top = top - amount,
        right = right + amount,
        bottom = bottom + amount,
    )

    private fun HistoryBitmapSnapshot<HistoryHighKey>.confirmableStrokeIds(
        page: HistoryPageSnapshot,
    ): Set<Int> = page.strokes.asSequence()
        .filter { stroke ->
            stroke.stroke.id in renderedStrokeIds && stroke.documentBounds?.let { bounds ->
                val radius = (stroke.stroke.brush.size.takeIf { it.isFinite() && it > 0f } ?: 0f) * 0.5f + 2f
                bounds.expanded(radius).intersects(coreDocumentRect)
            } == true
        }
        .mapTo(linkedSetOf()) { it.stroke.id }

    private fun HistoryBitmapSnapshot<HistoryBaseKey>.confirmableBaseStrokeIds(
        page: HistoryPageSnapshot,
    ): Set<Int> {
        val currentStrokeIds = page.strokes.mapTo(hashSetOf()) { it.stroke.id }
        return renderedStrokeIds.filterTo(linkedSetOf()) { it in currentStrokeIds }
    }

    private fun clearMutationSource() {
        mutationSourceScene = null
        sourceMutationKind = HistoryMutationKind.NONE
    }

    private val HistoryMutationKind.isBoundedTransition: Boolean
        get() = this == HistoryMutationKind.APPEND || this == HistoryMutationKind.REMOVE

    private val HistoryPrefetchEnvironment.allowsSpeculativeWork: Boolean
        get() = runtimeActive && !powerSaveMode && thermalLevel == HistoryPrefetchThermalLevel.Normal
}
