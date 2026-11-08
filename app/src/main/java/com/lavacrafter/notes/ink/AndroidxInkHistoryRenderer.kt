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


import android.graphics.Canvas
import android.graphics.RectF
import android.util.Log
import android.util.Size
import androidx.ink.brush.ExperimentalInkCustomBrushApi
import androidx.ink.nativeloader.InkInternalOnlyApi
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.ink.pdf.PdfViewportMotionSnapshot
import com.lavacrafter.notes.ink.history.HistoryContentIdentity

data class InkHistoryRenderState(
    val drawingData: DrawingData?,
    val hiddenStrokeIds: Set<Int>,
    val allowInteractiveTileMissRenders: Boolean = false,
    /** Compose from cached snapshots; raster permission is decided independently. */
    val cacheOnlyComposition: Boolean = false,
    val canvasConfig: CanvasConfig,
    val canvasDimensions: Size? = null,
    val pageLayout: PageLayout?,
    val pageGapPx: Float,
    val viewportTransform: CanvasViewportTransform,
    val renderScaleBucket: Float? = null,
    val historyRenderScaleBucket: Float? = renderScaleBucket,
    val viewportRect: RectF?,
    val isInteracting: Boolean = false,
    val rawInteracting: Boolean = isInteracting,
    val scrollVelocityY: Float = 0f,
    val scrollDirection: ScrollDirection = ScrollDirection.None,
    val viewportMotion: HistoryViewportMotion = HistoryViewportMotion.Unreliable,
    val isFastScrolling: Boolean = false,
    val viewportInteraction: HistoryViewportInteraction = when {
        isFastScrolling -> HistoryViewportInteraction.FastPanOrFling
        isInteracting -> HistoryViewportInteraction.Pan
        else -> HistoryViewportInteraction.Settled
    },
    /** History-only ONE_RING during a reliably slow, short pan; never applies to PDF. */
    val historySmallPan: Boolean = false,
    val stableRenderScale: Float = viewportTransform.safeScale,
    /** Physical raster demand from the shared live sample; null retains standalone policy. */
    val rasterTargetScale: Float? = null,
    /** Callers without a route-level limit cannot zoom out beyond their current viewport scale. */
    val minimumReachableViewportScale: Float = viewportTransform.safeScale,
    val viewportGeneration: Long = 0L,
    /** Frozen geometry identity used for zoom-out coverage; it is independent of live viewport changes. */
    val historyCoverageAnchorGeneration: Long = viewportGeneration,
    val historyCoverageAnchorViewportRect: RectF? = viewportRect,
    val historyCoverageAnchorScale: Float = stableRenderScale,
    val sceneGeneration: Long = 0L,
    val contentRevision: Long,
    /** Owner-prepared O(1) identity; viewport-only copies must carry it unchanged. */
    val preparedHistoryContentIdentity: HistoryContentIdentity? = null,
    /** Mutation semantics captured before this content revision is published to the renderer. */
    val historyInvalidationScope: HistoryInvalidationScope = HistoryInvalidationScope.Full,
    /** Clears the captured mutation only if the View still represents this content revision. */
    val onHistoryInvalidationConsumed: ((Long) -> Unit)? = null,
    val noteId: Long? = null,
    val activeBranchId: String? = null,
    val pageContents: List<PageContentData> = emptyList(),
    val noteContentFileStore: NoteContentFileStore? = null,
    val pageBackgroundRenderer: PageBackgroundRenderer,
    val pdfZoomingOutActive: Boolean = false,
    val viewportScaleUnsettled: Boolean = false,
    val pdfViewportId: Long = 0L,
    val pdfMotion: PdfViewportMotionSnapshot = PdfViewportMotionSnapshot.Settled,
    /** The shared motion's quality class still requires visible HIGH while fast or zooming (Phase 7 P7-D, §17.15). */
    val highRequiredWhileMoving: Boolean = false,
    val preferLowQualityPdf: Boolean = false,
    val renderPageBackgrounds: Boolean = true,
    val deferCacheMisses: Boolean = false,
    val onCacheMissDeferred: (() -> Unit)? = null,
    val onRenderedStrokeIds: ((RenderedStrokeConfirmation) -> Unit)? = null,
    val historyFrameId: Long = 0L,
    val onHistoryTileFrameDiagnostics: ((HistoryTileFrameDiagnostics) -> Unit)? = null,
    /** Completion bridge for the persistent-layer coordinator; cache ownership remains renderer-local. */
    val onHistoryTileCached: ((HistoryTileCachedEvent) -> Unit)? = null,
    /** Requests one more frame only after a bounded zoom-gap raster made progress. */
    val onHistoryGapRecoveryProgress: (() -> Unit)? = null,
    /** Emitted only when a building zoom-out core is atomically promoted to active coverage. */
    val onHistoryCoverageCoreActivated: (() -> Unit)? = null,
    val historyCoverageReuseContextSignature: String? = null,
    val immediateViewportCatchUp: Boolean = false,
    val settledIdleDurationMs: Long = Long.MAX_VALUE,
    val prefetchInteractionHint: HistoryPrefetchInteractionHint = HistoryPrefetchInteractionHint.Idle,
    val prefetchEnvironment: HistoryPrefetchEnvironment = HistoryPrefetchEnvironment(),
) {
    internal var qualityCollector: com.lavacrafter.notes.performance.LayerQualityCollector? = null
    val pageContentsByPageIndex: Map<Int, PageContentData> by lazy(LazyThreadSafetyMode.NONE) {
        pageContents.associateBy(PageContentData::pageIndex)
    }
}

