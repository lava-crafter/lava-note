// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.geometry

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec

internal class PageGeometryResolver(
    private val pageLayoutProvider: () -> PageLayout?,
    private val currentDocumentHeightPxProvider: () -> Float?,
    private val canvasConfigProvider: () -> CanvasConfig,
    private val currentScaleProvider: () -> Float,
    private val currentBrushProvider: () -> Brush,
) {
    fun resolvePageSpecForDocumentPoint(point: Offset): PageSpec? {
        val pageLayout = pageLayoutProvider()
        if (pageLayout != null) {
            return pageLayout.pageSpecForCanvasPoint(point.x, point.y)
        }

        val fallbackWidth = canvasConfigProvider().dimensions?.width?.toFloat() ?: return null
        val fallbackHeight = currentDocumentHeightPxProvider()
            ?: canvasConfigProvider().dimensions?.height?.toFloat()
            ?: return null

        return if (point.x in 0f..fallbackWidth && point.y in 0f..fallbackHeight) {
            PageSpec(
                index = 0,
                topPx = 0f,
                bottomPx = fallbackHeight,
                widthPx = fallbackWidth,
                heightPx = fallbackHeight,
                content = PageContentData(pageIndex = 0),
            )
        } else {
            null
        }
    }

    fun resolvePageGeometry(pageSpec: PageSpec): PageGeometry {
        val visualPageRect = pageLayoutProvider()?.pageRect(pageSpec)
            ?: RectF(0f, pageSpec.topPx, pageSpec.widthPx, pageSpec.bottomPx)
        return PageGeometry(
            pageIndex = pageSpec.index,
            visualPageRect = RectF(visualPageRect),
            inputAcceptRect = resolveInputAcceptRect(visualPageRect),
            pageId = pageSpec.pageId,
        )
    }

    fun resolvePageGeometryForDocumentPoint(point: Offset): PageGeometry? {
        return resolvePageSpecForDocumentPoint(point)?.let(::resolvePageGeometry)
    }

    fun resolveInputAcceptRect(visualPageRect: RectF): RectF {
        val margin = maxOf(
            currentBrushProvider().size * 2f,
            24f / currentScaleProvider().coerceAtLeast(0.001f),
        )
        return RectF(visualPageRect).apply { inset(-margin, -margin) }
    }
}
