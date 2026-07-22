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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.canvas.ui.canvasFastScrollPresentation

@Stable
internal class CanvasFastScrollState(
    visibleState: androidx.compose.runtime.MutableState<Boolean>,
    interactiveState: androidx.compose.runtime.MutableState<Boolean>,
    draggingState: androidx.compose.runtime.MutableState<Boolean>,
    lastScrollSampleOffsetYState: androidx.compose.runtime.MutableState<Float>,
) {
    var visible by visibleState
    var interactive by interactiveState
    var dragging by draggingState
    private var lastScrollSampleOffsetY by lastScrollSampleOffsetYState
    private var verticalDragActive = false

    fun scrollProgress(
        viewportTopDocument: Double,
        documentHeightPx: Float?,
        currentScale: Float,
        viewportHeight: Float,
        topAnchorY: Float,
    ): Float {
        val documentHeight = documentHeightPx?.coerceAtLeast(0f) ?: return 0f
        val safeScale = currentScale.coerceAtLeast(0.001f)
        val minDocumentTop = -topAnchorY.toDouble() / safeScale.toDouble()
        val maxDocumentTop = documentHeight.toDouble() - viewportHeight.toDouble() / safeScale.toDouble()
        val documentRange = (maxDocumentTop - minDocumentTop).coerceAtLeast(0.0)
        return if (documentRange <= 0.0) {
            0f
        } else {
            ((viewportTopDocument - minDocumentTop) / documentRange).toFloat().coerceIn(0f, 1f)
        }
    }

    fun updateScrollState(offsetY: Float, isTransforming: Boolean, flingActive: Boolean) {
        val offsetChanged = offsetY != lastScrollSampleOffsetY
        if (isTransforming && !flingActive) {
            verticalDragActive = verticalDragActive || offsetChanged
        } else if (!isTransforming && !flingActive) {
            verticalDragActive = false
        }
        lastScrollSampleOffsetY = offsetY
        applyPresentation(verticalScrollActive = verticalDragActive || flingActive)
    }

    fun onDragStateChange(
        dragging: Boolean,
        cancelViewportFling: () -> Unit,
        setHistoryCanvasInteracting: (Boolean) -> Unit,
    ) {
        this.dragging = dragging
        if (dragging) {
            cancelViewportFling()
        }
        applyPresentation(verticalScrollActive = false)
        setHistoryCanvasInteracting(dragging)
    }

    fun onProgressChange(
        progress: Float,
        currentOffsetX: Float,
        currentScale: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        toolbarHeightPx: Float,
        canvasTopGapPx: Float,
        resolveOffset: (Float, Float, Float, Float, Float, Float, Float) -> Offset?,
        setOffsets: (Offset) -> Unit,
    ) {
        resolveOffset(
            progress,
            currentOffsetX,
            currentScale,
            viewportWidth,
            viewportHeight,
            toolbarHeightPx,
            canvasTopGapPx,
        )?.let { nextOffset ->
            setOffsets(nextOffset)
        }
    }

    fun applyProgress(
        progress: Float,
        currentScale: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        toolbarHeightPx: Float,
        canvasTopGapPx: Float,
        viewportController: CanvasViewportController,
        applyViewportPosition: (PreciseViewportPosition) -> Unit,
    ) {
        viewportController.positionForFastScrollProgress(
            progress = progress,
            currentScale = currentScale,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            toolbarHeightPx = toolbarHeightPx,
            canvasTopGapPx = canvasTopGapPx,
        )?.let { position ->
            applyViewportPosition(position)
        }
    }

    fun onPageSelected(
        pageIndex: Int,
        currentOffsetX: Float,
        currentScale: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        toolbarHeightPx: Float,
        canvasTopGapPx: Float,
        resolveOffset: (Int, Float, Float, Float, Float, Float, Float) -> Offset?,
        setOffsets: (Offset) -> Unit,
    ) {
        resolveOffset(
            pageIndex,
            currentOffsetX,
            currentScale,
            viewportWidth,
            viewportHeight,
            toolbarHeightPx,
            canvasTopGapPx,
        )?.let(setOffsets)
    }

    fun applyPageSelection(
        pageIndex: Int,
        currentScale: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        toolbarHeightPx: Float,
        canvasTopGapPx: Float,
        viewportController: CanvasViewportController,
        applyViewportPosition: (PreciseViewportPosition) -> Unit,
        onPageSelectedCallback: () -> Unit = {},
    ) {
        viewportController.positionForPageIndex(
            pageIndex = pageIndex,
            currentScale = currentScale,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            toolbarHeightPx = toolbarHeightPx,
            canvasTopGapPx = canvasTopGapPx,
        )?.let { position ->
            applyViewportPosition(position)
                onPageSelectedCallback()
        }
    }

    private fun applyPresentation(verticalScrollActive: Boolean) {
        val presentation = canvasFastScrollPresentation(
            verticalScrollActive = verticalScrollActive,
            fastScrollDragActive = dragging,
        )
        visible = presentation.visible
        interactive = presentation.interactive
    }
}

@Composable
internal fun rememberCanvasFastScrollState(): CanvasFastScrollState {
    val visibleState = remember { mutableStateOf(false) }
    val interactiveState = remember { mutableStateOf(false) }
    val draggingState = remember { mutableStateOf(false) }
    val lastScrollSampleOffsetYState = remember { mutableStateOf(0f) }
    return remember {
        CanvasFastScrollState(
            visibleState = visibleState,
            interactiveState = interactiveState,
            draggingState = draggingState,
            lastScrollSampleOffsetYState = lastScrollSampleOffsetYState,
        )
    }
}