data class RenderedStrokeConfirmation(
    val noteId: Long?,
    val branchId: String?,
    val contentRevision: Long,
    val viewportGeneration: Long,
    val sceneGeneration: Long,
    val strokeIds: Set<Int>,
)

internal fun InkHistoryRenderState.confirmRenderedStrokes(strokeIds: Set<Int>) {
    if (strokeIds.isEmpty()) return
    onRenderedStrokeIds?.invoke(
        RenderedStrokeConfirmation(
            noteId = noteId,
            branchId = activeBranchId,
            contentRevision = contentRevision,
            viewportGeneration = viewportGeneration,
            sceneGeneration = sceneGeneration,
            strokeIds = strokeIds,
        )
    )
}

data class HistoryTileFrameDiagnostics(
    val frameId: Long,
    val visibleTileCount: Int,
    val visibleTileRange: String,
    val renderedCurrentCount: Int,
    val exactHitCount: Int,
    val cacheMissSkipCount: Int,
    val staleResultCount: Int,
    val skippedTileCount: Int,
    val staleTileCount: Int,
    val interacting: Boolean,
    val scaleUnsettled: Boolean,
    val zoomOut: Boolean,
    val viewportRect: RectF?,
    val fallback075Count: Int = 0,
    val fallback05Count: Int = 0,
    /** Legacy diagnostic retained for log compatibility; zoom-time tile patching is disabled. */
    val zoomPatchBudgetUsed: Int = 0,
    val visiblePageIds: Set<Long> = emptySet(),
    /** Visible tiles currently drawn from a stale or lower-scale fallback rather than exact high quality. */
    val nonExactTileCount: Int = 0,
    /** Visible planned tiles whose current padded ink region contains renderable strokes. */
    val visibleInkTileCount: Int = 0,
    /** Visible planned tiles that are current and contain no renderable ink. */
    val visibleEmptyTileCount: Int = 0,
    /** Visible ink tiles with no exact or fallback bitmap available in this frame. */
    val visibleUncoveredTileCount: Int = 0,
    /** Visible ink tiles drawn from a fallback bitmap. */
    val visibleFallbackTileCount: Int = 0,
    /** Visible ink tiles still missing an exact bitmap for the requested scale. */
    val visibleExactMissTileCount: Int = 0,
    /** Visible tiles for which a content-current cached candidate was rejected below the density floor. */
    val visibleBelowDensityTileCount: Int = 0,
    /** Visible tiles for which a destructive-stale cached candidate was rejected. */
    val visibleStaleRejectedTileCount: Int = 0,
    /** Visible ink tiles intentionally left transparent because no content-safe candidate existed. */
    val visibleTransparentForCorrectnessTileCount: Int = 0,
    /** Visible ink tiles with no content-safe bitmap meeting the minimum effective density. */
    val visibleQualityMissTileCount: Int = 0,
    /** Lowest effective density among bitmap snapshots actually drawn, or null when none were drawn. */
    val minimumVisibleEffectiveDensity: Float? = null,
    /** Shared hard floor for every bitmap snapshot actually drawn by the history layer. */
    val qualityFloor: Float = HistoryTileQualityContract.MIN_VISIBLE_EFFECTIVE_DENSITY,
    /** Number of actually drawn snapshots below [qualityFloor]; normal rendering keeps this at zero. */
    val belowVisibleDensityFloorCount: Int = 0,
    /** Visible pages using a source BASE whose mutation-dirty pixels are owned elsewhere. */
    val continuityBasePageCount: Int = 0,
    /** Exact-current visible-high entries protected across all currently visible pages. */
    val protectedVisibleTileCount: Int = 0,
    val protectedVisibleBytesKb: Int = 0,
    /** Cache bytes above the history cache soft budget. */
    val cacheOverBudgetKb: Int = 0,
    val cacheTrimBlockedByProtection: Boolean = false,
    val nonVisiblePrefetchSuppressedByOverflow: Boolean = false,
    /** True when the current render state forbids producing any new history tile bitmap. */
    val newTileRendersSuppressed: Boolean = false,
    /** Interactive Pan renders admitted only because no reusable coverage could be displayed. */
    val coverageCriticalPanRenderCount: Int = 0,
    /** Visible priority candidates deferred because their estimated tile cost exceeded the frame budget. */
    val rasterDeferredByEstimatedCostCount: Int = 0,
    /** Live zoom direction relative to the settled/history scale: zoomIn, zoomOut, or none. */
    val zoomDirection: String = "none",
    /** Visible tiles with no exact/reusable/fallback source during zoom-out. */
    val zoomGapCandidateCount: Int = 0,
    /** Visible tiles covered by a current-revision reusable composition. */
    val reusableCoverageCount: Int = 0,
    /** Visible tiles drawn from a current-revision fallback snapshot. */
    val fallbackCoverageCount: Int = 0,
    /** Visible tiles for which no content-safe display candidate existed. */
    val noDisplayCandidateCount: Int = 0,
    /** Tiles rendered by the bounded zoom gap recovery exception. */
    val zoomGapRecoveryCount: Int = 0,
    /** Number of controlled zoom-gap recovery attempts made in this frame. */
    val zoomGapRecoveryAttemptedCount: Int = 0,
    /** Why a zoom-gap recovery candidate was not attempted, when applicable. */
    val zoomGapRecoverySkippedReason: String? = null,
    /** Number of controlled zoom-gap recovery attempts that produced a current snapshot. */
    val zoomGapRecoveryRenderedCount: Int = 0,
    /** The bucket used by the bounded recovery render, when one was produced. */
    val zoomGapRecoveryScaleBucket: Float? = null,
    /** Recovery snapshots rejected by cache lifecycle policy after rasterization. */
    val zoomGapRecoveryCacheRejectedCount: Int = 0,
    /** Recovery snapshots removed by cache lifecycle cleanup in this frame. */
    val zoomGapRecoveryCacheCleanedCount: Int = 0,
    /** Cumulative non-visible history rasters rejected before bitmap generation by cache admission. */
    val prefetchAdmissionRejectedCount: Long = 0L,
    /** Cumulative anomaly count where a completed prefetch raster failed to add net coverage. */
    val prefetchRasterWithoutNetProgressCount: Long = 0L,
    /** History-only atomic composition state; it does not describe PDF or realtime presentation. */
    val presentationMode: String = "Live",
    val presentationGeneration: Long = 0L,
    val presentationBarrierActive: Boolean = false,
    val currentCoverageComplete: Boolean = false,
    val pendingExactComplete: Boolean = false,
    /** A content-safe preceding presentation is supplying transition coverage. */
    val transitionHoldActive: Boolean = false,
    val transitionSourceSnapshotCount: Int = 0,
    val transitionFullyCovered: Boolean = false,
    val targetRequiredTileCount: Int = 0,
    val targetExactCandidateCount: Int = 0,
    val replacementCommitted: Boolean = false,
    val oldPresentationRetired: Boolean = false,
    /** Dynamic zoom-out coverage state; history-only and independent of PDF diagnostics. */
    val minimumReachableViewportScale: Float? = null,
    val minimumLiveScaleRatio: Float? = null,
    val minimumOverviewReady: Boolean = false,
    val continuousGuaranteedMinimumLiveScaleRatio: Float = 1f,
    val zoomOutCoverageLevels: List<String> = emptyList(),
    val activeZoomOutCoverageGeneration: String? = null,
    val buildingZoomOutCoverageGeneration: String? = null,
    val protectedZoomOutCoreTileCount: Int = 0,
    val protectedZoomOutCoreBytesKb: Int = 0,
    val zoomOutCoverageBlockedByCacheAdmission: Boolean = false,
    val zoomOutCoverageSuppressedByEnvironment: Boolean = false,
)

