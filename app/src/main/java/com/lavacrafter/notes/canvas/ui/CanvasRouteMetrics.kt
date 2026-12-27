// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import android.graphics.RectF
import com.lavacrafter.notes.canvas.viewport.MAX_CANVAS_SCALE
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
            val viewportRect = viewportRect(
                viewportWidth = viewportWidth,
                viewportHeight = viewportHeight,
                screenOriginDocumentX = screenOriginDocumentX,
                screenOriginDocumentY = screenOriginDocumentY,
                viewportScale = viewportScale,
            )
            return CanvasRouteMetrics(
                viewportWidth = viewportWidth,
                viewportHeight = viewportHeight,
                topAnchorY = topAnchorY,
                minCanvasScale = minCanvasScale(pageLayout, viewportWidth, viewportHeight, topAnchorY),
                pageCount = pageLayout?.pageCount ?: 0,
                currentPageIndex = currentPageIndex(pageLayout, viewportRect),
                currentScale = currentCanvasScale,
                viewportRect = viewportRect,
            )
        }

        // The parts below are also read one by one by the route content: the ones that do not
        // depend on the viewport position are computed while composing, the others as derived states.

        /**
         * The scale that fits the pages on screen, never above [MAX_CANVAS_SCALE]: very small pages, such as
         * those of some scanned PDFs, would need more than that and stay smaller than the screen.
         */
        fun minCanvasScale(
            pageLayout: PageLayout?,
            viewportWidth: Float,
            viewportHeight: Float,
            topAnchorY: Float,
        ): Float = pageLayout
            ?.minScaleToFit(viewportWidth, viewportHeight, topAnchorY)
            ?.coerceIn(0.1f, MAX_CANVAS_SCALE)
            ?: 1f

        /**
         * The part of the document on screen. Empty while the viewport has no scale yet (it is negative until
         * the canvas has been measured): taking that for a tiny scale would make every page visible.
         */
        fun viewportRect(
            viewportWidth: Float,
            viewportHeight: Float,
            screenOriginDocumentX: Double,
            screenOriginDocumentY: Double,
            viewportScale: Float,
        ): RectF {
            if (viewportScale <= 0f) return RectF()
            val safeScale = viewportScale.coerceAtLeast(0.001f)
            val visibleWidth = viewportWidth / safeScale
            val visibleHeight = viewportHeight / safeScale
            return RectF(
                screenOriginDocumentX.toFloat(),
                screenOriginDocumentY.toFloat(),
                (screenOriginDocumentX + visibleWidth.toDouble()).toFloat(),
                (screenOriginDocumentY + visibleHeight.toDouble()).toFloat(),
            )
        }

        fun currentPageIndex(pageLayout: PageLayout?, viewportRect: RectF): Int =
            pageLayout?.nearestPageSpecForCanvasY(viewportRect.centerY())?.index ?: 0
    }
}
