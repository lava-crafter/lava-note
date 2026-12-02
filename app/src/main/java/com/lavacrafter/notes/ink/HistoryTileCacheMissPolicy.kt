// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import android.graphics.RectF

internal fun InkHistoryRenderState.shouldUseCachedHistoryTilesOnly(): Boolean {
    if (cacheOnlyComposition || deferCacheMisses || shouldSuppressNewHistoryTileRenders()) {
        return true
    }
    if (!allowInteractiveTileMissRenders) {
        return viewportInteraction != HistoryViewportInteraction.Settled || isInteracting || isFastScrolling
    }
    return false
}

internal fun InkHistoryRenderState.shouldSuppressNewHistoryTileRenders(): Boolean {
    return viewportInteraction == HistoryViewportInteraction.Zoom ||
        pdfZoomingOutActive ||
        viewportScaleUnsettled
}

internal fun InkHistoryRenderState.maySkipCacheMissHistoryTiles(): Boolean {
    return viewportRect != null && resolveHistoryDocumentBounds() != null && shouldUseCachedHistoryTilesOnly()
}

internal fun InkHistoryRenderState.resolveVisibleHistoryContentRects(): List<RectF> {
    val viewportRect = viewportRect ?: return emptyList()
    val pageLayout = pageLayout
    if (pageLayout != null) {
        return pageLayout.visiblePageSpecs(viewportRect).mapNotNull { pageSpec ->
            RectF(pageLayout.pageRect(pageSpec)).takeIf { it.intersect(viewportRect) }
        }
    }

    val documentBounds = resolveHistoryDocumentBounds() ?: return emptyList()
    return listOfNotNull(RectF(viewportRect).takeIf { it.intersect(documentBounds) })
}

internal fun InkHistoryRenderState.resolveHistoryDocumentBounds(): RectF? {
    val pageLayout = pageLayout
    if (pageLayout != null) {
        return RectF(0f, 0f, pageLayout.documentWidthPx, pageLayout.documentHeightPx)
    }

    val dimensions = canvasDimensions ?: canvasConfig.dimensions ?: return null
    return RectF(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat())
}