enum class ScrollDirection {
    Up,
    Down,
    None,
}

interface InkHistoryRenderer {
    fun measurementDemandRevision(): Long = 0L
    fun measurementDemandPublishedAtNanos(): Long? = null
    fun setMeasurementOwner(ownerId: String) = Unit
    /** Profile only: builds diagnostics deferred from [render]; the host calls it after the frame's draw stamp. */
    fun flushMeasurementDiagnostics() = Unit
    fun usesEventDrivenDemand(): Boolean {
        return false
    }

    /** Only content handoffs need a draw-time catch-up; viewport-only demand stays event-driven. */
    fun needsSynchronousContentPreparation(state: InkHistoryRenderState): Boolean = false

    /** Publishes immutable scene/viewport demand before the draw-only composition pass. */
    fun prepare(state: InkHistoryRenderState) {
    }

    /**
     * Publishes terminal demand; the returned draw-preparation tail MUST run synchronously
     * before the caller returns to the UI loop. It is not a posted/retained render callback.
     * Standalone renderers can keep their existing atomic preparation.
     */
    fun prepareDemand(state: InkHistoryRenderState): (() -> Unit)? {
        prepare(state)
        return null
    }

    fun render(
        canvas: Canvas,
        state: InkHistoryRenderState,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)? = null
    )

    fun prefetch(state: InkHistoryRenderState) {
    }

    fun hasPendingPrefetchWork(): Boolean {
        return false
    }

    fun cacheRevision(): Long {
        return 0L
    }

    fun cancelPrefetch(reason: String) {
    }

    fun clearDemand() {
        cancelPrefetch("clear-demand")
    }

    fun nextPrefetchDelayMs(): Long {
        return 16L
    }

    fun clearCache() {
    }

    fun trimMemory(level: Int) {
    }

    /** Live reconstructible bitmap memory owned by this renderer. */
    fun residentBitmapBytes(): Long {
        return 0L
    }

    fun close() {
    }
}

