package com.lavacrafter.notes.canvas.viewport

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

import android.util.Size
import android.util.Log
import android.widget.OverScroller
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.HistoryCanvasView
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal class CanvasViewportController(
    private val noteId: Long,
    private val state: CanvasUiState,
    private val scope: CoroutineScope,
    private val viewportScroller: OverScroller,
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
            (pageContents.maxOfOrNull { it.pageIndex } ?: -1) + 1,
            (imageObjects.maxOfOrNull { it.pageIndex } ?: -1) + 1,
            (mathWidgets.maxOfOrNull { it.pageIndex } ?: -1) + 1,
            strokePageCount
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
            legacyDocumentHeightPx = state.savedCanvasHeight,
            legacyPageHeightPx = state.savedCanvasPageHeight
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

    fun fastScrollProgress(
        offsetY: Float,
        currentScale: Float,
        viewportHeight: Float,
        toolbarHeightPx: Float,
        canvasTopGapPx: Float,
    ): Float {
        val topAnchorY = canvasTopInsetPx(toolbarHeightPx = toolbarHeightPx, canvasTopGapPx = canvasTopGapPx)
        val documentHeightPx = currentDocumentHeightPx()?.coerceAtLeast(0f) ?: return 0f
        val visibleHeightPx = (viewportHeight - topAnchorY).coerceAtLeast(1f)
        val scrollRangePx = (documentHeightPx * currentScale - visibleHeightPx).coerceAtLeast(0f)
        return if (scrollRangePx <= 0f) {
            0f
        } else {
            ((topAnchorY - offsetY) / scrollRangePx).coerceIn(0f, 1f)
        }
    }

    fun offsetForFastScrollProgress(
        progress: Float,
        currentOffsetX: Float,
        currentScale: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        toolbarHeightPx: Float,
        canvasTopGapPx: Float,
    ): Offset? {
        return positionForFastScrollProgress(
            progress = progress,
            currentScale = currentScale,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            toolbarHeightPx = toolbarHeightPx,
            canvasTopGapPx = canvasTopGapPx,
        )?.let { position ->
            Offset(PreciseViewport.offsetX(position), PreciseViewport.offsetY(position))
        }
    }

    fun positionForFastScrollProgress(
        progress: Float,
        currentScale: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        toolbarHeightPx: Float,
        canvasTopGapPx: Float,
    ): PreciseViewportPosition? {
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

    fun offsetForPageIndex(
        pageIndex: Int,
        currentOffsetX: Float,
        currentScale: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        toolbarHeightPx: Float,
        canvasTopGapPx: Float,
    ): Offset? {
        return positionForPageIndex(
            pageIndex = pageIndex,
            currentScale = currentScale,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            toolbarHeightPx = toolbarHeightPx,
            canvasTopGapPx = canvasTopGapPx,
        )?.let { position ->
            Offset(PreciseViewport.offsetX(position), PreciseViewport.offsetY(position))
        }
    }

    fun positionForPageIndex(
        pageIndex: Int,
        currentScale: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        toolbarHeightPx: Float,
        canvasTopGapPx: Float,
    ): PreciseViewportPosition? {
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

    fun cancelFling() {
        state.viewportFlingJob?.cancel()
    }

    fun startFling(
        velocityX: Float,
        velocityY: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        toolbarHeightPx: Float,
        canvasTopGapPx: Float,
    ) {
        val layout = currentPageLayout()
        val pageWidthPx = layout?.documentWidthPx ?: state.savedCanvasWidth ?: defaultCanvasConfigProvider().dimensions?.width?.toFloat() ?: return
        val currentScale = currentCanvasScale()
        val documentHeightPx = layout?.documentHeightPx ?: currentDocumentHeightPx() ?: return
        val topAnchorY = canvasTopInsetPx(toolbarHeightPx = toolbarHeightPx, canvasTopGapPx = canvasTopGapPx)
        val contentWidthPx = pageWidthPx * currentScale
        val contentHeightPx = documentHeightPx * currentScale
        val visibleHeightPx = (viewportHeight - topAnchorY).coerceAtLeast(1f)
        val minX = if (contentWidthPx <= viewportWidth) {
            ((viewportWidth - contentWidthPx) / 2f).roundToInt()
        } else {
            (viewportWidth - contentWidthPx).roundToInt()
        }
        val maxX = if (contentWidthPx <= viewportWidth) {
            ((viewportWidth - contentWidthPx) / 2f).roundToInt()
        } else {
            0
        }
        val minY = if (contentHeightPx <= visibleHeightPx) {
            topAnchorY.roundToInt()
        } else {
            (topAnchorY - (contentHeightPx - visibleHeightPx)).roundToInt()
        }
        val maxY = topAnchorY.roundToInt()

        cancelFling()
        viewportScroller.fling(
            state.offsetX.roundToInt(),
            state.offsetY.roundToInt(),
            velocityX.roundToInt(),
            velocityY.roundToInt(),
            minX,
            maxX,
            minY,
            maxY,
            0,
            0
        )
        state.viewportFlingJob = scope.launch {
            state.isTransforming = true
            try {
                while (viewportScroller.computeScrollOffset()) {
                    val updatedPosition = normalizedViewportPosition(
                        proposedScreenOriginDocumentX = PreciseViewport.fromOffsets(
                            scale = currentCanvasScale(),
                            offsetX = viewportScroller.currX.toFloat(),
                            offsetY = viewportScroller.currY.toFloat(),
                        ).screenOriginDocumentX,
                        proposedScreenOriginDocumentY = PreciseViewport.fromOffsets(
                            scale = currentCanvasScale(),
                            offsetX = viewportScroller.currX.toFloat(),
                            offsetY = viewportScroller.currY.toFloat(),
                        ).screenOriginDocumentY,
                        currentScale = currentCanvasScale(),
                        viewportWidth = viewportWidth,
                        viewportHeight = viewportHeight,
                        toolbarHeightPx = toolbarHeightPx,
                        canvasTopGapPx = canvasTopGapPx,
                    )
                    state.updateViewport(updatedPosition)
                    withFrameNanos { }
                }
            } finally {
                state.isTransforming = false
                state.viewportFlingJob = null
                onViewportFlingFinished()
            }
        }
    }

    fun handleViewportSizeChanged(
        canvasDimensions: Size?,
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

        if (!state.initialViewportSet && canvasDimensions != null) {
            state.updateViewport(
                scale = minCanvasScale,
                offsetX = (viewportWidth - canvasDimensions.width * minCanvasScale) / 2f,
                offsetY = topAnchorY,
            )
            state.initialViewportSet = true
            state.lastViewportSize = currentViewportSize
            return
        }

        if (state.scale < 0f && canvasDimensions == null) {
            state.updateViewport(scale = 1f, offsetX = 0f, offsetY = topAnchorY)
            state.lastViewportSize = currentViewportSize
            return
        }

        val previousViewportSize = state.lastViewportSize
        if (state.initialViewportSet && previousViewportSize != null && previousViewportSize != currentViewportSize) {
            cancelFling()
            val currentScale = currentCanvasScale()
            val currentPosition = state.preciseViewportPosition()
            val previousVisibleCenterY = topAnchorY + (previousViewportSize.height.toDouble() - topAnchorY.toDouble()) * 0.5
            val anchorDocumentPoint = Offset(
                x = (currentPosition.screenOriginDocumentX + previousViewportSize.width.toDouble() / (2.0 * currentScale.coerceAtLeast(0.001f).toDouble())).toFloat(),
                y = (currentPosition.screenOriginDocumentY + previousVisibleCenterY / currentScale.coerceAtLeast(0.001f).toDouble()).toFloat(),
            )
            val targetVisibleHeightPx = (currentViewportHeight.toFloat() - topAnchorY).coerceAtLeast(1f)
            val targetCenterX = currentViewportWidth / 2f
            val targetCenterY = topAnchorY + targetVisibleHeightPx / 2f
            val proposedOffsetX = targetCenterX - anchorDocumentPoint.x * currentScale
            val proposedOffsetY = targetCenterY - anchorDocumentPoint.y * currentScale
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
                viewportWidth = currentViewportWidth.toFloat(),
                viewportHeight = currentViewportHeight.toFloat(),
                toolbarHeightPx = toolbarHeightPx,
                canvasTopGapPx = canvasTopGapPx,
            )
            state.updateViewport(normalizedPosition)
        }
        state.lastViewportSize = currentViewportSize
    }
}
