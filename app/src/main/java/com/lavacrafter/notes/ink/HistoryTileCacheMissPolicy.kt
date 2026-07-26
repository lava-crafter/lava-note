package com.lavacrafter.notes.ink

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