internal interface TileLocalInkHistoryRenderer {
    fun renderTileLocal(
        canvas: Canvas,
        state: InkHistoryRenderState,
        renderDocumentRect: RectF,
        tileOriginDocumentX: Double,
        tileOriginDocumentY: Double,
        scaleBucket: Float,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)? = null,
    ): Set<Int>
}

internal interface TileLocalStrokeAppender {
    fun appendTileLocalStrokes(
        canvas: Canvas,
        state: InkHistoryRenderState,
        renderDocumentRect: RectF,
        tileOriginDocumentX: Double,
        tileOriginDocumentY: Double,
        scaleBucket: Float,
        strokes: Collection<Stroke>,
    ): Set<Int>
}

@OptIn(ExperimentalInkCustomBrushApi::class, InkInternalOnlyApi::class)
class AndroidxInkHistoryRenderer : InkHistoryRenderer, TileLocalInkHistoryRenderer, TileLocalStrokeAppender {
    private companion object {
        private const val VERBOSE_STROKE_DRAW_LOG_SAMPLE_RATE = 16
        private var strokeDrawLogCounter = 0

        private fun shouldSampleStrokeDrawLog(): Boolean {
            strokeDrawLogCounter += 1
            return strokeDrawLogCounter == 1 || strokeDrawLogCounter % VERBOSE_STROKE_DRAW_LOG_SAMPLE_RATE == 0
        }
    }

    // Preview and PDF callers use software canvases. Select the same SDK Path
    // fallback directly, avoiding default mesh-support probing allocations.
    // A hardware Canvas must still use the SDK's default mesh-capable strategy.
    private val strokeRenderers = CanvasInkRendererCache { forcePath ->
        CanvasStrokeRenderer.create(forcePathRendering = forcePath)
    }

