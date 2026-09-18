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
import com.lavacrafter.notes.canvas.ui.FastScrollVisibilityInput
import com.lavacrafter.notes.canvas.ui.FastScrollVisibilityPolicy
import com.lavacrafter.notes.canvas.ui.FastScrollVisibilityState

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
    private var lastScrollSampleUptimeMs = 0L
    private var lastFastActivityUptimeMs = 0L
    private var visibilityState = FastScrollVisibilityState.Hidden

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

    fun updateScrollState(
        offsetY: Float,
        isTransforming: Boolean,
        flingActive: Boolean,
        canScroll: Boolean,
        nowUptimeMs: Long,
        minimumFlingVelocityPxPerSecond: Float,
    ) {
        val elapsedMs = (nowUptimeMs - lastScrollSampleUptimeMs).coerceAtLeast(1L)
        val velocity = (offsetY - lastScrollSampleOffsetY) * 1_000f / elapsedMs
        // The viewport fling job can remain non-null while a direct touch stream is still
        // transforming the viewport. Interaction state is the authoritative signal here;
        // otherwise a fast finger drag is mislabeled passive and its thumb cannot be acquired.
        val directDragActive = isTransforming
        if (kotlin.math.abs(velocity) >= minimumFlingVelocityPxPerSecond && (directDragActive || flingActive)) {
            lastFastActivityUptimeMs = nowUptimeMs
        }
        visibilityState = FastScrollVisibilityPolicy.reduce(
            FastScrollVisibilityInput(
                state = visibilityState,
                verticalVelocityPxPerSecond = velocity,
                directDragActive = directDragActive,
                flingActive = flingActive,
                dragging = dragging,
                canScroll = canScroll,
                nowUptimeMs = nowUptimeMs,
                lastFastActivityUptimeMs = lastFastActivityUptimeMs,
                showVelocityThresholdPxPerSecond = minimumFlingVelocityPxPerSecond,
                hideVelocityThresholdPxPerSecond = minimumFlingVelocityPxPerSecond * 0.5f,
            ),
        )
        lastScrollSampleOffsetY = offsetY
        lastScrollSampleUptimeMs = nowUptimeMs
        applyPresentation()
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
        visibilityState = if (dragging) FastScrollVisibilityState.Dragging else FastScrollVisibilityState.Fading
        applyPresentation()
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

    private fun applyPresentation() {
        visible = visibilityState != FastScrollVisibilityState.Hidden
        interactive = visibilityState == FastScrollVisibilityState.VisibleInteractive ||
            visibilityState == FastScrollVisibilityState.Dragging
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
