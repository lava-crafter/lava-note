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
    private val historyRedrawBridge: CanvasHistoryRedrawBridge,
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
        val pageGapPx = canvasPageGapPxProvider()
        val layoutRevision = layoutRevisionProvider()
        val strokePageCount = strokePageCountProvider()
        val pageContents = pageContentsProvider()
        val pageWidthPx = resolvedDefaultPageWidth(pageContents) ?: return null
        val pageHeightPx = resolvedDefaultPageHeight(pageContents) ?: return null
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
        val finiteDefaultDimensions = finiteDefaultDimensions()
        val persistedWidth: Float
        val persistedHeight: Float
        val persistedPageHeight: Float?
        if (pageLayout != null) {
            val firstPage = pageLayout.pageSpecs.firstOrNull()
            persistedWidth = firstPage?.widthPx
                ?: state.savedCanvasWidth
                ?: finiteDefaultDimensions?.width?.toFloat()
                ?: return
            persistedHeight = pageLayout.documentHeightPx
            persistedPageHeight = firstPage?.heightPx
                ?: state.savedCanvasPageHeight
                ?: finiteDefaultDimensions?.height?.toFloat()
                ?: return
            state.savedCanvasPageHeight = persistedPageHeight
        } else {
            persistedWidth = state.savedCanvasWidth
                ?: finiteDefaultDimensions?.width?.toFloat()
                ?: return
            persistedHeight = state.savedCanvasHeight
                ?: finiteDefaultDimensions?.height?.toFloat()
                ?: return
            persistedPageHeight = state.savedCanvasPageHeight?.takeIf(::isReasonablePageDimension)
        }
        state.savedCanvasWidth = persistedWidth
        state.savedCanvasHeight = persistedHeight
        historyCanvasViewProvider()?.pageLayout = pageLayout
        historyCanvasViewProvider()?.pageGapPx = canvasPageGapPxProvider()
        persistChanges("updateCanvasSize noteId=$noteId") {
            val note = noteDao.getNoteById(noteId) ?: return@persistChanges
            if (note.canvasHeight != persistedHeight || note.canvasPageHeight != persistedPageHeight || note.canvasWidth != persistedWidth) {
                noteDao.updateNote(
                    note.copy(
                        canvasWidth = persistedWidth,
                        canvasHeight = persistedHeight,
                        canvasPageHeight = persistedPageHeight
                    )
                )
            }
            historyRedrawBridge.requestRedraw(reason = "viewport-fling-finished")
        }
    }

    fun currentDocumentHeightPx(): Float? {
        return currentPageLayout()?.documentHeightPx
            ?: state.savedCanvasHeight
            ?: finiteDefaultDimensions()?.height?.toFloat()
    }

    fun currentPageHeightPx(): Float? {
        return currentPageLayout()?.pageSpecs?.firstOrNull()?.heightPx
            ?: state.savedCanvasPageHeight?.takeIf(::isReasonablePageDimension)
            ?: finiteDefaultDimensions()?.height?.toFloat()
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
            val finiteDefaultDimensions = finiteDefaultDimensions()
            val bootstrapWidth = state.savedCanvasWidth
                ?: finiteDefaultDimensions?.width?.toFloat()
                ?: viewportWidth.coerceAtLeast(1f)
            val bootstrapPageHeight = state.savedCanvasPageHeight
                ?: finiteDefaultDimensions?.height?.toFloat()
            val bootstrapHeight = state.savedCanvasHeight
                ?: bootstrapPageHeight
                ?: (viewportHeight - topAnchorY).coerceAtLeast(1f)
            val shouldBootstrap =
                state.savedCanvasWidth == null ||
                    (state.savedCanvasPageHeight == null && bootstrapPageHeight != null) ||
                    state.savedCanvasHeight == null
            if (shouldBootstrap) {
                if (state.savedCanvasWidth == null) {
                    state.savedCanvasWidth = bootstrapWidth
                }
                if (state.savedCanvasPageHeight == null && bootstrapPageHeight != null) {
                    state.savedCanvasPageHeight = bootstrapPageHeight
                }
                if (state.savedCanvasHeight == null) {
                    state.savedCanvasHeight = bootstrapHeight
                }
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
            state.scale = minCanvasScale
            state.offsetX = (viewportWidth - canvasDimensions.width * state.scale) / 2f
            state.offsetY = topAnchorY
            state.initialViewportSet = true
            state.lastViewportSize = currentViewportSize
            return
        }

        if (state.scale < 0f && canvasDimensions == null) {
            state.scale = 1f
            state.offsetX = 0f
            state.offsetY = topAnchorY
            state.lastViewportSize = currentViewportSize
            return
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
            val proposedOffsetX = targetCenterX - anchorDocumentPoint.x * currentScale
            val proposedOffsetY = targetCenterY - anchorDocumentPoint.y * currentScale
            val normalizedOffsets = normalizedViewportOffsets(
                proposedOffsetX = proposedOffsetX,
                proposedOffsetY = proposedOffsetY,
                currentScale = currentScale,
                viewportWidth = currentViewportWidth.toFloat(),
                viewportHeight = currentViewportHeight.toFloat(),
                toolbarHeightPx = toolbarHeightPx,
                canvasTopGapPx = canvasTopGapPx,
            )
            state.offsetX = normalizedOffsets.x
            state.offsetY = normalizedOffsets.y
        }
        state.lastViewportSize = currentViewportSize
    }

    private fun finiteDefaultDimensions(): Size? {
        return defaultCanvasConfigProvider().dimensions?.takeIf {
            isReasonablePageDimension(it.width.toFloat()) && isReasonablePageDimension(it.height.toFloat())
        }
    }

    private fun resolvedDefaultPageWidth(pageContents: List<PageContentData>): Float? {
        return state.savedCanvasWidth?.takeIf(::isReasonablePageDimension)
            ?: pageContents.firstNotNullOfOrNull(::pageContentWidthOrNull)
            ?: finiteDefaultDimensions()?.width?.toFloat()
    }

    private fun resolvedDefaultPageHeight(pageContents: List<PageContentData>): Float? {
        return state.savedCanvasPageHeight?.takeIf(::isReasonablePageDimension)
            ?: pageContents.firstNotNullOfOrNull(::pageContentHeightOrNull)
            ?: finiteDefaultDimensions()?.height?.toFloat()
    }

    private fun pageContentWidthOrNull(pageContent: PageContentData): Float? {
        return when {
            isReasonablePageDimension(pageContent.pageWidthPx) -> pageContent.pageWidthPx
            pageContent.type == com.lavacrafter.notes.data.PageContentType.PDF && isReasonablePageDimension(pageContent.sourcePageWidth) -> pageContent.sourcePageWidth
            else -> null
        }
    }

    private fun pageContentHeightOrNull(pageContent: PageContentData): Float? {
        return when {
            isReasonablePageDimension(pageContent.pageHeightPx) -> pageContent.pageHeightPx
            pageContent.type == com.lavacrafter.notes.data.PageContentType.PDF && isReasonablePageDimension(pageContent.sourcePageHeight) -> pageContent.sourcePageHeight
            else -> null
        }
    }

    private fun isReasonablePageDimension(value: Float): Boolean {
        return value.isFinite() && value in 100f..10000f
    }
}