    override fun close() = strokeRenderers.clear()
    override fun render(
        canvas: Canvas,
        state: InkHistoryRenderState,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?
    ) {
        val drawingData = state.drawingData ?: return
        val pageLayout = state.pageLayout
        val visibleRect = state.viewportRect
        var renderedStrokeCount = 0
        var skippedHiddenStrokeCount = 0
        var skippedViewportStrokeCount = 0
        val renderedStrokeIds = linkedSetOf<Int>()
        val documentToScreenMatrix = state.viewportTransform.documentToScreenMatrix()

        canvas.save()
        try {
            canvas.concat(documentToScreenMatrix)

            if (pageLayout != null) {
                val expandedVisibleRect = visibleRect?.let { visible ->
                    RectF(visible).apply {
                        left -= 500f
                        top -= 500f
                        right += 500f
                        bottom += 500f
                    }
                }
                val pageSpecsToRender = if (expandedVisibleRect != null) {
                    pageLayout.visiblePageSpecs(expandedVisibleRect)
                } else {
                    pageLayout.orderedPageSpecs()
                }
                val readLock = drawingData.lock.readLock()
                readLock.lock()
                try {
                    pageSpecsToRender.forEach pageLoop@{ pageSpec ->
                        val paperRectDocument = pageLayout.pageRect(pageSpec)

                        // viewportRect is already in document space.
                        if (expandedVisibleRect != null) {
                            if (!intersects(paperRectDocument, expandedVisibleRect)) {
                                return@pageLoop
                            }
                        }

                        val pageSaveCount = canvas.save()
                        try {
                            if (state.renderPageBackgrounds) {
                                state.pageBackgroundRenderer.renderPage(
                                    canvas = canvas,
                                    pageIndex = pageSpec.index,
                                    pageRect = paperRectDocument,
                                    viewportRect = visibleRect,
                                    state = state
                                )
                            }
                            canvas.clipRect(paperRectDocument)

                            val pageStrokeViewport = visibleRect?.let { visible ->
                                RectF(visible).apply { intersect(paperRectDocument) }
                            }
                            val pageStrokes = drawingData.strokesInPage(
                                pageId = pageSpec.pageId,
                                pageIndexFallback = pageSpec.index,
                                viewportRect = pageStrokeViewport,
                                pageRect = paperRectDocument,
                            )
                            if (pageStrokes.isNotEmpty()) {
                                pageStrokes.forEach strokeLoop@{ stroke ->
                                    if (stroke.id in state.hiddenStrokeIds) {
                                        skippedHiddenStrokeCount += 1
                                        return@strokeLoop
                                    }
                                    val bounds = StrokeSpaceHelper.strokeBoundsInDocument(stroke, paperRectDocument)
                                    if (visibleRect != null && bounds != null) {
                                        if (!intersects(bounds, visibleRect)) {
                                            skippedViewportStrokeCount += 1
                                            return@strokeLoop
                                        }
                                    }
                                    val rendered = if (strokeDrawer != null) {
                                        strokeDrawer.invoke(stroke.inkStroke)
                                        true
                                    } else {
                                        drawStroke(
                                            canvas = canvas,
                                            stroke = stroke,
                                            pageRectDocument = paperRectDocument,
                                            viewportTransform = state.viewportTransform,
                                            drawStage = "historyFrame",
                                        )
                                    }
                                    if (rendered) {
                                        renderedStrokeIds += stroke.id
                                        renderedStrokeCount += 1
                                    }
                                }
                            }
                        } finally {
                            canvas.restoreToCount(pageSaveCount)
                        }
                    }
                } finally {
                    readLock.unlock()
                }
            } else {
                val dimensions = state.canvasDimensions ?: state.canvasConfig.dimensions
                if (dimensions != null) {
                    val paperRect = RectF(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat())

                    val pageSaveCount = canvas.save()
                    try {
                        if (state.renderPageBackgrounds) {
                            state.pageBackgroundRenderer.renderPage(
                                canvas = canvas,
                                pageIndex = 0,
                                pageRect = paperRect,
                                viewportRect = visibleRect,
                                state = state
                            )
                        }
                        canvas.clipRect(paperRect)

                        val readLock = drawingData.lock.readLock()
                        readLock.lock()
                        try {
                            val pageStrokeViewport = visibleRect?.let { visible ->
                                RectF(visible).apply { intersect(paperRect) }
                            }
                            val pageStrokes = drawingData.strokesInPage(
                                pageIndex = 0,
                                viewportRect = pageStrokeViewport,
                                pageRect = paperRect,
                            )
                            if (pageStrokes.isNotEmpty()) {
                                pageStrokes.forEach strokeLoop@{ stroke ->
                                    if (stroke.id in state.hiddenStrokeIds) {
                                        skippedHiddenStrokeCount += 1
                                        return@strokeLoop
                                    }
                                    val bounds = StrokeSpaceHelper.strokeBoundsInDocument(stroke, paperRect)
                                    if (visibleRect != null && bounds != null) {
                                        if (!intersects(bounds, visibleRect)) {
                                            skippedViewportStrokeCount += 1
                                            return@strokeLoop
                                        }
                                    }
                                    val rendered = if (strokeDrawer != null) {
                                        strokeDrawer.invoke(stroke.inkStroke)
                                        true
                                    } else {
                                        drawStroke(
                                            canvas = canvas,
                                            stroke = stroke,
                                            pageRectDocument = paperRect,
                                            viewportTransform = state.viewportTransform,
                                            drawStage = "historyFrame",
                                        )
                                    }
                                    if (rendered) {
                                        renderedStrokeIds += stroke.id
                                        renderedStrokeCount += 1
                                    }
                                }
                            }
                        } finally {
                            readLock.unlock()
                        }
                    } finally {
                        canvas.restoreToCount(pageSaveCount)
                    }
                }
            }
        } finally {
            canvas.restore()
        }
        state.confirmRenderedStrokes(renderedStrokeIds)
    }

