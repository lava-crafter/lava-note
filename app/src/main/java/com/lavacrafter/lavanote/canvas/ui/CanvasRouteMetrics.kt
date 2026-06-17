package com.lavacrafter.notes.canvas.ui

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

import android.graphics.RectF
import com.lavacrafter.notes.model.PageLayout

internal data class CanvasRouteMetrics(
    val viewportWidth: Float,
    val viewportHeight: Float,
    val topAnchorY: Float,
    val minCanvasScale: Float,
    val pageCount: Int,
    val currentPageIndex: Int,
    val currentScale: Float,
    val viewportRect: RectF,
) {
    companion object {
        fun from(
            viewportWidth: Float,
            viewportHeight: Float,
            pageLayout: PageLayout?,
            screenOriginDocumentX: Double,
            screenOriginDocumentY: Double,
            viewportScale: Float,
            currentCanvasScale: Float,
            topAnchorY: Float,
        ): CanvasRouteMetrics {
            val minCanvasScale = pageLayout
                ?.minScaleToFit(viewportWidth, viewportHeight, topAnchorY)
                ?.coerceAtLeast(0.1f)
                ?: 1f
            val pageCount = pageLayout?.pageCount ?: 0
            val safeScale = viewportScale.coerceAtLeast(0.001f)
            val visibleWidth = viewportWidth / safeScale
            val visibleHeight = viewportHeight / safeScale
            val viewportRect = RectF(
                screenOriginDocumentX.toFloat(),
                screenOriginDocumentY.toFloat(),
                (screenOriginDocumentX + visibleWidth.toDouble()).toFloat(),
                (screenOriginDocumentY + visibleHeight.toDouble()).toFloat(),
            )
            val currentPageIndex = pageLayout?.nearestPageSpecForCanvasY(viewportRect.centerY())?.index ?: 0
            return CanvasRouteMetrics(
                viewportWidth = viewportWidth,
                viewportHeight = viewportHeight,
                topAnchorY = topAnchorY,
                minCanvasScale = minCanvasScale,
                pageCount = pageCount,
                currentPageIndex = currentPageIndex,
                currentScale = currentCanvasScale,
                viewportRect = viewportRect,
            )
        }
    }
}
