package com.lavacrafter.notes.ink.history

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import android.os.Build
import androidx.ink.brush.ExperimentalInkCustomBrushApi
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.ink.HistoryRenderRequestClass
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.ink.HistoryTileCachedEvent
import com.lavacrafter.notes.ink.HistoryTileFrameDiagnostics
import com.lavacrafter.notes.ink.HistoryTileQualityContract
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.ink.InkHistoryRenderer
import com.lavacrafter.notes.ink.RenderMemoryCoordinator
import com.lavacrafter.notes.ink.confirmRenderedStrokes
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlin.math.floor

/** BASE continuity plus atomically committed HIGH detail; [render] never starts raster work. */
@OptIn(ExperimentalInkCustomBrushApi::class)
internal class BaseHighInkHistoryRenderer(
    baseCacheBytes: Long,
    highCacheBytes: Long,
    rasterizer: HistoryRasterizer = AndroidHistoryRasterizer(),
) : InkHistoryRenderer {
    companion object {
        private const val BASE_CACHE_RATIO = 0.45f

        fun create(context: Context): BaseHighInkHistoryRenderer {
            val budget = RenderMemoryCoordinator.resolveBudget(context).historyCacheBytes.toLong()
            val baseBytes = (budget * BASE_CACHE_RATIO).toLong().coerceAtLeast(1L)
            return BaseHighInkHistoryRenderer(
                baseCacheBytes = baseBytes,
                highCacheBytes = (budget - baseBytes).coerceAtLeast(1L),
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
        onResourceReady = ::onResourceReady,
    )

    private var scene: HistoryInkSceneSnapshot? = null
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
        val mutationKind = mutationKind(currentScene, captured, state.historyInvalidationScope)

        val motionState = HistoryMotionPolicy.stateFor(state.viewportInteraction, state.deferCacheMisses)
        val motionPlan = HistoryMotionPolicy.planFor(motionState)
        val highBucket = stableScaleBucket.select(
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
        val planned = HistoryTilePlanner.plan(
            scene = captured,
            viewport = viewport,
            targetHighBucket = highBucket,
            includeVisibleHigh = motionPlan.enqueueVisibleHigh,
            guardPolicy = if (motionPlan.includeHighGuard) HistoryHighGuardPolicy.ONE_RING else HistoryHighGuardPolicy.NONE,
            includeAdjacentBase = motionPlan.includeAdjacentBase,
            completionStamp = completionStamp,
            demandRevision = demandRevision.incrementAndGet(),
            mutationKind = mutationKind,
        )
        demand = coordinator.publishDemand(planned)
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
        val committedKeys = coordinator.committedHighKeys()
        val renderedStrokeIds = linkedSetOf<Int>()
        var drawnHighCount = 0
        var baseFallbackCount = 0
        var appendSafeBaseCount = 0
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
                            key.pageIdentity == page.identity &&
                                key.coreDocumentRectOrNull()?.intersects(viewport) == true
                        }
                        .mapNotNull(coordinator::getHigh)
                        .toList()
                    val highCoreRects = highSnapshots.filter { it.isDrawable }.map { it.coreDocumentRect }
                    val baseRequest = currentDemand.visibleBase.firstOrNull { it.key.pageIdentity == page.identity }
                    val currentBaseSnapshot = (baseRequest?.key as? HistoryBaseKey)?.let(coordinator::getBase)
                    val baseSnapshot = currentBaseSnapshot ?: coordinator.getAppendSafeBase(page.identity)

                    if (baseSnapshot == null) {
                        baseFallbackCount += 1
                        drawVectorFallback(canvas, state, page, highCoreRects, strokeDrawer, renderedStrokeIds)
                    } else {
                        if (currentBaseSnapshot == null) appendSafeBaseCount += 1
                        drawBase(canvas, baseSnapshot, highCoreRects)
                        renderedStrokeIds += baseSnapshot.renderedStrokeIds
                        val pageDemandHigh = currentDemand.visibleHighKeys.filter { it.pageIdentity == page.identity }
                        val baseContributesVisiblePixels = pageDemandHigh.isEmpty() ||
                            !pageDemandHigh.all { it in committedKeys }
                        if (baseContributesVisiblePixels) {
                            val density = baseSnapshot.renderScale / state.viewportTransform.safeScale
                            minimumVisibleEffectiveDensity = minOf(minimumVisibleEffectiveDensity ?: density, density)
                            if (density + HistoryTileQualityContract.DENSITY_EPSILON <
                                HistoryTileQualityContract.MIN_VISIBLE_EFFECTIVE_DENSITY
                            ) belowVisibleDensityFloorCount += 1
                        }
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
                        renderedStrokeIds += snapshot.renderedStrokeIds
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
        val exactMissCount = (visibleHighKeys.size - committedCurrentCount).coerceAtLeast(0) +
            coordinatorSnapshot.budgetBlockedVisibleHighCount
        val visibleInkTileCount = currentDemand.visibleHigh.count { request ->
            request.page.strokes.any { stroke ->
                stroke.documentBounds?.intersects(request.renderDocumentRect) != false
            }
        }
        val visibleEmptyTileCount = visibleHighKeys.count { key ->
            key in committedKeys && coordinator.getHigh(key)?.bitmap == null
        }
        state.onHistoryTileFrameDiagnostics?.invoke(
            HistoryTileFrameDiagnostics(
                frameId = state.historyFrameId,
                visibleTileCount = visibleHighKeys.size + coordinatorSnapshot.budgetBlockedVisibleHighCount,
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
                    key != null && (coordinator.getBase(key) != null || coordinator.getAppendSafeBase(page.identity) != null)
                },
                pendingExactComplete = exactMissCount == 0,
                targetRequiredTileCount = visibleHighKeys.size + coordinatorSnapshot.budgetBlockedVisibleHighCount,
                targetExactCandidateCount = committedCurrentCount,
                replacementCommitted = visibleHighKeys.isNotEmpty() && exactMissCount == 0,
                minimumReachableViewportScale = state.minimumReachableViewportScale,
                visibleQualityMissTileCount = coordinatorSnapshot.budgetBlockedVisibleHighCount +
                    belowVisibleDensityFloorCount,
                visibleBelowDensityTileCount = belowVisibleDensityFloorCount,
                minimumVisibleEffectiveDensity = minimumVisibleEffectiveDensity,
                belowVisibleDensityFloorCount = belowVisibleDensityFloorCount,
                appendSafeCompositeTileCount = appendSafeBaseCount,
                protectedVisibleBytesKb = (coordinatorSnapshot.committedHighBytes / 1024L).toInt(),
                cacheOverBudgetKb = ((coordinatorSnapshot.highCacheBytes - coordinatorSnapshot.highCacheBudgetBytes)
                    .coerceAtLeast(0L) / 1024L).toInt(),
                cacheTrimBlockedByProtection = coordinatorSnapshot.budgetBlockedVisibleHighCount > 0,
                nonVisiblePrefetchSuppressedByOverflow = coordinatorSnapshot.budgetBlockedVisibleHighCount > 0,
            ),
        )
    }

    override fun prefetch(state: InkHistoryRenderState) = Unit
    override fun hasPendingPrefetchWork(): Boolean = coordinator.hasPendingWork()
    override fun cacheRevision(): Long = coordinator.snapshot().presentationGeneration

    override fun cancelPrefetch(reason: String) = Unit

    override fun clearDemand() = coordinator.clearDemand()

    override fun clearCache() {
        scene = null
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
            demand = null
            stableScaleBucket.reset()
        }
        coordinator.trimMemory(level)
    }
    override fun residentBitmapBytes(): Long = coordinator.residentBitmapBytes()
    override fun close() {
        readyCallback = null
        coordinator.close()
    }

    private fun drawBase(
        canvas: Canvas,
        snapshot: HistoryBitmapSnapshot<HistoryBaseKey>,
        highCoreRects: List<HistoryRect>,
    ) {
        val bitmap = snapshot.bitmap?.takeUnless(Bitmap::isRecycled) ?: return
        val save = canvas.save()
        try {
            canvas.clipRect(snapshot.coreDocumentRect.toRectF())
            highCoreRects.forEach { canvas.clipOutHistoryRect(it.toRectF()) }
            canvas.drawBitmap(bitmap, null, snapshot.renderDocumentRect.toRectF(), bitmapPaint)
        } finally {
            canvas.restoreToCount(save)
        }
    }

    private fun drawHigh(canvas: Canvas, snapshot: HistoryBitmapSnapshot<HistoryHighKey>): Boolean {
        val bitmap = snapshot.bitmap?.takeUnless(Bitmap::isRecycled) ?: return false
        val source = sourceRect(snapshot, bitmap) ?: return false
        canvas.drawBitmap(bitmap, source, snapshot.coreDocumentRect.toRectF(), bitmapPaint)
        return true
    }

    private fun drawVectorFallback(
        canvas: Canvas,
        state: InkHistoryRenderState,
        page: HistoryPageSnapshot,
        highCoreRects: List<HistoryRect>,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        renderedStrokeIds: MutableSet<Int>,
    ) {
        val pageRect = page.identity.documentRect.toRectF()
        val pageSave = canvas.save()
        try {
            canvas.clipRect(pageRect)
            highCoreRects.forEach { canvas.clipOutHistoryRect(it.toRectF()) }
            page.strokes.forEach { snapshot ->
                val stroke = snapshot.stroke
                val matrix = StrokeSpaceHelper.strokeToScreenMatrix(stroke, pageRect, state.viewportTransform) ?: return@forEach
                val strokeSave = canvas.save()
                try {
                    if (stroke.coordinateSpace == StrokeCoordinateSpace.PageLocal) {
                        canvas.translate(pageRect.left, pageRect.top)
                    }
                    if (strokeDrawer != null) strokeDrawer(stroke.inkStroke)
                    else vectorRenderer.draw(canvas, stroke.inkStroke, matrix)
                    renderedStrokeIds += stroke.id
                } catch (_: RuntimeException) {
                    // Keep composing other committed strokes if one malformed stroke cannot draw.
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
        state.onHistoryTileFrameDiagnostics?.invoke(
            HistoryTileFrameDiagnostics(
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
            ),
        )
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
        val scale = snapshot.renderScale
        val render = snapshot.renderDocumentRect
        val core = snapshot.coreDocumentRect
        val left = floor((core.left - render.left) * scale).toInt().coerceIn(0, bitmap.width)
        val top = floor((core.top - render.top) * scale).toInt().coerceIn(0, bitmap.height)
        val right = ceil((core.right - render.left) * scale).toInt().coerceIn(left, bitmap.width)
        val bottom = ceil((core.bottom - render.top) * scale).toInt().coerceIn(top, bitmap.height)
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
        if (!mutation.appendSafeBaseAllowed || mutation.removedStrokes.isNotEmpty() || mutation.addedStrokes.isEmpty()) {
            return HistoryMutationKind.DESTRUCTIVE
        }
        if (previous.identity.copy(contentRevision = current.identity.contentRevision) != current.identity) {
            return HistoryMutationKind.DESTRUCTIVE
        }
        val previousStrokes = previous.pages.asSequence()
            .flatMap { it.strokes.asSequence() }
            .associateBy { it.stroke.id }
        val currentStrokes = current.pages.asSequence()
            .flatMap { it.strokes.asSequence() }
            .associateBy { it.stroke.id }
        if (previousStrokes.any { (id, snapshot) -> currentStrokes[id]?.sourceInstanceId != snapshot.sourceInstanceId }) {
            return HistoryMutationKind.DESTRUCTIVE
        }
        val appendedIds = currentStrokes.keys - previousStrokes.keys
        val declaredAddedIds = mutation.addedStrokes.mapTo(hashSetOf()) { it.id }
        return if (appendedIds.isNotEmpty() && appendedIds.all(declaredAddedIds::contains)) {
            HistoryMutationKind.APPEND
        } else {
            HistoryMutationKind.DESTRUCTIVE
        }
    }
}