    override fun clearCache() = Unit

    override fun renderTileLocal(
        canvas: Canvas,
        state: InkHistoryRenderState,
        renderDocumentRect: RectF,
        tileOriginDocumentX: Double,
        tileOriginDocumentY: Double,
        scaleBucket: Float,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?
    ): Set<Int> {
        val drawingData = state.drawingData ?: return emptySet()
        val pageLayout = state.pageLayout
        val localViewportRect = HistoryTileGeometry.tileLocalViewport(renderDocumentRect)
        val tileRenderState = state.copy(
            viewportTransform = CanvasViewportTransform(
                scale = scaleBucket,
                offsetX = 0f,
                offsetY = if (state.viewportTransform.invertYAxis) renderDocumentRect.height() * scaleBucket else 0f,
                invertYAxis = state.viewportTransform.invertYAxis,
            ),
            viewportRect = localViewportRect,
            renderScaleBucket = scaleBucket,
        )
        val tileDocumentToScreenMatrix = tileRenderState.viewportTransform.documentToScreenMatrix()
        val renderedStrokeIds = linkedSetOf<Int>()

        canvas.save()
        try {
            canvas.concat(tileDocumentToScreenMatrix)

            if (pageLayout != null) {
                val expandedVisibleRect = RectF(renderDocumentRect).apply {
                    left -= 500f
                    top -= 500f
                    right += 500f
                    bottom += 500f
                }
                val pageSpecsToRender = pageLayout.visiblePageSpecs(expandedVisibleRect)
                val readLock = drawingData.lock.readLock()
                readLock.lock()
                try {
                    pageSpecsToRender.forEach pageLoop@{ pageSpec ->
                        val pageRectDocument = pageLayout.pageRect(pageSpec)
                        if (!intersects(pageRectDocument, expandedVisibleRect)) {
                            return@pageLoop
                        }

                        val pageRectLocal = HistoryTileGeometry.tileLocalRect(
                            documentRect = pageRectDocument,
                            tileOriginDocumentX = tileOriginDocumentX,
                            tileOriginDocumentY = tileOriginDocumentY,
                        )
                        val pageSaveCount = canvas.save()
                        try {
                            if (tileRenderState.renderPageBackgrounds) {
                                tileRenderState.pageBackgroundRenderer.renderPage(
                                    canvas = canvas,
                                    pageIndex = pageSpec.index,
                                    pageRect = pageRectLocal,
                                    viewportRect = localViewportRect,
                                    state = tileRenderState,
                                )
                            }
                            canvas.clipRect(pageRectLocal)

                            val pageStrokeViewport = RectF(renderDocumentRect).apply { intersect(pageRectDocument) }
                            val pageStrokes = drawingData.strokesInPage(
                                pageId = pageSpec.pageId,
                                pageIndexFallback = pageSpec.index,
                                viewportRect = pageStrokeViewport,
                                pageRect = pageRectDocument,
                            )
                            if (pageStrokes.isNotEmpty()) {
                                pageStrokes.forEach strokeLoop@{ stroke ->
                                    if (stroke.id in state.hiddenStrokeIds) {
                                        return@strokeLoop
                                    }
                                    val bounds = StrokeSpaceHelper.strokeBoundsInDocument(stroke, pageRectDocument)
                                    if (bounds != null && !intersects(bounds, renderDocumentRect)) {
                                        return@strokeLoop
                                    }
                                    val rendered = if (strokeDrawer != null) {
                                        strokeDrawer.invoke(stroke.inkStroke)
                                        true
                                    } else {
                                        drawStroke(
                                            canvas = canvas,
                                            stroke = stroke,
                                            pageRectDocument = pageRectDocument,
                                            viewportTransform = tileRenderState.viewportTransform,
                                            localDocumentOriginX = tileOriginDocumentX,
                                            localDocumentOriginY = tileOriginDocumentY,
                                            drawStage = "historyTile",
                                        )
                                    }
                                    if (rendered) {
                                        renderedStrokeIds += stroke.id
                                    }
                                }
                            }
                        } finally {
                            canvas.restoreToCount(pageSaveCount)
                        }
                    }
                } finally {
                    readLock.unlock()
                }
            } else {
                val dimensions = state.canvasDimensions ?: state.canvasConfig.dimensions
                if (dimensions != null) {
                    val pageRectDocument = RectF(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat())
                    val pageRectLocal = HistoryTileGeometry.tileLocalRect(
                        documentRect = pageRectDocument,
                        tileOriginDocumentX = tileOriginDocumentX,
                        tileOriginDocumentY = tileOriginDocumentY,
                    )

                    val pageSaveCount = canvas.save()
                    try {
                        if (tileRenderState.renderPageBackgrounds) {
                            tileRenderState.pageBackgroundRenderer.renderPage(
                                canvas = canvas,
                                pageIndex = 0,
                                pageRect = pageRectLocal,
                                viewportRect = localViewportRect,
                                state = tileRenderState,
                            )
                        }
                        canvas.clipRect(pageRectLocal)

                        val readLock = drawingData.lock.readLock()
                        readLock.lock()
                        try {
                            val pageStrokeViewport = RectF(renderDocumentRect).apply { intersect(pageRectDocument) }
                            val pageStrokes = drawingData.strokesInPage(
                                pageIndex = 0,
                                viewportRect = pageStrokeViewport,
                                pageRect = pageRectDocument,
                            )
                            if (pageStrokes.isNotEmpty()) {
                                pageStrokes.forEach strokeLoop@{ stroke ->
                                    if (stroke.id in state.hiddenStrokeIds) {
                                        return@strokeLoop
                                    }
                                    val bounds = StrokeSpaceHelper.strokeBoundsInDocument(stroke, pageRectDocument)
                                    if (bounds != null && !intersects(bounds, renderDocumentRect)) {
                                        return@strokeLoop
                                    }
                                    val rendered = if (strokeDrawer != null) {
                                        strokeDrawer.invoke(stroke.inkStroke)
                                        true
                                    } else {
                                        drawStroke(
                                            canvas = canvas,
                                            stroke = stroke,
                                            pageRectDocument = pageRectDocument,
                                            viewportTransform = tileRenderState.viewportTransform,
                                            localDocumentOriginX = tileOriginDocumentX,
                                            localDocumentOriginY = tileOriginDocumentY,
                                            drawStage = "historyTile",
                                        )
                                    }
                                    if (rendered) {
                                        renderedStrokeIds += stroke.id
                                    }
                                }
                            }
                        } finally {
                            readLock.unlock()
                        }
                    } finally {
                        canvas.restoreToCount(pageSaveCount)
                    }
                }
            }
        } finally {
            canvas.restore()
        }

        return renderedStrokeIds
    }

