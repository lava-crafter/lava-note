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
import com.lavacrafter.notes.ink.HistoryViewportInteraction
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.ink.InkHistoryRenderer
import com.lavacrafter.notes.ink.RenderMemoryCoordinator
import com.lavacrafter.notes.ink.RenderMemoryAllocator
import com.lavacrafter.notes.ink.confirmRenderedStrokes
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.performance.CanvasPerformanceMetrics
import com.lavacrafter.notes.performance.LayerQualityCollector
import com.lavacrafter.notes.performance.QualityRect
import com.lavacrafter.notes.performance.disjointQualityRects
import com.lavacrafter.notes.performance.toQualityRect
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
        private const val MAX_DRAW_LOOKUP_KEYS = 64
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
    private var sourceMutationAnalysis: MutationAnalysis? = null
    private var demand: HistoryTileDemand? = null
    private var preparedViewport: HistoryRect? = null
    private var preparedStableScale: Float? = null
    @Volatile private var readyCallback: ((HistoryTileCachedEvent) -> Unit)? = null
    private var measuredBoundsIdentity: HistoryContentIdentity? = null
    private var measuredBoundsByPage: Map<Long, List<QualityRect>?> = emptyMap()
    private var activeQualityCollector: LayerQualityCollector? = null

    override fun measurementDemandRevision(): Long = demand?.revision ?: 0L
    override fun measurementDemandPublishedAtNanos(): Long? = coordinator.measurementDemandPublishedAtNanos()
    override fun setMeasurementOwner(ownerId: String) { coordinator.setMeasurementOwner(ownerId) }

    override fun usesEventDrivenDemand(): Boolean = true

    override fun needsSynchronousContentPreparation(state: InkHistoryRenderState): Boolean {
        if (state.viewportRect == null) return false
        val identity = HistorySceneSnapshotFactory.identityFor(state) ?: return false
        // A viewport change can draw from the existing BASE/HIGH scene. A different content
        // identity cannot: the non-append render fallback deliberately fails closed.
        return scene?.identity != identity || demand?.contentIdentity != identity
    }

    override fun prepare(state: InkHistoryRenderState) {
        readyCallback = state.onHistoryTileCached
        val viewport = state.viewportRect?.let(HistoryRect::from)
        val identity = HistorySceneSnapshotFactory.identityFor(state)
        if (viewport == null || identity == null) {
            demand = null
            preparedViewport = null
            preparedStableScale = null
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
            // A content write can win the small gap between state publication and snapshot lock
            // acquisition. Keep the last committed presentation available until the matching
            // state arrives; render() can bridge an append-safe handoff from that scene.
            if (currentScene == null) {
                demand = null
                preparedViewport = null
                preparedStableScale = null
                coordinator.clearDemand()
            }
            return
        }
        scene = captured
        if (CanvasPerformanceMetrics.measurement != null && measuredBoundsIdentity != captured.identity) {
            val measurementStarted = android.os.SystemClock.elapsedRealtimeNanos()
            measuredBoundsIdentity = captured.identity
            measuredBoundsByPage = captured.pages.associate { page ->
                val rects = page.strokeSequence().map { stroke ->
                    (stroke.documentBounds ?: page.identity.documentRect).toRectF().toQualityRect()
                }.toList()
                page.identity.pageId to com.lavacrafter.notes.performance.pageClippedQualityRects(
                    rects, page.identity.documentRect.toRectF().toQualityRect())
            }
            CanvasPerformanceMetrics.measurement?.cost(android.os.SystemClock.elapsedRealtimeNanos() - measurementStarted,
                kind = "scene-content-bounds")
        }
        var stepMutationKind = mutationKind(currentScene, captured, state.historyInvalidationScope)
        val reusablePages = if (currentScene != null && currentScene.identity != captured.identity &&
            state.historyInvalidationScope == HistoryInvalidationScope.PageMaterialization &&
            stepMutationKind == HistoryMutationKind.DESTRUCTIVE
        ) {
            verifiedUnchangedPages(currentScene, captured)
        } else emptyMap()
        val stepMutationAnalysis = when (stepMutationKind) {
            HistoryMutationKind.APPEND -> analyzeAppendStep(currentScene, captured)
            HistoryMutationKind.REMOVE -> analyzeRemovalStep(currentScene, captured)
            else -> null
        }
        when (stepMutationKind) {
            HistoryMutationKind.APPEND,
            HistoryMutationKind.REMOVE,
            -> if (mutationSourceScene == null) {
                if (currentScene != null && stepMutationAnalysis != null) {
                    mutationSourceScene = currentScene
                    sourceMutationKind = stepMutationKind
                    sourceMutationAnalysis = stepMutationAnalysis
                } else {
                    clearMutationSource()
                    stepMutationKind = HistoryMutationKind.DESTRUCTIVE
                }
            } else if (sourceMutationKind != stepMutationKind) {
                clearMutationSource()
                stepMutationKind = HistoryMutationKind.DESTRUCTIVE
            } else if (stepMutationAnalysis != null) {
                sourceMutationAnalysis = sourceMutationAnalysis?.merge(stepMutationAnalysis)
                    ?: stepMutationAnalysis
            } else {
                clearMutationSource()
                stepMutationKind = HistoryMutationKind.DESTRUCTIVE
            }
            HistoryMutationKind.DESTRUCTIVE -> clearMutationSource()
            HistoryMutationKind.NONE -> Unit
        }
        val mutationAnalysis = sourceMutationAnalysis
        if (mutationSourceScene != null && mutationAnalysis == null) clearMutationSource()
        val mutationKind = if (mutationAnalysis != null) sourceMutationKind else stepMutationKind

        val motionState = HistoryMotionPolicy.stateFor(state.viewportInteraction, state.deferCacheMisses)
        val motionPlan = HistoryMotionPolicy.planFor(motionState, state.historySmallPan)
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
        demand = coordinator.publishDemand(planned, reusablePages)
        preparedViewport = viewport
        preparedStableScale = state.stableRenderScale
        if (!coordinator.mutationTransitionKind().isBoundedTransition) clearMutationSource()
        state.onHistoryInvalidationConsumed?.invoke(state.contentRevision)
    }

    override fun render(
        canvas: Canvas,
        state: InkHistoryRenderState,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
    ) {
        activeQualityCollector = state.qualityCollector
        state.qualityCollector?.let { collector ->
            val started = android.os.SystemClock.elapsedRealtimeNanos()
            val snapshot = coordinator.snapshot()
            val layout = state.pageLayout
            val pages = layout?.visiblePageSpecs(state.viewportRect ?: RectF()).orEmpty()
                .map { layout!!.pageRect(it).toQualityRect() }
            collector.capacity = mapOf(
                "localCacheCapBytes" to snapshot.highCacheBudgetBytes,
                "residentBytes" to snapshot.baseCacheBytes + snapshot.highCacheBytes,
                "displayProtectedBytes" to 0L, "displayProtectionSupported" to false,
                "localProtectedBytes" to snapshot.committedHighBytes,
                "processCapBytes" to snapshot.allocatorCapBytes, "allocatorGrantedBytes" to snapshot.allocatorGrantedBytes,
                "queuedCount" to snapshot.queuedCount, "rendering" to (snapshot.renderingKey != null),
                "admissionFailureCount" to snapshot.admissionFailureCount,
                "failureReason" to snapshot.degradedState?.reason?.name,
                "plannedVisibleTargetTileCount" to (demand?.visibleHigh?.size ?: 0),
                "plannedTargetBytes" to (demand?.visibleHigh?.sumOf(HistoryRasterRequest::estimatedBytes) ?: 0L),
                "actualRasterScale" to demand?.targetHighBucket?.rasterScale,
                "targetScale" to collector.liveScale,
            ) + coordinator.measurementMemory() + com.lavacrafter.notes.performance.visibleRasterCapacity(
                pages, collector.viewport, maxOf(collector.liveScale, demand?.targetHighBucket?.rasterScale?.toDouble() ?: collector.liveScale),
                padding = HistoryTilePlanner.HIGH_RENDER_PADDING_PX)
            collector.addMeasurementCost(android.os.SystemClock.elapsedRealtimeNanos() - started)
        }
        try { renderFrame(canvas, state, strokeDrawer) } finally { activeQualityCollector = null }
    }

    private fun renderFrame(canvas: Canvas, state: InkHistoryRenderState,
                            strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?) {
        val viewport = state.viewportRect?.let(HistoryRect::from) ?: return
        val stateIdentity = HistorySceneSnapshotFactory.identityFor(state) ?: return
        val preparedScene = scene ?: return
        val currentScene = preparedScene.takeIf { it.identity == stateIdentity } ?: run {
            drawRetainedAppendFallback(canvas, state, preparedScene, viewport, strokeDrawer)
            return
        }
        val currentDemand = demand?.takeIf { it.contentIdentity == currentScene.identity } ?: run {
            drawCurrentVectorFallback(canvas, state, currentScene, viewport, strokeDrawer)
            return
        }
        val visiblePages = HistoryTilePlanner.visiblePages(currentScene, viewport)
        activeQualityCollector?.let { collector ->
            val bounds = visiblePages.map { measuredBoundsByPage[it.identity.pageId] }
            collector.required(if (measuredBoundsIdentity != currentScene.identity || bounds.any { it == null }) null
                else bounds.filterNotNull().flatten())
        }
        val presentation = coordinator.highPresentation()
        val committedKeys = presentation.currentKeys
        val fallbackKeys = presentation.fallbackKeys
        val viewportAheadOfPlan = viewport != preparedViewport
        // A stale viewport may already have a resident guard or previously visible HIGH tile.
        // Enumerate only the actual visible fixed-grid keys, never scan the cache or raster here.
        val actualVisibleKeys: Set<HistoryHighKey>? = if (viewportAheadOfPlan) {
            val keys = linkedSetOf<HistoryHighKey>()
            var overflow = false
            for (page in visiblePages) {
                val pageKeys = HistoryTilePlanner.visibleHighKeys(
                    page, viewport, currentDemand.targetHighBucket, MAX_DRAW_LOOKUP_KEYS - keys.size,
                )
                if (pageKeys == null) {
                    overflow = true
                    break
                }
                keys += pageKeys
            }
            keys.takeUnless { overflow }
        } else null
        val allowUnplannedHigh = viewportAheadOfPlan && actualVisibleKeys != null &&
            presentation.mutationKind == HistoryMutationKind.NONE &&
            currentDemand.mutationKind == HistoryMutationKind.NONE &&
            // Input defers *new raster work*, not safe draws from resident tiles. A realtime
            // stroke can start while the viewport has moved ahead of its event-driven plan.
            state.viewportInteraction != HistoryViewportInteraction.Zoom &&
            !state.viewportScaleUnsettled && !state.pdfZoomingOutActive &&
            state.stableRenderScale == preparedStableScale
        val renderedStrokeIds = linkedSetOf<Int>()
        val drawnSources = if (BuildConfig.DEBUG && HistoryRenderDebugDiagnostics.isTracing(state.noteId)) {
            linkedMapOf<HistoryHighKey, String>()
        } else null
        val baseSources = if (drawnSources != null) linkedMapOf<Long, String>() else null
        val drawnAheadOfPlanKeys = if (viewportAheadOfPlan) linkedSetOf<HistoryHighKey>() else null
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
                    val plannedHighSnapshots = presentation.currentKeysFor(page.identity.pageId).asSequence()
                        .filter { key ->
                            key.pageIdentity.sameStablePage(page.identity) &&
                                key.coreDocumentRectOrNull()?.intersects(viewport) == true
                        }
                        .mapNotNull(coordinator::getHigh)
                        .toList()
                    val unplannedHighSnapshots = if (allowUnplannedHigh) {
                        actualVisibleKeys.orEmpty().asSequence()
                            .filter { it.pageIdentity == page.identity && it !in committedKeys }
                            .mapNotNull(coordinator::getHigh)
                            .filter { it.isDrawable }
                            .toList()
                    } else emptyList()
                    val highSnapshots = plannedHighSnapshots + unplannedHighSnapshots
                    val fallbackSnapshots = presentation.fallbackKeysFor(page.identity.pageId).asSequence()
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
                    val baseRequest = currentDemand.visibleBaseByPageId[page.identity.pageId]
                        ?.takeIf { it.key.pageIdentity == page.identity }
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
                    val pageDemandHigh = if (viewportAheadOfPlan) {
                        actualVisibleKeys?.filterTo(linkedSetOf()) { it.pageIdentity == page.identity }.orEmpty()
                    } else currentDemand.visiblePresentationHighKeysByPageId[page.identity.pageId].orEmpty()
                    baseSources?.set(page.identity.pageId, if (displayedBaseSnapshot == null) "VECTOR" else "BASE")
                    val baseContributesVisiblePixels = (viewportAheadOfPlan && actualVisibleKeys == null) ||
                        pageDemandHigh.isEmpty() || !pageDemandHigh.all { key ->
                            key in committedKeys || (allowUnplannedHigh && highSnapshots.any { it.key == key && it.isDrawable })
                        }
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
                            drawnSources?.set(snapshot.key, "FALLBACK_HIGH")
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
                            drawnAheadOfPlanKeys?.add(snapshot.key)
                            drawnSources?.set(snapshot.key, if (snapshot in unplannedHighSnapshots) "CACHE_HIGH" else "CURRENT_HIGH")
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
                if (drawnSources != null && baseSources != null) {
                    HistoryRenderDebugDiagnostics.recordFrame(
                        state = state,
                        plannedViewport = preparedViewport,
                        demandRevision = currentDemand.revision,
                        presentation = presentation,
                        visibleKeys = if (viewportAheadOfPlan) actualVisibleKeys.orEmpty() else currentDemand.visiblePresentationHighKeys,
                        drawnSources = drawnSources,
                        baseSources = baseSources,
                        getHigh = coordinator::getHigh,
                    )
                }
            } finally {
                canvas.restoreToCount(rootSave)
            }
        }
        state.confirmRenderedStrokes(renderedStrokeIds)

        // Frame coverage is a presentation question. FAST_MOVE may have no raster requests while
        // every visible HIGH tile is already in the cache.
        val visibleHighKeys = if (viewportAheadOfPlan) actualVisibleKeys.orEmpty() else currentDemand.visiblePresentationHighKeys
        val committedCurrentCount = visibleHighKeys.count { key ->
            if (viewportAheadOfPlan) key in drawnAheadOfPlanKeys.orEmpty() ||
                (key in committedKeys && coordinator.getHigh(key)?.let { it.bitmap == null } == true)
            else key in committedKeys && coordinator.getHigh(key) != null
        }
        val coordinatorSnapshot = coordinator.snapshot()
        val exactMissCount = if (viewportAheadOfPlan && actualVisibleKeys == null) 1 else
            (visibleHighKeys.size - committedCurrentCount).coerceAtLeast(0)
        activeQualityCollector?.let { collector ->
            collector.allHighTilesComplete = exactMissCount == 0 && visibleHighKeys.isNotEmpty() &&
                currentDemand.targetHighBucket.rasterScale + 1e-6 >= state.viewportTransform.safeScale
        }
        val visibleInkTileCount = if (!viewportAheadOfPlan && currentDemand.visibleHigh.isNotEmpty()) {
            currentDemand.visibleHigh.count { request ->
                request.page.strokeSequence().any { stroke ->
                    stroke.documentBounds?.intersects(request.renderDocumentRect) != false
                }
            }
        } else {
            // During FAST_MOVE only already-presented tiles have known ink contents. Never scan
            // the whole scene per frame merely to label unrequested raster work.
            visibleHighKeys.count { key -> coordinator.getHigh(key)?.renderedStrokeIds?.isNotEmpty() == true }
        }
        val visibleEmptyTileCount = visibleHighKeys.count { key ->
            (key in committedKeys || allowUnplannedHigh) && coordinator.getHigh(key)?.bitmap == null
        }
        val frameDiagnostics = HistoryTileFrameDiagnostics(
                frameId = state.historyFrameId,
                visibleTileCount = visibleHighKeys.size + if (viewportAheadOfPlan && actualVisibleKeys == null) 1 else 0,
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
                    val request = currentDemand.visibleBaseByPageId[page.identity.pageId]
                        ?.takeIf { it.key.pageIdentity == page.identity }
                    val key = request?.key as? HistoryBaseKey
                    key != null && (coordinator.getBase(key) != null || coordinator.getContinuityBase(page.identity) != null)
                },
                pendingExactComplete = exactMissCount == 0,
                targetRequiredTileCount = visibleHighKeys.size + if (viewportAheadOfPlan && actualVisibleKeys == null) 1 else 0,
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
    override fun cacheRevision(): Long = coordinator.presentationGeneration()

    override fun cancelPrefetch(reason: String) = Unit

    override fun clearDemand() {
        demand = null
        preparedViewport = null
        preparedStableScale = null
        coordinator.clearDemand()
    }

    override fun clearCache() {
        scene = null
        clearMutationSource()
        demand = null
        preparedViewport = null
        preparedStableScale = null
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
            preparedViewport = null
            preparedStableScale = null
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
            activeQualityCollector?.draw(snapshot.coreDocumentRect.toRectF().toQualityRect(), snapshot.renderScale.toDouble(),
                contentValid = measuredContentValid(snapshot.key.pageIdentity),
                included = includedClipRects?.map { it.toRectF().toQualityRect() },
                excluded = excludedRects.map { it.toRectF().toQualityRect() }, resource = bitmap)
        } finally {
            canvas.restoreToCount(save)
        }
    }

    private fun measuredContentValid(identity: HistoryPageIdentity): Boolean {
        val current = scene ?: return false
        if (identity.content == current.identity) return true
        val source = mutationSourceScene ?: return false
        // The existing bounded transition proof owns the exclusions recorded by each draw call.
        // A stable page number alone is not a content proof.
        return source.identity == identity.content && sourceMutationAnalysis != null &&
            sourceMutationKind.isBoundedTransition &&
            current.pagesById[identity.pageId]?.identity?.documentRect == identity.documentRect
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
            activeQualityCollector?.draw(snapshot.coreDocumentRect.toRectF().toQualityRect(), snapshot.renderScale.toDouble(),
                contentValid = measuredContentValid(snapshot.key.pageIdentity),
                excluded = excludedCoreRects.map { it.toRectF().toQualityRect() }, resource = bitmap)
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
        var measurementFailed = false
        var measurementDrawn = false
        val measuredSubset = if (activeQualityCollector != null && includedStrokeIds != null) mutableListOf<QualityRect>() else null
        try {
            canvas.clipRect(pageRect)
            if (includedClipRects != null) {
                canvas.clipHistoryRects(includedClipRects)
            }
            excludedCoreRects.forEach { canvas.clipOutHistoryRect(it.toRectF()) }
            page.strokeSequence()
                .filter { includedStrokeIds == null || it.stroke.id in includedStrokeIds }
                .filter { snapshot ->
                    includedClipRects == null || snapshot.documentBounds?.let { bounds ->
                        includedClipRects.any(bounds::intersects)
                    } != false
                }
                .forEach { snapshot ->
                    val stroke = snapshot.stroke
                    val matrix = StrokeSpaceHelper.strokeToScreenMatrix(stroke, pageRect, state.viewportTransform)
                        ?: run { measurementFailed = true; return@forEach }
                    val strokeSave = canvas.save()
                    try {
                        if (stroke.coordinateSpace == StrokeCoordinateSpace.PageLocal) {
                            canvas.translate(pageRect.left, pageRect.top)
                        }
                        if (strokeDrawer != null) strokeDrawer(stroke.inkStroke)
                        else vectorRenderer.draw(canvas, stroke.inkStroke, matrix)
                        renderedStrokeIds += stroke.id
                        measurementDrawn = true
                        measuredSubset?.add((snapshot.documentBounds ?: page.identity.documentRect).toRectF().toQualityRect())
                    } catch (_: RuntimeException) {
                        measurementFailed = true
                        // A malformed stroke must not prevent the rest of history from drawing.
                    } finally {
                        canvas.restoreToCount(strokeSave)
                    }
                }
            if (measurementDrawn) {
                val regions = if (measuredSubset == null) listOf(pageRect.toQualityRect()) else disjointQualityRects(measuredSubset)
                if (regions == null) activeQualityCollector?.required(null)
                regions.orEmpty().forEach { rect -> activeQualityCollector?.draw(rect,
                    state.viewportTransform.safeScale.toDouble(), vector = true,
                    contentValid = !measurementFailed && measuredContentValid(page.identity),
                    included = includedClipRects?.map { it.toRectF().toQualityRect() },
                    excluded = excludedCoreRects.map { it.toRectF().toQualityRect() }) }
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
        activeQualityCollector?.let { collector ->
            val bounds = visiblePages.map { measuredBoundsByPage[it.identity.pageId] }
            collector.required(if (bounds.any { it == null }) null else bounds.filterNotNull().flatten())
        }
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

    /**
     * A coordinated draw can race the content event that prepares its next immutable scene. Keep
     * the last committed append-safe scene visible and bridge only the declared handoff strokes;
     * destructive/removal changes fail closed rather than showing stale pixels.
     */
    private fun drawRetainedAppendFallback(
        canvas: Canvas,
        state: InkHistoryRenderState,
        retainedScene: HistoryInkSceneSnapshot,
        viewport: HistoryRect,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
    ) {
        val mutation = state.historyInvalidationScope as? HistoryInvalidationScope.StrokeMutation ?: return
        val stateIdentity = HistorySceneSnapshotFactory.identityFor(state) ?: return
        if (!mutation.appendSafeBaseAllowed || mutation.addedStrokes.isEmpty() || mutation.removedStrokes.isNotEmpty() ||
            retainedScene.identity.copy(contentRevision = stateIdentity.contentRevision) != stateIdentity
        ) return

        drawCurrentVectorFallback(canvas, state, retainedScene, viewport, strokeDrawer)
        val renderedStrokeIds = linkedSetOf<Int>()
        val save = canvas.save()
        try {
            canvas.concat(state.viewportTransform.documentToScreenMatrix())
            canvas.clipRect(viewport.toRectF())
            mutation.addedStrokes.forEach { stroke ->
                if (stroke.id in state.hiddenStrokeIds) return@forEach
                val page = if (stroke.pageId != 0L) {
                    retainedScene.pagesById[stroke.pageId]
                } else {
                    retainedScene.pages.firstOrNull { it.identity.pageIndex == stroke.pageIndex }
                } ?: return@forEach
                val pageRect = page.identity.documentRect.toRectF()
                val matrix = StrokeSpaceHelper.strokeToScreenMatrix(stroke, pageRect, state.viewportTransform)
                    ?: return@forEach
                val strokeSave = canvas.save()
                try {
                    canvas.clipRect(pageRect)
                    if (stroke.coordinateSpace == StrokeCoordinateSpace.PageLocal) {
                        canvas.translate(pageRect.left, pageRect.top)
                    }
                    if (strokeDrawer != null) strokeDrawer(stroke.inkStroke)
                    else vectorRenderer.draw(canvas, stroke.inkStroke, matrix)
                    renderedStrokeIds += stroke.id
                } catch (_: RuntimeException) {
                    // The retained committed scene remains valid when one handoff stroke is malformed.
                } finally {
                    canvas.restoreToCount(strokeSave)
                }
            }
        } finally {
            canvas.restoreToCount(save)
        }
        state.confirmRenderedStrokes(renderedStrokeIds)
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
        current.mutationFromPrevious?.let { capturedMutation ->
            val actualAdded = capturedMutation.added.mapTo(hashSetOf()) {
                it.stroke.stroke.id to it.stroke.sourceInstanceId
            }
            val actualRemoved = capturedMutation.removed.mapTo(hashSetOf()) {
                it.stroke.stroke.id to it.stroke.sourceInstanceId
            }
            val declaredAdded = mutation.addedStrokes.mapTo(hashSetOf()) {
                it.id to System.identityHashCode(it)
            }
            val declaredRemoved = mutation.removedStrokes.mapTo(hashSetOf()) {
                it.id to System.identityHashCode(it)
            }
            return when {
                mutation.appendSafeBaseAllowed && actualRemoved.isEmpty() && actualAdded.isNotEmpty() &&
                    actualAdded == declaredAdded && declaredRemoved.isEmpty() -> HistoryMutationKind.APPEND
                actualAdded.isEmpty() && actualRemoved.isNotEmpty() &&
                    actualRemoved == declaredRemoved && declaredAdded.isEmpty() -> HistoryMutationKind.REMOVE
                else -> HistoryMutationKind.DESTRUCTIVE
            }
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

    /** A Full/unknown mutation never enters here. Compare complete page-local ink, not IDs alone. */
    private fun verifiedUnchangedPages(
        previous: HistoryInkSceneSnapshot,
        current: HistoryInkSceneSnapshot,
    ): Map<HistoryPageIdentity, HistoryPageIdentity> {
        if (previous.identity.copy(contentRevision = current.identity.contentRevision) != current.identity ||
            previous.invertYAxis != current.invertYAxis
        ) return emptyMap()
        return previous.pages.mapNotNull { oldPage ->
            val newPage = current.pagesById[oldPage.identity.pageId] ?: return@mapNotNull null
            if (oldPage.identity.pageIndex != newPage.identity.pageIndex ||
                oldPage.identity.documentRect != newPage.identity.documentRect ||
                oldPage.strokes.size != newPage.strokes.size
            ) return@mapNotNull null
            val oldStrokes = oldPage.strokeSequence().iterator()
            val newStrokes = newPage.strokeSequence().iterator()
            while (oldStrokes.hasNext()) {
                val old = oldStrokes.next()
                val next = newStrokes.next()
                if (old.sourceInstanceId != next.sourceInstanceId ||
                    old.stroke.inkStroke !== next.stroke.inkStroke || old.stroke != next.stroke ||
                    old.documentBounds != next.documentBounds
                ) return@mapNotNull null
            }
            oldPage.identity to newPage.identity
        }.toMap()
    }

    private fun analyzeAppendStep(
        previous: HistoryInkSceneSnapshot?,
        current: HistoryInkSceneSnapshot,
    ): MutationAnalysis? = current.mutationFromPrevious?.let(::analyzeAppendMutation)
        ?: previous?.let { analyzeAppend(it, current) }

    private fun analyzeRemovalStep(
        previous: HistoryInkSceneSnapshot?,
        current: HistoryInkSceneSnapshot,
    ): MutationAnalysis? = current.mutationFromPrevious?.let(::analyzeRemovalMutation)
        ?: previous?.let { analyzeRemoval(it, current) }

    private fun analyzeAppendMutation(mutation: HistorySceneMutation): MutationAnalysis? {
        if (mutation.added.isEmpty() || mutation.removed.isNotEmpty()) return null
        val dirtyBounds = linkedMapOf<Long, MutableList<HistoryRect>>()
        mutation.added.forEach { added ->
            dirtyBounds.getOrPut(added.pageId, ::mutableListOf) +=
                dirtyBoundsFor(added.stroke, added.pageDocumentRect)
        }
        return MutationAnalysis(
            dirtyBoundsByPageId = dirtyBounds.mapValues { it.value.toList() },
            appendStrokeIds = mutation.added.mapTo(linkedSetOf()) { it.stroke.stroke.id },
        )
    }

    private fun analyzeRemovalMutation(mutation: HistorySceneMutation): MutationAnalysis? {
        if (mutation.removed.isEmpty() || mutation.added.isNotEmpty()) return null
        val dirtyBounds = linkedMapOf<Long, MutableList<HistoryRect>>()
        mutation.removed.forEach { removed ->
            dirtyBounds.getOrPut(removed.pageId, ::mutableListOf) +=
                dirtyBoundsFor(removed.stroke, removed.pageDocumentRect)
        }
        return MutationAnalysis(dirtyBoundsByPageId = dirtyBounds.mapValues { it.value.toList() })
    }

    private fun MutationAnalysis.merge(other: MutationAnalysis): MutationAnalysis {
        val mergedBounds = linkedMapOf<Long, MutableList<HistoryRect>>()
        dirtyBoundsByPageId.forEach { (pageId, bounds) ->
            mergedBounds.getOrPut(pageId, ::mutableListOf).addAll(bounds)
        }
        other.dirtyBoundsByPageId.forEach { (pageId, bounds) ->
            mergedBounds.getOrPut(pageId, ::mutableListOf).addAll(bounds)
        }
        return MutationAnalysis(
            dirtyBoundsByPageId = mergedBounds.mapValues { it.value.toList() },
            appendStrokeIds = appendStrokeIds + other.appendStrokeIds,
        )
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
    ): Set<Int> = page.strokeSequence()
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
        val currentStrokeIds = page.strokeSequence().mapTo(hashSetOf()) { it.stroke.id }
        return renderedStrokeIds.filterTo(linkedSetOf()) { it in currentStrokeIds }
    }

    private fun clearMutationSource() {
        mutationSourceScene = null
        sourceMutationKind = HistoryMutationKind.NONE
        sourceMutationAnalysis = null
    }

    private fun dirtyBoundsFor(stroke: HistoryStrokeSnapshot, pageDocumentRect: HistoryRect): HistoryRect {
        val brushRadius = (stroke.stroke.brush.size.takeIf { it.isFinite() && it > 0f } ?: 0f) * 0.5f + 2f
        return stroke.documentBounds?.takeIf(HistoryRect::isValid)?.expanded(brushRadius)
            ?.takeIf(HistoryRect::isValid)
            ?: pageDocumentRect
    }

    private val HistoryMutationKind.isBoundedTransition: Boolean
        get() = this == HistoryMutationKind.APPEND || this == HistoryMutationKind.REMOVE

    private val HistoryPrefetchEnvironment.allowsSpeculativeWork: Boolean
        get() = runtimeActive && !powerSaveMode && thermalLevel == HistoryPrefetchThermalLevel.Normal
}
