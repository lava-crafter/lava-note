// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.viewport

import android.util.Size
import android.util.Log
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.HistoryCanvasView
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.math.notePageIndexForCanvas
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val SPRING_BACK_DURATION_NANOS = 180_000_000f
private const val PAGE_CREATION_SCROLL_DURATION_NANOS = 280_000_000f

internal fun fastDeceleratingViewportProgress(linearProgress: Float): Float {
    val remaining = 1f - linearProgress.coerceIn(0f, 1f)
    return 1f - remaining * remaining * remaining
}

internal class CanvasViewportController(
    private val noteId: Long,
    private val state: CanvasUiState,
    private val scope: CoroutineScope,
    private val viewportScroller: ViewportFlingScroller,
    private val defaultCanvasConfigProvider: () -> CanvasConfig,
    private val canvasPageGapPxProvider: () -> Float,
    private val pageContentsProvider: () -> List<PageContentData>,
    private val imageObjectsProvider: () -> List<ImageObjectData>,
    private val mathWidgetsProvider: () -> List<MathWidget>,
    private val layoutRevisionProvider: () -> Int,
    private val strokePageCountProvider: () -> Int,
    private val noteDao: NoteDao,
    private val persistChanges: (String, suspend () -> Unit) -> Job,
    private val historyCanvasViewProvider: () -> HistoryCanvasView?,
    private val historyRedrawScheduler: HistoryRedrawScheduler,
    private val onViewportFlingFinished: () -> Unit,
    private val bottomEdgePullReleaseListener: BottomEdgePullReleaseListener = BottomEdgePullReleaseListener {},
    private val onViewportSpringBackFinished: () -> Unit = {},
    private val onViewportMotionStarted: (com.lavacrafter.notes.canvas.render.CanvasMotionSource, com.lavacrafter.notes.canvas.render.CanvasMotionPhase) -> Unit = { _, _ -> },
    private val onViewportMotionCancelled: () -> Unit = {},
    private val awaitFrameNanos: suspend () -> Long = { withFrameNanos { it } },
) {
    private data class PageLayoutCacheKey(
        val pageWidthPx: Float,
        val pageHeightPx: Float,
        val pageGapPx: Float,
        val minimumPageCount: Int,
        val strokePageCount: Int,
        val legacyDocumentHeightPx: Float?,
        val legacyPageHeightPx: Float?,
        val layoutRevision: Int,
    )

    private var cachedPageLayoutKey: PageLayoutCacheKey? = null
    private var cachedPageLayout: PageLayout? = null
    private val flingLifecycle = ViewportFlingLifecycle()
    private var flingOwnsTransforming = false
    private var springBackJob: Job? = null
    private var springBackOwnsTransforming = false
    private var verticalOverscroll: VerticalDragBoundaryResult? = null
    private var pendingInitialViewport: PreciseViewportPosition? = null
    private var speculativeViewportCheckpoint: PreciseViewportPosition? = null

    /** Queues a persisted viewport until the first valid page/toolbar geometry is available. */
    fun requestInitialViewport(position: PreciseViewportPosition?) {
        if (position == null) return
        if (state.initialViewportSet) {
            if (state.hasUserInteractedWithViewport) return
            state.lastViewportGeometry?.let { geometry ->
                CanvasViewportGeometryCalculator.restore(position, geometry)?.let { restored ->
                    state.updateViewport(restored)
                }
            }
            return
        }
        if (pendingInitialViewport == position) return
        pendingInitialViewport = position
        state.lastViewportGeometry?.let { geometry ->
            CanvasViewportGeometryCalculator.restore(position, geometry)?.let { restored ->
                state.updateViewport(restored)
                state.initialViewportSet = true
                pendingInitialViewport = null
            }
        }
    }

    fun markUserViewportInteraction() {
        state.hasUserInteractedWithViewport = true
    }

    fun canvasTopInsetPx(toolbarHeightPx: Float, canvasTopGapPx: Float): Float {
        val bounds = state.toolbarBoundsPx ?: return state.statusBarHeightPx + toolbarHeightPx + canvasTopGapPx
        val toolbarTouchesTop = bounds.top <= (state.statusBarHeightPx + canvasTopGapPx * 2f)
        return if (toolbarTouchesTop) {
            (state.statusBarHeightPx + bounds.bottom + canvasTopGapPx).coerceAtLeast(state.statusBarHeightPx + canvasTopGapPx)
        } else {
            state.statusBarHeightPx + canvasTopGapPx
        }
    }

    fun currentPageLayout(): PageLayout? {
        val canvasConfig = defaultCanvasConfigProvider()
        val pageWidthPx = state.savedCanvasWidth ?: canvasConfig.dimensions?.width?.toFloat() ?: return null
        val pageHeightPx = state.savedCanvasPageHeight ?: canvasConfig.dimensions?.height?.toFloat() ?: return null
        val pageGapPx = canvasPageGapPxProvider()
        val layoutRevision = layoutRevisionProvider()
        val strokePageCount = strokePageCountProvider()
        cachedPageLayoutKey?.let { key ->
            if (
                key.pageWidthPx == pageWidthPx &&
                key.pageHeightPx == pageHeightPx &&
                key.pageGapPx == pageGapPx &&
                key.legacyDocumentHeightPx == state.savedCanvasHeight &&
                key.legacyPageHeightPx == state.savedCanvasPageHeight &&
                key.layoutRevision == layoutRevision &&
                key.strokePageCount == strokePageCount
            ) {
                cachedPageLayout?.let { return it }
            }
        }
        val pageContents = pageContentsProvider()
        val imageObjects = imageObjectsProvider()
        val mathWidgets = mathWidgetsProvider()
        val minimumPageCount = maxOf(
            1,
            pageContents.size,
        )
        val cacheKey = PageLayoutCacheKey(
            pageWidthPx = pageWidthPx,
            pageHeightPx = pageHeightPx,
            pageGapPx = pageGapPx,
            minimumPageCount = minimumPageCount,
            strokePageCount = strokePageCount,
            legacyDocumentHeightPx = state.savedCanvasHeight,
            legacyPageHeightPx = state.savedCanvasPageHeight,
            layoutRevision = layoutRevision,
        )
        if (cacheKey == cachedPageLayoutKey) {
            cachedPageLayout?.let { return it }
        }
        return PageLayout.build(
            pageContents = pageContents,
            defaultPageWidthPx = pageWidthPx,
            defaultPageHeightPx = pageHeightPx,
            pageGapPx = pageGapPx,
            minimumPageCount = minimumPageCount,
        ).also { layout ->
            cachedPageLayoutKey = cacheKey
            cachedPageLayout = layout
        }
    }

    fun persistCanvasMetrics() {
        val pageLayout = currentPageLayout()
        val canvasConfig = defaultCanvasConfigProvider()
        val currentWidth = state.savedCanvasWidth ?: canvasConfig.dimensions?.width?.toFloat() ?: return
        val defaultPageHeight = state.savedCanvasPageHeight ?: canvasConfig.dimensions?.height?.toFloat() ?: return
        val totalHeight = pageLayout?.documentHeightPx ?: state.savedCanvasHeight ?: defaultPageHeight
        state.savedCanvasHeight = totalHeight
        state.savedCanvasPageHeight = defaultPageHeight
        historyCanvasViewProvider()?.pageLayout = pageLayout
        historyCanvasViewProvider()?.pageGapPx = canvasPageGapPxProvider()
        persistChanges("updateCanvasSize noteId=$noteId") {
            val note = noteDao.getNoteById(noteId) ?: return@persistChanges
            if (note.canvasHeight != totalHeight || note.canvasPageHeight != defaultPageHeight || note.canvasWidth != currentWidth) {
                noteDao.updateNote(
                    note.copy(
                        canvasWidth = currentWidth,
                        canvasHeight = totalHeight,
                        canvasPageHeight = defaultPageHeight
                    )
                )
            }
            historyRedrawScheduler.requestRedraw("viewport-fling-finished")
        }
    }

    fun currentDocumentHeightPx(): Float? {
        return currentPageLayout()?.documentHeightPx
            ?: state.savedCanvasHeight
            ?: defaultCanvasConfigProvider().dimensions?.height?.toFloat()
    }

    fun currentPageHeightPx(): Float? {
        return state.savedCanvasPageHeight ?: defaultCanvasConfigProvider().dimensions?.height?.toFloat()
    }

    fun currentCanvasScale(): Float {
        return if (state.scale < 0f) 1f else state.scale
    }

    fun currentPreciseViewportPosition(): PreciseViewportPosition {
        return state.preciseViewportPosition()
    }
    internal fun isNavigationAnimationActive(): Boolean =
        state.viewportFlingJob?.isActive == true || springBackJob?.isActive == true

    /** Starts a checkpoint for uncommitted input admission, never for a whole touch stream. */
    fun beginSpeculativeViewportTransaction() {
        if (speculativeViewportCheckpoint == null) {
            speculativeViewportCheckpoint = currentPreciseViewportPosition()
        }
    }

    /** Accepts the pending admission by discarding its short-lived checkpoint. */
    fun commitSpeculativeViewportTransaction() {
        speculativeViewportCheckpoint = null
    }

    /** Restores only viewport work performed while the current admission was still pending. */
    fun rollbackSpeculativeViewportTransaction(): Boolean {
        val checkpoint = speculativeViewportCheckpoint ?: return false
        speculativeViewportCheckpoint = null
        val hadMotion = isNavigationAnimationActive()
        cancelFling(publishTermination = false)
        verticalOverscroll = null
        state.updateViewport(checkpoint)
        if (hadMotion) onViewportMotionCancelled()
        return true
    }

    fun positionForFastScrollProgress(
        progress: Float,
        currentScale: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        toolbarHeightPx: Float,
        canvasTopGapPx: Float,
    ): PreciseViewportPosition? {
        verticalOverscroll = null
        val topAnchorY = canvasTopInsetPx(toolbarHeightPx = toolbarHeightPx, canvasTopGapPx = canvasTopGapPx)
        val documentHeightPx = currentDocumentHeightPx()?.coerceAtLeast(0f) ?: return null
        val safeScale = currentScale.coerceAtLeast(0.001f)
        val minDocumentTop = -topAnchorY.toDouble() / safeScale.toDouble()
        val maxDocumentTop = documentHeightPx.toDouble() - viewportHeight.toDouble() / safeScale.toDouble()
        if (maxDocumentTop <= minDocumentTop) {
            return null
        }
        return normalizedViewportPosition(
            proposedScreenOriginDocumentX = state.preciseScreenOriginDocumentX,
            proposedScreenOriginDocumentY = minDocumentTop + (maxDocumentTop - minDocumentTop) * progress.coerceIn(0f, 1f).toDouble(),
            currentScale = currentScale,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            toolbarHeightPx = toolbarHeightPx,
            canvasTopGapPx = canvasTopGapPx,
        )
    }

    fun positionForPageIndex(
        pageIndex: Int,
        currentScale: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        toolbarHeightPx: Float,
        canvasTopGapPx: Float,
    ): PreciseViewportPosition? {
        verticalOverscroll = null
        val layout = currentPageLayout() ?: return null
        val topAnchorY = canvasTopInsetPx(toolbarHeightPx = toolbarHeightPx, canvasTopGapPx = canvasTopGapPx)
        val safeScale = currentScale.coerceAtLeast(0.001f)
        return normalizedViewportPosition(
            proposedScreenOriginDocumentX = state.preciseScreenOriginDocumentX,
            proposedScreenOriginDocumentY = layout.pageTop(pageIndex).toDouble() - topAnchorY.toDouble() / safeScale.toDouble(),
            currentScale = currentScale,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            toolbarHeightPx = toolbarHeightPx,
            canvasTopGapPx = canvasTopGapPx,
        )
    }

    fun normalizedViewportPosition(
        proposedScreenOriginDocumentX: Double,
        proposedScreenOriginDocumentY: Double,
        currentScale: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        toolbarHeightPx: Float,
        canvasTopGapPx: Float,
    ): PreciseViewportPosition {
        val layout = currentPageLayout()
        val pageWidthPx = layout?.documentWidthPx ?: state.savedCanvasWidth ?: defaultCanvasConfigProvider().dimensions?.width?.toFloat()
            ?: return PreciseViewportPosition(currentScale, proposedScreenOriginDocumentX, proposedScreenOriginDocumentY)
        val documentHeightPx = layout?.documentHeightPx ?: currentDocumentHeightPx()
            ?: return PreciseViewportPosition(currentScale, proposedScreenOriginDocumentX, proposedScreenOriginDocumentY)
        val safeScale = currentScale.coerceAtLeast(0.001f)
        val topAnchorY = canvasTopInsetPx(toolbarHeightPx = toolbarHeightPx, canvasTopGapPx = canvasTopGapPx)
        val visibleHeightPx = (viewportHeight - topAnchorY).coerceAtLeast(1f)
        val minDocumentLeft = if (pageWidthPx * safeScale <= viewportWidth) {
            -((viewportWidth - pageWidthPx * safeScale) * 0.5f / safeScale).toDouble()
        } else {
            0.0
        }
        val maxDocumentLeft = if (pageWidthPx * safeScale <= viewportWidth) {
            minDocumentLeft
        } else {
            (pageWidthPx - viewportWidth / safeScale).toDouble()
        }
        val minDocumentTop = -topAnchorY.toDouble() / safeScale.toDouble()
        val maxDocumentTop = if (documentHeightPx * safeScale <= visibleHeightPx) {
            minDocumentTop
        } else {
            documentHeightPx.toDouble() - viewportHeight.toDouble() / safeScale.toDouble()
        }
        return PreciseViewportPosition(
            scale = currentScale,
            screenOriginDocumentX = proposedScreenOriginDocumentX.coerceIn(minDocumentLeft, maxDocumentLeft),
            screenOriginDocumentY = proposedScreenOriginDocumentY.coerceIn(minDocumentTop, maxDocumentTop),
        )
    }

    /**
     * Keeps a resting viewport inside the document after the window, toolbar or page layout changed.
     *
     * Not while the note loads: until its pages are read the layout has a single page, and a tab keeps
     * its viewport while its document is unloaded (memory pressure in the background unloads the
     * documents of inactive tabs). Fitting to that layout would move the tab to the end of page one.
     */
    fun keepRestingViewportInDocument(
        isRealPageLayout: Boolean,
        viewportWidth: Float,
        viewportHeight: Float,
        toolbarHeightPx: Float,
        canvasTopGapPx: Float,
    ) {
        if (!isRealPageLayout || state.toolbarBoundsPx == null || !state.initialViewportSet) return
        val current = state.preciseViewportPosition()
        val normalized = normalizedViewportPosition(
            proposedScreenOriginDocumentX = current.screenOriginDocumentX,
            proposedScreenOriginDocumentY = current.screenOriginDocumentY,
            currentScale = currentCanvasScale(),
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            toolbarHeightPx = toolbarHeightPx,
            canvasTopGapPx = canvasTopGapPx,
        )
        if (
            normalized.screenOriginDocumentX != current.screenOriginDocumentX ||
            normalized.screenOriginDocumentY != current.screenOriginDocumentY
        ) {
            state.updateViewport(normalized)
        }
    }

    fun normalizedViewportOffsets(
        proposedOffsetX: Float,
        proposedOffsetY: Float,
        currentScale: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        toolbarHeightPx: Float,
        canvasTopGapPx: Float,
    ): Offset {
        val normalizedPosition = normalizedViewportPosition(
            proposedScreenOriginDocumentX = PreciseViewport.fromOffsets(
                scale = currentScale,
                offsetX = proposedOffsetX,
                offsetY = proposedOffsetY,
            ).screenOriginDocumentX,
            proposedScreenOriginDocumentY = PreciseViewport.fromOffsets(
                scale = currentScale,
                offsetX = proposedOffsetX,
                offsetY = proposedOffsetY,
            ).screenOriginDocumentY,
            currentScale = currentScale,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            toolbarHeightPx = toolbarHeightPx,
            canvasTopGapPx = canvasTopGapPx,
        )
        return Offset(
            PreciseViewport.offsetX(normalizedPosition),
            PreciseViewport.offsetY(normalizedPosition),
        )
    }

    fun positionForDirectDrag(
        proposedScreenOriginDocumentX: Double,
        proposedScreenOriginDocumentY: Double,
        currentScale: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        toolbarHeightPx: Float,
        canvasTopGapPx: Float,
        maximumOverscrollPx: Float,
    ): PreciseViewportPosition {
        rememberViewportBounds(viewportWidth, viewportHeight, toolbarHeightPx, canvasTopGapPx)
        val undampedProposedDocumentY = VerticalViewportBoundaryPolicy.undampedProposedDocumentY(
            visualProposedDocumentY = proposedScreenOriginDocumentY,
            previousResult = verticalOverscroll,
            scale = currentScale,
        )
        val strictPosition = normalizedViewportPosition(
            proposedScreenOriginDocumentX = proposedScreenOriginDocumentX,
            proposedScreenOriginDocumentY = undampedProposedDocumentY,
            currentScale = currentScale,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            toolbarHeightPx = toolbarHeightPx,
            canvasTopGapPx = canvasTopGapPx,
        )
        val boundaryResult = VerticalViewportBoundaryPolicy.resolveDirectDrag(
            proposedDocumentY = undampedProposedDocumentY,
            strictDocumentY = strictPosition.screenOriginDocumentY,
            scale = currentScale,
            viewportHeightPx = viewportHeight,
            configuration = VerticalViewportBoundaryConfiguration(maximumOverscrollPx),
        )
        verticalOverscroll = boundaryResult.takeIf { it.edge != null }
        return strictPosition.copy(screenOriginDocumentY = boundaryResult.resolvedDocumentY)
    }

    fun hasDirectTouchOverscroll(): Boolean = verticalOverscroll?.edge != null

    /** Ends a one-finger pull when a gesture changes to multi-touch. */
    fun clearDirectTouchOverscroll() {
        if (verticalOverscroll == null) return
        verticalOverscroll = null
        val currentPosition = currentPreciseViewportPosition()
        val strictPosition = normalizedViewportPosition(
            proposedScreenOriginDocumentX = currentPosition.screenOriginDocumentX,
            proposedScreenOriginDocumentY = currentPosition.screenOriginDocumentY,
            currentScale = currentPosition.scale,
            viewportWidth = lastViewportWidth,
            viewportHeight = lastViewportHeight,
            toolbarHeightPx = lastToolbarHeight,
            canvasTopGapPx = lastCanvasTopGap,
        )
        if (currentPosition != strictPosition) state.updateViewport(strictPosition)
    }

    fun currentBottomEdgePullDistancePx(): Float {
        return verticalOverscroll
            ?.takeIf { it.edge == ViewportEdge.Bottom }
            ?.pullDistancePx
            ?: 0f
    }

    fun springBackIfNeeded(
        releaseListener: BottomEdgePullReleaseListener = bottomEdgePullReleaseListener,
    ): Boolean {
        val overscroll = verticalOverscroll ?: return false
        if (overscroll.edge == ViewportEdge.Bottom) {
            releaseListener.onBottomEdgePullReleased(
                BottomEdgePullRelease(
                    pullDistancePx = overscroll.pullDistancePx,
                    overscrollDistancePx = overscroll.overscrollDistancePx,
                    releaseVelocityPxPerSecond = 0f,
                    gestureDurationMs = 0L,
                    wasDirectTouch = true,
                ),
            )
        }
        val startPosition = currentPreciseViewportPosition()
        val targetPosition = normalizedViewportPosition(
            proposedScreenOriginDocumentX = startPosition.screenOriginDocumentX,
            proposedScreenOriginDocumentY = startPosition.screenOriginDocumentY,
            currentScale = startPosition.scale,
            viewportWidth = lastViewportWidth,
            viewportHeight = lastViewportHeight,
            toolbarHeightPx = lastToolbarHeight,
            canvasTopGapPx = lastCanvasTopGap,
        )
        if (startPosition == targetPosition) {
            verticalOverscroll = null
            return false
        }
        val springOverscroll = verticalOverscroll
        cancelFling(preserveViewportPosition = true, publishTermination = false)
        verticalOverscroll = springOverscroll
        val springToken = flingLifecycle.start()
        onViewportMotionStarted(com.lavacrafter.notes.canvas.render.CanvasMotionSource.ManualPan, com.lavacrafter.notes.canvas.render.CanvasMotionPhase.Rebound)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            springBackOwnsTransforming = true
            state.isTransforming = true
            var startFrameNanos = 0L
            try {
                while (flingLifecycle.isCurrent(springToken)) {
                    val frameNanos = awaitFrameNanos()
                    if (startFrameNanos == 0L) startFrameNanos = frameNanos
                    val progress = ((frameNanos - startFrameNanos).toFloat() / SPRING_BACK_DURATION_NANOS).coerceIn(0f, 1f)
                    val eased = 1f - (1f - progress) * (1f - progress)
                    state.updateViewport(
                        startPosition.copy(
                            screenOriginDocumentX = startPosition.screenOriginDocumentX +
                                (targetPosition.screenOriginDocumentX - startPosition.screenOriginDocumentX) * eased,
                            screenOriginDocumentY = startPosition.screenOriginDocumentY +
                                (targetPosition.screenOriginDocumentY - startPosition.screenOriginDocumentY) * eased,
                        ),
                    )
                    if (progress >= 1f) break
                }
            } finally {
                if (flingLifecycle.isCurrent(springToken)) {
                    verticalOverscroll = null
                    springBackOwnsTransforming = false
                    state.isTransforming = false
                    springBackJob = null
                    onViewportSpringBackFinished()
                }
            }
        }
        springBackJob = job
        job.start()
        return true
    }

    fun acceptDocumentGeometryForAnimatedTransition(
        documentWidthPx: Float,
        documentHeightPx: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        topAnchorY: Float,
        minCanvasScale: Float,
    ) {
        state.lastViewportSize = Size(viewportWidth.roundToInt(), viewportHeight.roundToInt())
        state.lastViewportGeometry = CanvasViewportGeometry(
            documentWidth = documentWidthPx,
            documentHeight = documentHeightPx,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            topAnchorY = topAnchorY,
            minScale = minCanvasScale,
        )
    }

    fun animateToViewportOffsets(
        targetOffsetX: Float,
        targetOffsetY: Float,
        targetScale: Float,
    ): Job? {
        if (!targetOffsetX.isFinite() || !targetOffsetY.isFinite() || !targetScale.isFinite() || targetScale <= 0f) {
            return null
        }
        val startPosition = currentPreciseViewportPosition()
        val targetPosition = PreciseViewport.fromOffsets(
            scale = targetScale,
            offsetX = targetOffsetX,
            offsetY = targetOffsetY,
        )
        if (startPosition == targetPosition) {
            cancelFling(preserveViewportPosition = true)
            return null
        }
        cancelFling(preserveViewportPosition = true, publishTermination = false)

        val animationToken = flingLifecycle.start()
        onViewportMotionStarted(com.lavacrafter.notes.canvas.render.CanvasMotionSource.ProgrammaticNavigation, com.lavacrafter.notes.canvas.render.CanvasMotionPhase.Programmatic)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            flingOwnsTransforming = true
            state.isTransforming = true
            var startFrameNanos = 0L
            var reachedTarget = false
            try {
                while (flingLifecycle.isCurrent(animationToken)) {
                    val frameNanos = awaitFrameNanos()
                    if (startFrameNanos == 0L) startFrameNanos = frameNanos
                    val linearProgress =
                        ((frameNanos - startFrameNanos).toFloat() / PAGE_CREATION_SCROLL_DURATION_NANOS)
                            .coerceIn(0f, 1f)
                    val easedProgress = fastDeceleratingViewportProgress(linearProgress)
                    state.updateViewport(
                        PreciseViewportPosition(
                            scale = startPosition.scale + (targetPosition.scale - startPosition.scale) * easedProgress,
                            screenOriginDocumentX = startPosition.screenOriginDocumentX +
                                (targetPosition.screenOriginDocumentX - startPosition.screenOriginDocumentX) * easedProgress,
                            screenOriginDocumentY = startPosition.screenOriginDocumentY +
                                (targetPosition.screenOriginDocumentY - startPosition.screenOriginDocumentY) * easedProgress,
                        ),
                    )
                    if (linearProgress >= 1f) {
                        reachedTarget = true
                        break
                    }
                }
            } finally {
                if (flingLifecycle.isCurrent(animationToken)) {
                    if (reachedTarget) state.updateViewport(targetPosition)
                    flingOwnsTransforming = false
                    state.isTransforming = false
                    state.viewportFlingJob = null
                    onViewportFlingFinished()
                }
            }
        }
        state.viewportFlingJob = job
        job.start()
        return job
    }

    private var lastViewportWidth = 0f
    private var lastViewportHeight = 0f
    private var lastToolbarHeight = 0f
    private var lastCanvasTopGap = 0f

    private fun rememberViewportBounds(
        viewportWidth: Float,
        viewportHeight: Float,
        toolbarHeightPx: Float,
        canvasTopGapPx: Float,
    ) {
        lastViewportWidth = viewportWidth
        lastViewportHeight = viewportHeight
        lastToolbarHeight = toolbarHeightPx
        lastCanvasTopGap = canvasTopGapPx
    }

    fun cancelFling(preserveViewportPosition: Boolean = false, publishTermination: Boolean = true) {
        val hadMotion = state.viewportFlingJob != null || springBackJob != null
        val hadDirectTouchOverscroll = verticalOverscroll != null
        flingLifecycle.invalidate()
        viewportScroller.forceFinished(true)
        state.viewportFlingJob?.cancel()
        state.viewportFlingJob = null
        springBackJob?.cancel()
        springBackJob = null
        if (flingOwnsTransforming || springBackOwnsTransforming) {
            flingOwnsTransforming = false
            springBackOwnsTransforming = false
            state.isTransforming = false
        }
        if (hadDirectTouchOverscroll) {
            val currentPosition = currentPreciseViewportPosition()
            verticalOverscroll = null
            if (!preserveViewportPosition) {
                val targetPosition = normalizedViewportPosition(
                    proposedScreenOriginDocumentX = currentPosition.screenOriginDocumentX,
                    proposedScreenOriginDocumentY = currentPosition.screenOriginDocumentY,
                    currentScale = currentPosition.scale,
                    viewportWidth = lastViewportWidth,
                    viewportHeight = lastViewportHeight,
                    toolbarHeightPx = lastToolbarHeight,
                    canvasTopGapPx = lastCanvasTopGap,
                )
                if (currentPosition != targetPosition) state.updateViewport(targetPosition)
            }
        }
        // Token invalidation suppresses finally/completion. Publish the actual stopped position
        // explicitly; replacements suppress this intermediate stop and publish their own owner.
        if (hadMotion && publishTermination) onViewportMotionCancelled()
    }

    fun startFling(
        velocityX: Float,
        velocityY: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        toolbarHeightPx: Float,
        canvasTopGapPx: Float,
    ) {
        rememberViewportBounds(viewportWidth, viewportHeight, toolbarHeightPx, canvasTopGapPx)
        if (!velocityX.isFinite() || !velocityY.isFinite()) return
        val layout = currentPageLayout()
        val pageWidthPx = layout?.documentWidthPx ?: state.savedCanvasWidth ?: defaultCanvasConfigProvider().dimensions?.width?.toFloat() ?: return
        val startPosition = currentPreciseViewportPosition()
        if (!startPosition.scale.isFinite() || startPosition.scale < 0.001f) return
        val currentScale = startPosition.scale
        val documentHeightPx = layout?.documentHeightPx ?: currentDocumentHeightPx() ?: return
        val topAnchorY = canvasTopInsetPx(toolbarHeightPx = toolbarHeightPx, canvasTopGapPx = canvasTopGapPx)
        val contentWidthPx = pageWidthPx * currentScale
        val contentHeightPx = documentHeightPx * currentScale
        val visibleHeightPx = (viewportHeight - topAnchorY).coerceAtLeast(1f)
        val minX = if (contentWidthPx <= viewportWidth) {
            (viewportWidth - contentWidthPx) / 2f
        } else {
            viewportWidth - contentWidthPx
        }
        val maxX = if (contentWidthPx <= viewportWidth) {
            (viewportWidth - contentWidthPx) / 2f
        } else {
            0f
        }
        val minY = if (contentHeightPx <= visibleHeightPx) {
            topAnchorY
        } else {
            topAnchorY - (contentHeightPx - visibleHeightPx)
        }
        val maxY = topAnchorY
        val trajectory = ViewportFlingTrajectory(
            startPosition = startPosition,
            bounds = ViewportFlingOffsetBounds(minX = minX, maxX = maxX, minY = minY, maxY = maxY),
            velocityX = velocityX,
            velocityY = velocityY,
        )

        cancelFling(publishTermination = false)
        val flingToken = flingLifecycle.start()
        onViewportMotionStarted(com.lavacrafter.notes.canvas.render.CanvasMotionSource.Fling, com.lavacrafter.notes.canvas.render.CanvasMotionPhase.Fling)
        viewportScroller.fling(
            0,
            0,
            velocityX.roundToInt(),
            velocityY.roundToInt(),
            trajectory.deltaXRange.first,
            trajectory.deltaXRange.last,
            trajectory.deltaYRange.first,
            trajectory.deltaYRange.last,
        )
        if (com.lavacrafter.notes.BuildConfig.ENABLE_CANVAS_MEASUREMENT_DETAILS) profileFlingStartCount++
        val flingJob = scope.launch(start = CoroutineStart.LAZY) {
            if (!flingLifecycle.isCurrent(flingToken)) {
                return@launch
            }
            state.isTransforming = true
            flingOwnsTransforming = true
            try {
                while (flingLifecycle.isCurrent(flingToken) && viewportScroller.computeScrollOffset()) {
                    val sample = trajectory.sample(viewportScroller.currentX, viewportScroller.currentY)
                    state.updateViewport(sample.position)
                    awaitFrameNanos()
                }
            } finally {
                if (flingLifecycle.isCurrent(flingToken)) {
                    flingOwnsTransforming = false
                    state.isTransforming = false
                    state.viewportFlingJob = null
                    onViewportFlingFinished()
                }
            }
        }
        state.viewportFlingJob = flingJob
        flingJob.start()
    }

    internal var profileFlingStartCount: Long = 0
        private set

    fun handleViewportSizeChanged(
        canvasDimensions: Size?,
        isRealPageLayout: Boolean,
        documentWidthPx: Float?,
        documentHeightPx: Float?,
        viewportWidth: Float,
        viewportHeight: Float,
        minCanvasScale: Float,
        toolbarHeightPx: Float,
        canvasTopGapPx: Float,
    ) {
        val currentViewportWidth = viewportWidth.roundToInt()
        val currentViewportHeight = viewportHeight.roundToInt()
        if (currentViewportWidth <= 0 || currentViewportHeight <= 0) {
            return
        }

        val currentViewportSize = Size(currentViewportWidth, currentViewportHeight)
        val topAnchorY = canvasTopInsetPx(toolbarHeightPx = toolbarHeightPx, canvasTopGapPx = canvasTopGapPx)

        if (canvasDimensions == null) {
            val bootstrapWidth = state.savedCanvasWidth ?: viewportWidth.coerceAtLeast(1f)
            val bootstrapPageHeight = state.savedCanvasPageHeight
                ?: (viewportHeight - topAnchorY).coerceAtLeast(1f)
            val bootstrapHeight = state.savedCanvasHeight ?: bootstrapPageHeight
            val shouldBootstrap =
                state.savedCanvasWidth == null ||
                    state.savedCanvasPageHeight == null ||
                    state.savedCanvasHeight == null
            if (shouldBootstrap) {
                state.savedCanvasWidth = bootstrapWidth
                state.savedCanvasPageHeight = bootstrapPageHeight
                state.savedCanvasHeight = bootstrapHeight
                Log.d(
                    "CanvasViewportController",
                    "bootstrapped canvas metrics width=$bootstrapWidth pageHeight=$bootstrapPageHeight height=$bootstrapHeight viewport=${viewportWidth}x$viewportHeight topAnchorY=$topAnchorY"
                )
            }
        }

        if (state.toolbarBoundsPx == null) {
            state.lastViewportSize = currentViewportSize
            return
        }

        val geometry = if (isRealPageLayout) {
            val documentWidth = documentWidthPx ?: canvasDimensions?.width?.toFloat()
            val documentHeight = documentHeightPx ?: canvasDimensions?.height?.toFloat()
            if (documentWidth != null && documentHeight != null) {
                CanvasViewportGeometry(
                    documentWidth = documentWidth,
                    documentHeight = documentHeight,
                    viewportWidth = viewportWidth,
                    viewportHeight = viewportHeight,
                    topAnchorY = topAnchorY,
                    minScale = minCanvasScale,
                )
            } else {
                null
            }
        } else {
            null
        }

        if (!state.initialViewportSet && geometry != null) {
            if (state.viewportFlingJob != null || springBackJob != null) {
                cancelFling()
            }
            val restored = pendingInitialViewport?.let {
                CanvasViewportGeometryCalculator.restore(it, geometry)
            }
            state.updateViewport(restored ?: CanvasViewportGeometryCalculator.initialFit(geometry))
            state.initialViewportSet = true
            pendingInitialViewport = null
            state.lastViewportSize = currentViewportSize
            state.lastViewportGeometry = geometry
            return
        }

        if (state.scale < 0f && geometry == null) {
            state.updateViewport(scale = 1f, offsetX = 0f, offsetY = topAnchorY)
            state.lastViewportSize = currentViewportSize
            return
        }

        val previousGeometry = state.lastViewportGeometry
        if (state.initialViewportSet && previousGeometry != null && geometry != null && previousGeometry != geometry) {
            // A fling or spring stopped by the resize (the device turning) publishes its stop only once the
            // viewport fits the new size: the layers keep the stopped viewport, and a stop published before
            // the fit would hold them at the old origin while images and math move to the new one.
            val hadMotion = state.viewportFlingJob != null || springBackJob != null
            cancelFling(publishTermination = false)
            state.updateViewport(
                CanvasViewportGeometryCalculator.reconcile(
                    current = state.preciseViewportPosition(),
                    previousGeometry = previousGeometry,
                    newGeometry = geometry,
                )
            )
            if (hadMotion) onViewportMotionCancelled()
        }
        state.lastViewportSize = currentViewportSize
        if (geometry != null) {
            state.lastViewportGeometry = geometry
        }
    }
}
