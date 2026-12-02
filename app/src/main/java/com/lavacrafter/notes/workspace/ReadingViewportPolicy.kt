// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace

import kotlin.math.abs

data class ReadingPageBounds(
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
) {
    val width: Double get() = (right - left).coerceAtLeast(0.0)
    val height: Double get() = (bottom - top).coerceAtLeast(0.0)
}

data class ReadingViewportTransformResult(
    val viewport: ReadingPageViewportState,
    val minOriginX: Double,
    val maxOriginX: Double,
)

data class ReadingEdgeDragResult(
    val accumulatedPx: Float,
    val pageDelta: Int,
)

object ReadingViewportPolicy {
    fun fit(
        pageId: Long,
        bounds: ReadingPageBounds,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
    ): ReadingPageViewportState {
        val scale = minOf(
            viewportWidthPx / bounds.width.coerceAtLeast(0.001).toFloat(),
            viewportHeightPx / bounds.height.coerceAtLeast(0.001).toFloat(),
        ).coerceAtLeast(0.001f)
        val visibleWidth = viewportWidthPx / scale
        val visibleHeight = viewportHeightPx / scale
        return ReadingPageViewportState(
            pageId = pageId,
            scale = scale,
            originX = bounds.left - (visibleWidth - bounds.width) * 0.5,
            originY = bounds.top - (visibleHeight - bounds.height) * 0.5,
            fitMode = true,
        )
    }

    fun transform(
        pageId: Long,
        bounds: ReadingPageBounds,
        currentScale: Float,
        currentOriginX: Double,
        currentOriginY: Double,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
        centroidX: Float,
        centroidY: Float,
        panX: Float,
        panY: Float,
        zoomFactor: Float,
        maxZoomMultiplier: Float = 8f,
    ): ReadingViewportTransformResult {
        val fit = fit(pageId, bounds, viewportWidthPx, viewportHeightPx)
        val oldScale = currentScale.coerceAtLeast(0.001f)
        val newScale = (oldScale * zoomFactor).coerceIn(fit.scale, fit.scale * maxZoomMultiplier)
        val visibleWidth = viewportWidthPx / newScale
        val visibleHeight = viewportHeightPx / newScale
        val proposedX = currentOriginX + centroidX / oldScale - centroidX / newScale - panX / newScale
        val proposedY = currentOriginY + centroidY / oldScale - centroidY / newScale - panY / newScale
        val minX = if (bounds.width <= visibleWidth) {
            bounds.left - (visibleWidth - bounds.width) * 0.5
        } else bounds.left
        val maxX = if (bounds.width <= visibleWidth) minX else bounds.right - visibleWidth
        val minY = if (bounds.height <= visibleHeight) {
            bounds.top - (visibleHeight - bounds.height) * 0.5
        } else bounds.top
        val maxY = if (bounds.height <= visibleHeight) minY else bounds.bottom - visibleHeight
        return ReadingViewportTransformResult(
            viewport = ReadingPageViewportState(
                pageId = pageId,
                scale = newScale,
                originX = proposedX.coerceIn(minX, maxX),
                originY = proposedY.coerceIn(minY, maxY),
                fitMode = newScale <= fit.scale * 1.001f,
            ),
            minOriginX = minX,
            maxOriginX = maxX,
        )
    }

    fun accumulateEdgeDrag(
        accumulatedPx: Float,
        currentOriginX: Double,
        minOriginX: Double,
        maxOriginX: Double,
        panX: Float,
        zoomFactor: Float,
        thresholdPx: Float,
    ): ReadingEdgeDragResult {
        val direction = when {
            currentOriginX <= minOriginX + EDGE_EPSILON && panX > 0f -> -1
            currentOriginX >= maxOriginX - EDGE_EPSILON && panX < 0f -> 1
            else -> 0
        }
        if (direction == 0 || zoomFactor != 1f) return ReadingEdgeDragResult(0f, 0)
        val nextAccumulated = accumulatedPx + abs(panX)
        return if (nextAccumulated >= thresholdPx) {
            ReadingEdgeDragResult(0f, direction)
        } else {
            ReadingEdgeDragResult(nextAccumulated, 0)
        }
    }

    private const val EDGE_EPSILON = 0.5
}
