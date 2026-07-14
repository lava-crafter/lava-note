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

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.canvas.viewport.PreciseViewportPosition

@Stable
internal class CanvasFastScrollState(
    visibleState: androidx.compose.runtime.MutableState<Boolean>,
    draggingState: androidx.compose.runtime.MutableState<Boolean>,
    visibleUntilMsState: androidx.compose.runtime.MutableLongState,
    lastScrollSampleTimeMsState: androidx.compose.runtime.MutableLongState,
    lastScrollSampleOffsetYState: androidx.compose.runtime.MutableState<Float>,
) {
    var visible by visibleState
    var dragging by draggingState
    private var visibleUntilMs by visibleUntilMsState
    private var lastScrollSampleTimeMs by lastScrollSampleTimeMsState
    private var lastScrollSampleOffsetY by lastScrollSampleOffsetYState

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

    fun updateVisibility(offsetY: Float, isTransforming: Boolean, flingActive: Boolean, nowMs: Long = SystemClock.uptimeMillis()) {
        val dt = (nowMs - lastScrollSampleTimeMs).coerceAtLeast(1L)
        val dy = kotlin.math.abs(offsetY - lastScrollSampleOffsetY)
        val velocityPxPerSec = dy * 1000f / dt
        if (velocityPxPerSec >= 1400f || flingActive) {
            visible = true
            visibleUntilMs = nowMs + 700L
        } else if (nowMs > visibleUntilMs && !isTransforming) {
            visible = false
        }
        lastScrollSampleTimeMs = nowMs
        lastScrollSampleOffsetY = offsetY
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
        nowMs: Long = SystemClock.uptimeMillis(),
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
            visible = true
            setOffsets(nextOffset)
            updateVisibility(
                offsetY = nextOffset.y,
                isTransforming = false,
                flingActive = true,
                nowMs = nowMs,
            )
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
        nowMs: Long = SystemClock.uptimeMillis(),
    ) {
        viewportController.positionForFastScrollProgress(
            progress = progress,
            currentScale = currentScale,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            toolbarHeightPx = toolbarHeightPx,
            canvasTopGapPx = canvasTopGapPx,
        )?.let { position ->
            visible = true
            applyViewportPosition(position)
            updateVisibility(
                offsetY = PreciseViewport.offsetY(position),
                isTransforming = false,
                flingActive = true,
                nowMs = nowMs,
            )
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
}

@Composable
internal fun rememberCanvasFastScrollState(): CanvasFastScrollState {
    val visibleState = remember { mutableStateOf(false) }
    val draggingState = remember { mutableStateOf(false) }
    val visibleUntilMsState = remember { mutableLongStateOf(0L) }
    val lastScrollSampleTimeMsState = remember { mutableLongStateOf(0L) }
    val lastScrollSampleOffsetYState = remember { mutableStateOf(0f) }
    return remember {
        CanvasFastScrollState(
            visibleState = visibleState,
            draggingState = draggingState,
            visibleUntilMsState = visibleUntilMsState,
            lastScrollSampleTimeMsState = lastScrollSampleTimeMsState,
            lastScrollSampleOffsetYState = lastScrollSampleOffsetYState,
        )
    }
}
