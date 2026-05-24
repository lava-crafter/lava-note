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
import com.lavacrafter.notes.canvas.history.CanvasHistoryRedrawBridge
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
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
    private val strokePageCountProvider: () -> Int,
    private val noteDao: NoteDao,
    private val persistChanges: (String, suspend () -> Unit) -> Job,
    private val historyCanvasViewProvider: () -> HistoryCanvasView?,
    private val historyRedrawBridge: CanvasHistoryRedrawBridge,
    private val onViewportFlingFinished: () -> Unit,
) {
    companion object {
        private const val INFINITE_FLING_LIMIT_PX = 1_000_000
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
        val minimumPageCount = maxOf(
            1,
            (pageContentsProvider().maxOfOrNull { it.pageIndex } ?: -1) + 1,
            (imageObjectsProvider().maxOfOrNull { it.pageIndex } ?: -1) + 1,
            (mathWidgetsProvider().maxOfOrNull { it.pageIndex } ?: -1) + 1,
            strokePageCountProvider()
        )
        return PageLayout.build(
            pageContents = pageContentsProvider(),
            defaultPageWidthPx = pageWidthPx,
            defaultPageHeightPx = pageHeightPx,
            pageGapPx = canvasPageGapPxProvider(),
            minimumPageCount = minimumPageCount,
            legacyDocumentHeightPx = state.savedCanvasHeight,
            legacyPageHeightPx = state.savedCanvasPageHeight
        )
    }

    fun persistCanvasMetrics() {
        val canvasConfig = defaultCanvasConfigProvider()
        if (canvasConfig.isInfinite) {
            historyCanvasViewProvider()?.pageLayout = null
            return
        }

        val pageLayout = currentPageLayout()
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
            historyRedrawBridge.requestRedraw(reason = "viewport-fling-finished")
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
        val topAnchorY = canvasTopInsetPx(toolbarHeightPx = toolbarHeightPx, canvasTopGapPx = canvasTopGapPx)
        val documentHeightPx = currentDocumentHeightPx()?.coerceAtLeast(0f) ?: return null
        val visibleHeightPx = (viewportHeight - topAnchorY).coerceAtLeast(1f)
        val scrollRangePx = (documentHeightPx * currentScale - visibleHeightPx).coerceAtLeast(0f)
        if (scrollRangePx <= 0f) {
            return null
        }
        val targetOffsetY = topAnchorY - (progress.coerceIn(0f, 1f) * scrollRangePx)
        return normalizedViewportOffsets(
            proposedOffsetX = currentOffsetX,
            proposedOffsetY = targetOffsetY,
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
        val layout = currentPageLayout() ?: return null
        val topAnchorY = canvasTopInsetPx(toolbarHeightPx = toolbarHeightPx, canvasTopGapPx = canvasTopGapPx)
        val targetOffsetY = topAnchorY - layout.pageTop(pageIndex) * currentScale
        return normalizedViewportOffsets(
            proposedOffsetX = currentOffsetX,
            proposedOffsetY = targetOffsetY,
            currentScale = currentScale,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            toolbarHeightPx = toolbarHeightPx,
            canvasTopGapPx = canvasTopGapPx,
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
        if (defaultCanvasConfigProvider().isInfinite) {
            return Offset(proposedOffsetX, proposedOffsetY)
        }

        val layout = currentPageLayout()
        val pageWidthPx = layout?.documentWidthPx ?: state.savedCanvasWidth ?: defaultCanvasConfigProvider().dimensions?.width?.toFloat()
            ?: return Offset(proposedOffsetX, proposedOffsetY)
        val documentHeightPx = layout?.documentHeightPx ?: currentDocumentHeightPx() ?: return Offset(proposedOffsetX, proposedOffsetY)
        val contentWidthPx = pageWidthPx * currentScale
        val contentHeightPx = documentHeightPx * currentScale
        val topAnchorY = canvasTopInsetPx(toolbarHeightPx = toolbarHeightPx, canvasTopGapPx = canvasTopGapPx)
        val visibleHeightPx = (viewportHeight - topAnchorY).coerceAtLeast(1f)

        val clampedX = if (contentWidthPx <= viewportWidth) {
            (viewportWidth - contentWidthPx) / 2f
        } else {
            proposedOffsetX.coerceIn(viewportWidth - contentWidthPx, 0f)
        }

        val bottomLimitY = if (contentHeightPx <= visibleHeightPx) {
            topAnchorY
        } else {
            topAnchorY - (contentHeightPx - visibleHeightPx)
        }

        val clampedY = proposedOffsetY.coerceIn(bottomLimitY, topAnchorY)
        return Offset(clampedX, clampedY)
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
        if (defaultCanvasConfigProvider().isInfinite) {
            startInfiniteFling(
                velocityX = velocityX,
                velocityY = velocityY,
                viewportWidth = viewportWidth,
                viewportHeight = viewportHeight,
                toolbarHeightPx = toolbarHeightPx,
                canvasTopGapPx = canvasTopGapPx,
            )
            return
        }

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
                    val updatedOffsets = normalizedViewportOffsets(
                        proposedOffsetX = viewportScroller.currX.toFloat(),
                        proposedOffsetY = viewportScroller.currY.toFloat(),
                        currentScale = currentCanvasScale(),
                        viewportWidth = viewportWidth,
                        viewportHeight = viewportHeight,
                        toolbarHeightPx = toolbarHeightPx,
                        canvasTopGapPx = canvasTopGapPx,
                    )
                    state.offsetX = updatedOffsets.x
                    state.offsetY = updatedOffsets.y
                    withFrameNanos { }
                }
            } finally {
                state.isTransforming = false
                state.viewportFlingJob = null
                onViewportFlingFinished()
            }
        }
    }

    private fun startInfiniteFling(
        velocityX: Float,
        velocityY: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        toolbarHeightPx: Float,
        canvasTopGapPx: Float,
    ) {
        cancelFling()
        viewportScroller.fling(
            state.offsetX.roundToInt(),
            state.offsetY.roundToInt(),
            velocityX.roundToInt(),
            velocityY.roundToInt(),
            -INFINITE_FLING_LIMIT_PX,
            INFINITE_FLING_LIMIT_PX,
            -INFINITE_FLING_LIMIT_PX,
            INFINITE_FLING_LIMIT_PX,
            0,
            0
        )
        state.viewportFlingJob = scope.launch {
            state.isTransforming = true
            try {
                while (viewportScroller.computeScrollOffset()) {
                    val updatedOffsets = normalizedViewportOffsets(
                        proposedOffsetX = viewportScroller.currX.toFloat(),
                        proposedOffsetY = viewportScroller.currY.toFloat(),
                        currentScale = currentCanvasScale(),
                        viewportWidth = viewportWidth,
                        viewportHeight = viewportHeight,
                        toolbarHeightPx = toolbarHeightPx,
                        canvasTopGapPx = canvasTopGapPx,
                    )
                    state.offsetX = updatedOffsets.x
                    state.offsetY = updatedOffsets.y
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
        val canvasConfig = defaultCanvasConfigProvider()
        val currentViewportWidth = viewportWidth.roundToInt()
        val currentViewportHeight = viewportHeight.roundToInt()
        if (currentViewportWidth <= 0 || currentViewportHeight <= 0) {
            return
        }

        val currentViewportSize = Size(currentViewportWidth, currentViewportHeight)
        val topAnchorY = canvasTopInsetPx(toolbarHeightPx = toolbarHeightPx, canvasTopGapPx = canvasTopGapPx)
        val previousCanvasDimensions = state.lastCanvasDimensions
        val canvasDimensionsChanged = previousCanvasDimensions != null &&
            canvasDimensions != null &&
            previousCanvasDimensions != canvasDimensions

        fun fitScaleFor(dimensions: Size?): Float? {
            val targetDimensions = dimensions ?: return null
            val availableHeightPx = (viewportHeight - topAnchorY).coerceAtLeast(1f)
            return minOf(
                viewportWidth / targetDimensions.width.coerceAtLeast(1).toFloat(),
                availableHeightPx / targetDimensions.height.coerceAtLeast(1).toFloat(),
            )
        }

        if (canvasConfig.isInfinite) {
            if (state.scale < 0f) {
                state.scale = 1f
                state.offsetX = viewportWidth / 2f
                state.offsetY = topAnchorY + (viewportHeight - topAnchorY) / 2f
                state.initialViewportSet = true
            }

            val previousViewportSize = state.lastViewportSize
            if (state.initialViewportSet && previousViewportSize != null && previousViewportSize != currentViewportSize) {
                cancelFling()
                val currentScale = currentCanvasScale()
                val anchorDocumentPoint = viewportCenterDocumentPoint(
                    offsetX = state.offsetX,
                    offsetY = state.offsetY,
                    scale = currentScale,
                    viewportWidth = previousViewportSize.width.toFloat(),
                    viewportHeight = previousViewportSize.height.toFloat(),
                    topAnchorY = topAnchorY
                )
                val targetVisibleHeightPx = (currentViewportHeight.toFloat() - topAnchorY).coerceAtLeast(1f)
                val targetCenterX = currentViewportWidth / 2f
                val targetCenterY = topAnchorY + targetVisibleHeightPx / 2f
                val viewportTransform = CanvasViewportTransform(
                    scale = currentScale,
                    offsetX = targetCenterX - anchorDocumentPoint.x * currentScale,
                    offsetY = targetCenterY - anchorDocumentPoint.y * currentScale,
                )
                state.offsetX = viewportTransform.offsetX
                state.offsetY = viewportTransform.offsetY
            }
            state.lastViewportSize = currentViewportSize
            state.lastCanvasDimensions = canvasDimensions
            return
        }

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
            state.lastCanvasDimensions = canvasDimensions
            return
        }

        if (!state.initialViewportSet && canvasDimensions != null) {
            state.scale = minCanvasScale
            state.offsetX = (viewportWidth - canvasDimensions.width * state.scale) / 2f
            state.offsetY = topAnchorY
            state.initialViewportSet = true
            state.lastViewportSize = currentViewportSize
            state.lastCanvasDimensions = canvasDimensions
            return
        }

        if (state.scale < 0f && canvasDimensions == null) {
            state.scale = 1f
            state.offsetX = 0f
            state.offsetY = topAnchorY
            state.lastViewportSize = currentViewportSize
            state.lastCanvasDimensions = canvasDimensions
            return
        }

        val previousViewportSize = state.lastViewportSize
        if (state.initialViewportSet && (
                (previousViewportSize != null && previousViewportSize != currentViewportSize) ||
                    canvasDimensionsChanged
                )) {
            cancelFling()
            val currentScale = currentCanvasScale()
            val previousFitScale = fitScaleFor(previousCanvasDimensions)
            val targetScale = if (
                canvasDimensionsChanged &&
                previousFitScale != null &&
                abs(currentScale - previousFitScale) <= 0.01f
            ) {
                minCanvasScale
            } else {
                currentScale
            }
            val anchorViewportWidth = previousViewportSize?.width?.toFloat() ?: currentViewportWidth.toFloat()
            val anchorViewportHeight = previousViewportSize?.height?.toFloat() ?: currentViewportHeight.toFloat()
            val anchorDocumentPoint = viewportCenterDocumentPoint(
                offsetX = state.offsetX,
                offsetY = state.offsetY,
                scale = currentScale,
                viewportWidth = anchorViewportWidth,
                viewportHeight = anchorViewportHeight,
                topAnchorY = topAnchorY
            )
            val targetVisibleHeightPx = (currentViewportHeight.toFloat() - topAnchorY).coerceAtLeast(1f)
            val targetCenterX = currentViewportWidth / 2f
            val targetCenterY = topAnchorY + targetVisibleHeightPx / 2f
            val proposedOffsetX = targetCenterX - anchorDocumentPoint.x * targetScale
            val proposedOffsetY = targetCenterY - anchorDocumentPoint.y * targetScale
            val normalizedOffsets = normalizedViewportOffsets(
                proposedOffsetX = proposedOffsetX,
                proposedOffsetY = proposedOffsetY,
                currentScale = targetScale,
                viewportWidth = currentViewportWidth.toFloat(),
                viewportHeight = currentViewportHeight.toFloat(),
                toolbarHeightPx = toolbarHeightPx,
                canvasTopGapPx = canvasTopGapPx,
            )
            state.scale = targetScale
            state.offsetX = normalizedOffsets.x
            state.offsetY = normalizedOffsets.y
        }
        state.lastViewportSize = currentViewportSize
        state.lastCanvasDimensions = canvasDimensions
    }
}
