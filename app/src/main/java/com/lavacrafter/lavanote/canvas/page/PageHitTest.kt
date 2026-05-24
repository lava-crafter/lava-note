package com.lavacrafter.notes.canvas.page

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

import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec

internal const val INFINITE_SURFACE_HALF_SPAN_PX = 1_000_000f

internal fun infinitePageSpec(): PageSpec {
    val span = INFINITE_SURFACE_HALF_SPAN_PX
    return PageSpec(
        index = 0,
        topPx = -span,
        bottomPx = span,
        widthPx = span * 2f,
        heightPx = span * 2f,
        content = PageContentData(pageIndex = 0)
    )
}

internal fun infiniteInputBounds() = android.graphics.RectF(
    -INFINITE_SURFACE_HALF_SPAN_PX,
    -INFINITE_SURFACE_HALF_SPAN_PX,
    INFINITE_SURFACE_HALF_SPAN_PX,
    INFINITE_SURFACE_HALF_SPAN_PX,
)

internal fun resolvePageSpecForPoint(
    pageLayout: PageLayout?,
    documentPoint: Offset,
    canvasConfig: CanvasConfig? = null,
    fallbackPageWidthPx: Float? = null,
    fallbackPageHeightPx: Float? = null
): PageSpec? {
    if (canvasConfig?.isInfinite == true) {
        return infinitePageSpec()
    }

    val layout = pageLayout
    if (layout != null) {
        return layout.pageSpecForCanvasPoint(documentPoint.x, documentPoint.y)
    }

    val pageWidthPx = fallbackPageWidthPx ?: return null
    val pageHeightPx = fallbackPageHeightPx ?: return null
    return if (documentPoint.x in 0f..pageWidthPx && documentPoint.y in 0f..pageHeightPx) {
        PageSpec(
            index = 0,
            topPx = 0f,
            bottomPx = pageHeightPx,
            widthPx = pageWidthPx,
            heightPx = pageHeightPx,
            content = PageContentData(pageIndex = 0)
        )
    } else {
        null
    }
}

internal fun resolveStrokePageIndex(
    pageLayout: PageLayout?,
    stroke: Stroke,
    fallbackPageIndex: Int
): Int {
    val layout = pageLayout ?: return fallbackPageIndex
    val strokeBounds = stroke.bounds
    if (strokeBounds != null) {
        var bestPageIndex = fallbackPageIndex
        var bestOverlap = 0f
        layout.orderedPageSpecs().forEach { pageSpec ->
            val overlapTop = maxOf(strokeBounds.top, pageSpec.topPx)
            val overlapBottom = minOf(strokeBounds.bottom, pageSpec.bottomPx)
            val overlap = (overlapBottom - overlapTop).coerceAtLeast(0f)
            if (overlap > bestOverlap) {
                bestOverlap = overlap
                bestPageIndex = pageSpec.index
            }
        }
        if (bestOverlap > 0f) {
            return bestPageIndex
        }
    }
    val pageCenterY = stroke.bounds?.centerY() ?: run {
        val points = stroke.points
        if (points.isEmpty()) {
            return fallbackPageIndex
        }
        val minY = points.minOf { it.y }
        val maxY = points.maxOf { it.y }
        (minY + maxY) * 0.5f
    }
    return layout.pageSpecForCanvasY(pageCenterY)?.index ?: fallbackPageIndex
}
