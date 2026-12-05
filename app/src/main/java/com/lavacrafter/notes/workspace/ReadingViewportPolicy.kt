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
    /** Horizontal pan, in screen px, that the page could not take because it reached a side edge. */
    val unconsumedPanX: Float,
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
        // Without a scale change the centroid terms cancel; leaving them out keeps a plain pan exact,
        // so a page that takes the whole pan reports exactly 0 unconsumed.
        val scaled = newScale != oldScale
        val zoomShiftX = if (scaled) centroidX / oldScale - centroidX / newScale else 0f
        val zoomShiftY = if (scaled) centroidY / oldScale - centroidY / newScale else 0f
        val proposedX = currentOriginX + zoomShiftX - panX / newScale
        val proposedY = currentOriginY + zoomShiftY - panY / newScale
        val minX = if (bounds.width <= visibleWidth) {
            bounds.left - (visibleWidth - bounds.width) * 0.5
        } else bounds.left
        val maxX = if (bounds.width <= visibleWidth) minX else bounds.right - visibleWidth
        val minY = if (bounds.height <= visibleHeight) {
            bounds.top - (visibleHeight - bounds.height) * 0.5
        } else bounds.top
        val maxY = if (bounds.height <= visibleHeight) minY else bounds.bottom - visibleHeight
        val clampedX = proposedX.coerceIn(minX, maxX)
        return ReadingViewportTransformResult(
            viewport = ReadingPageViewportState(
                pageId = pageId,
                scale = newScale,
                originX = clampedX,
                originY = proposedY.coerceIn(minY, maxY),
                fitMode = newScale <= fit.scale * 1.001f,
            ),
            minOriginX = minX,
            maxOriginX = maxX,
            unconsumedPanX = if (zoomFactor == 1f) unconsumedPan(panX, (clampedX - proposedX) * newScale) else 0f,
        )
    }

    /**
     * The part of [panX] the clamp cut off. It is 0 when the page took the whole pan, and never
     * points against or exceeds the pan, even when the page started outside its range.
     */
    private fun unconsumedPan(panX: Float, clampedAwayPx: Double): Float = when {
        panX > 0f -> clampedAwayPx.coerceIn(0.0, panX.toDouble()).toFloat()
        panX < 0f -> clampedAwayPx.coerceIn(panX.toDouble(), 0.0).toFloat()
        else -> 0f
    }

    /**
     * The swipe offset shown while a page is dragged sideways. Past the first or last page the
     * offset is damped, so the page follows the finger reluctantly and springs back.
     */
    fun swipeOffset(rawOffsetPx: Float, hasPrevious: Boolean, hasNext: Boolean): Float {
        val blocked = (rawOffsetPx > 0f && !hasPrevious) || (rawOffsetPx < 0f && !hasNext)
        return if (blocked) rawOffsetPx * EDGE_RESISTANCE else rawOffsetPx
    }

    /**
     * The page step a released swipe asks for: +1 for the next page (dragged left), -1 for the
     * previous one (dragged right), 0 to spring back. A swipe turns the page when it was dragged
     * past [distanceFraction] of the viewport width, or flung fast enough in the dragged direction.
     */
    fun swipePageDelta(
        offsetPx: Float,
        velocityPxPerSecond: Float,
        viewportWidthPx: Float,
        minFlingVelocityPxPerSecond: Float,
        hasPrevious: Boolean,
        hasNext: Boolean,
        distanceFraction: Float = SWIPE_DISTANCE_FRACTION,
    ): Int {
        if (viewportWidthPx <= 0f || offsetPx == 0f) return 0
        val direction = if (offsetPx < 0f) 1 else -1
        val flungSameWay = abs(velocityPxPerSecond) >= minFlingVelocityPxPerSecond &&
            (velocityPxPerSecond < 0f) == (offsetPx < 0f)
        val flungBack = abs(velocityPxPerSecond) >= minFlingVelocityPxPerSecond && !flungSameWay
        val farEnough = abs(offsetPx) >= viewportWidthPx * distanceFraction
        if (flungBack || !(flungSameWay || farEnough)) return 0
        return when {
            direction > 0 && !hasNext -> 0
            direction < 0 && !hasPrevious -> 0
            else -> direction
        }
    }

    /** Which third of the reading surface a tap landed in: -1 left, 0 centre, 1 right. */
    fun tapZone(x: Float, width: Float): Int = when {
        width <= 0f -> 0
        x < width / 3f -> -1
        x > width * 2f / 3f -> 1
        else -> 0
    }

    private const val SWIPE_DISTANCE_FRACTION = 0.25f
    private const val EDGE_RESISTANCE = 0.3f
}