    override fun appendTileLocalStrokes(
        canvas: Canvas,
        state: InkHistoryRenderState,
        renderDocumentRect: RectF,
        tileOriginDocumentX: Double,
        tileOriginDocumentY: Double,
        scaleBucket: Float,
        strokes: Collection<Stroke>,
    ): Set<Int> {
        if (strokes.isEmpty()) {
            return emptySet()
        }
        val localViewportRect = HistoryTileGeometry.tileLocalViewport(renderDocumentRect)
        val tileRenderState = state.copy(
            viewportTransform = CanvasViewportTransform(
                scale = scaleBucket,
                offsetX = 0f,
                offsetY = if (state.viewportTransform.invertYAxis) renderDocumentRect.height() * scaleBucket else 0f,
                invertYAxis = state.viewportTransform.invertYAxis,
            ),
            viewportRect = localViewportRect,
            renderScaleBucket = scaleBucket,
        )
        val tileDocumentToScreenMatrix = tileRenderState.viewportTransform.documentToScreenMatrix()
        val renderedStrokeIds = linkedSetOf<Int>()

        canvas.save()
        try {
            canvas.concat(tileDocumentToScreenMatrix)
            strokes.forEach strokeLoop@{ stroke ->
                if (stroke.id in state.hiddenStrokeIds) {
                    return@strokeLoop
                }
                val pageRectDocument = StrokeSpaceHelper.resolvePageRect(
                    stroke = stroke,
                    pageLayout = state.pageLayout,
                    canvasDimensions = state.canvasDimensions,
                    canvasConfig = state.canvasConfig,
                ) ?: return@strokeLoop
                val bounds = StrokeSpaceHelper.strokeBoundsInDocument(stroke, pageRectDocument)
                if (bounds != null && !intersects(bounds, renderDocumentRect)) {
                    return@strokeLoop
                }
                val pageRectLocal = HistoryTileGeometry.tileLocalRect(
                    documentRect = pageRectDocument,
                    tileOriginDocumentX = tileOriginDocumentX,
                    tileOriginDocumentY = tileOriginDocumentY,
                )
                val pageSaveCount = canvas.save()
                try {
                    canvas.clipRect(pageRectLocal)
                    if (
                        drawStroke(
                            canvas = canvas,
                            stroke = stroke,
                            pageRectDocument = pageRectDocument,
                            viewportTransform = tileRenderState.viewportTransform,
                            localDocumentOriginX = tileOriginDocumentX,
                            localDocumentOriginY = tileOriginDocumentY,
                            drawStage = "historyTileAppend",
                        )
                    ) {
                        renderedStrokeIds += stroke.id
                    }
                } finally {
                    canvas.restoreToCount(pageSaveCount)
                }
            }
        } finally {
            canvas.restore()
        }

        return renderedStrokeIds
    }

