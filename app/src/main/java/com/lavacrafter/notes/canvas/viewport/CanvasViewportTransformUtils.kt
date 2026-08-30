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

import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.model.CanvasViewportTransform
import kotlin.math.ceil
import kotlin.math.floor

internal fun viewportCenterDocumentPoint(
    offsetX: Float,
    offsetY: Float,
    scale: Float,
    viewportWidth: Float,
    viewportHeight: Float,
    topAnchorY: Float
): Offset {
    val safeScale = scale.coerceAtLeast(0.001f)
    val visibleHeightPx = (viewportHeight - topAnchorY).coerceAtLeast(1f)
    val centerScreenX = viewportWidth / 2f
    val centerScreenY = topAnchorY + visibleHeightPx / 2f
    return Offset(
        (centerScreenX - offsetX) / safeScale,
        (centerScreenY - offsetY) / safeScale
    )
}

internal fun RectF.toScreenClipBounds(viewportTransform: CanvasViewportTransform): Rect {
    val topLeft = viewportTransform.documentToScreen(Offset(left, top))
    val topRight = viewportTransform.documentToScreen(Offset(right, top))
    val bottomLeft = viewportTransform.documentToScreen(Offset(left, bottom))
    val bottomRight = viewportTransform.documentToScreen(Offset(right, bottom))
    val minX = minOf(topLeft.x, topRight.x, bottomLeft.x, bottomRight.x)
    val minY = minOf(topLeft.y, topRight.y, bottomLeft.y, bottomRight.y)
    val maxX = maxOf(topLeft.x, topRight.x, bottomLeft.x, bottomRight.x)
    val maxY = maxOf(topLeft.y, topRight.y, bottomLeft.y, bottomRight.y)
    return Rect(
        floor(minX).toInt(),
        floor(minY).toInt(),
        ceil(maxX).toInt(),
        ceil(maxY).toInt()
    )
}

internal fun androidx.compose.ui.geometry.Rect.toInProgressStrokeMaskBounds(): Rect {
    return Rect(
        floor(left).toInt(),
        floor(top).toInt(),
        ceil(right).toInt(),
        ceil(bottom).toInt(),
    )
}

/** Returns only occlusion pixels that are inside the visible page clip. */
internal fun Rect?.clipInProgressStrokeMaskOcclusions(
    occlusionBounds: List<Rect>,
): List<Rect> {
    val visibleBounds = this ?: return emptyList()
    return occlusionBounds.mapNotNull { bounds ->
        Rect(bounds).takeIf { clipped ->
            clipped.intersect(visibleBounds) && !clipped.isEmpty
        }
    }
}

/** Splits the exact union into non-overlapping rectangles safe for an EVEN_ODD path. */
internal fun unionInProgressStrokeMaskOcclusions(occlusionBounds: List<Rect>): List<Rect> {
    val bounds = occlusionBounds.filterNot(Rect::isEmpty)
    if (bounds.isEmpty()) return emptyList()
    val xEdges = bounds.flatMap { listOf(it.left, it.right) }.distinct().sorted()
    val union = mutableListOf<Rect>()
    xEdges.zipWithNext().forEach { (left, right) ->
        if (left >= right) return@forEach
        val spans = bounds
            .filter { it.left <= left && it.right >= right }
            .map { it.top to it.bottom }
            .sortedBy { it.first }
        var activeTop: Int? = null
        var activeBottom = 0

        fun addSpan(top: Int, bottom: Int) {
            val previous = union.lastOrNull {
                it.right == left && it.top == top && it.bottom == bottom
            }
            if (previous != null) {
                previous.right = right
            } else {
                union += Rect(left, top, right, bottom)
            }
        }

        spans.forEach { (top, bottom) ->
            if (activeTop == null) {
                activeTop = top
                activeBottom = bottom
            } else if (top <= activeBottom) {
                activeBottom = maxOf(activeBottom, bottom)
            } else {
                addSpan(requireNotNull(activeTop), activeBottom)
                activeTop = top
                activeBottom = bottom
            }
        }
        activeTop?.let { addSpan(it, activeBottom) }
    }
    return union
}

internal fun Rect?.toInProgressStrokeMaskPath(
    viewWidth: Int,
    viewHeight: Int,
    occlusionBounds: List<Rect> = emptyList(),
): Path? {
    val visibleBounds = this ?: return null
    if (viewWidth <= 0 || viewHeight <= 0) {
        return null
    }
    val clippedOcclusionBounds = visibleBounds
        .clipInProgressStrokeMaskOcclusions(occlusionBounds)
        .let(::unionInProgressStrokeMaskOcclusions)

    return Path().apply {
        fillType = Path.FillType.EVEN_ODD
        addRect(
            0f,
            0f,
            viewWidth.toFloat(),
            viewHeight.toFloat(),
            Path.Direction.CW
        )
        addRect(
            visibleBounds.left.toFloat(),
            visibleBounds.top.toFloat(),
            visibleBounds.right.toFloat(),
            visibleBounds.bottom.toFloat(),
            Path.Direction.CW,
        )
        // The rectangles are disjoint, so EVEN_ODD adds their complete union to the mask.
        clippedOcclusionBounds.forEach { bounds ->
            addRect(
                bounds.left.toFloat(),
                bounds.top.toFloat(),
                bounds.right.toFloat(),
                bounds.bottom.toFloat(),
                Path.Direction.CW,
            )
        }
    }
}