    private fun intersects(left: RectF, right: RectF): Boolean {
        return left.left < right.right && left.right > right.left && left.top < right.bottom && left.bottom > right.top
    }

    private fun drawStroke(
        canvas: Canvas,
        stroke: Stroke,
        pageRectDocument: RectF,
        viewportTransform: CanvasViewportTransform,
        localDocumentOriginX: Double = 0.0,
        localDocumentOriginY: Double = 0.0,
        drawStage: String,
    ): Boolean {
        val strokeToScreenMatrix = StrokeSpaceHelper.strokeToScreenMatrix(
            stroke = stroke,
            pageRect = pageRectDocument,
            viewportTransform = viewportTransform,
            localDocumentOriginX = localDocumentOriginX,
            localDocumentOriginY = localDocumentOriginY,
        ) ?: return false
        val saveCount = canvas.save()
        try {
            when (stroke.coordinateSpace) {
                StrokeCoordinateSpace.PageLocal -> canvas.translate(
                    (pageRectDocument.left.toDouble() - localDocumentOriginX).toFloat(),
                    (pageRectDocument.top.toDouble() - localDocumentOriginY).toFloat(),
                )
                StrokeCoordinateSpace.DocumentGlobal -> canvas.translate(
                    -localDocumentOriginX.toFloat(),
                    -localDocumentOriginY.toFloat(),
                )
            }
            // Canvas is already transformed; this tells Ink the real screen scale for sampling.
            // textureAnimationProgress=0f means no animation
            strokeRenderers.renderer(canvas.isHardwareAccelerated)
                .draw(canvas, stroke.inkStroke, strokeToScreenMatrix)
            logStrokeDraw(
                drawStage = drawStage,
                stroke = stroke,
                pageRectDocument = pageRectDocument,
                viewportTransform = viewportTransform,
                localDocumentOriginX = localDocumentOriginX,
                localDocumentOriginY = localDocumentOriginY,
            )
            return true
        } catch (e: RuntimeException) {
            android.util.Log.w(
                "AndroidxInkHistoryRenderer",
                "CanvasStrokeRenderer failed for strokeId=${stroke.id}; skipping stroke",
                e
            )
            return false
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    private fun logStrokeDraw(
        drawStage: String,
        stroke: Stroke,
        pageRectDocument: RectF,
        viewportTransform: CanvasViewportTransform,
        localDocumentOriginX: Double,
        localDocumentOriginY: Double,
    ) {
        if ((!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) ||
            stroke.coordinateSpace != StrokeCoordinateSpace.PageLocal ||
            !shouldSampleStrokeDrawLog()
        ) {
            return
        }
        Log.d(
            LONG_NOTE_INK_EXPERIMENT_TAG,
            "historyStroke: stage=$drawStage strokeId=${stroke.id} pageIndex=${stroke.pageIndex} coordinateSpace=${stroke.coordinateSpace} pointCount=${stroke.points.size} pageRect=$pageRectDocument localOrigin=($localDocumentOriginX,$localDocumentOriginY) viewportScale=${viewportTransform.safeScale} viewportOrigin=(${viewportTransform.screenOriginDocumentX},${viewportTransform.screenOriginDocumentY}) ownBounds=${StrokeSpaceHelper.strokeBoundsInOwnSpace(stroke)} documentBounds=${StrokeSpaceHelper.strokeBoundsInDocument(stroke, pageRectDocument)} screenBounds=${StrokeSpaceHelper.strokeBoundsInScreen(stroke, pageRectDocument, viewportTransform, localDocumentOriginX, localDocumentOriginY)}"
        )
    }
}
