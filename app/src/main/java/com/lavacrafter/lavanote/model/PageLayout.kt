package com.lavacrafter.lavanote.model

data class PageLayout(
    val pageWidthPx: Float,
    val pageHeightPx: Float,
    val pageGapPx: Float
) {
    init {
        require(pageWidthPx > 0f)
        require(pageHeightPx > 0f)
        require(pageGapPx >= 0f)
    }

    val pageStepPx: Float
        get() = pageHeightPx + pageGapPx

    fun minScaleToFit(viewportWidthPx: Float, viewportHeightPx: Float, topInsetPx: Float = 0f): Float {
        val availableWidthPx = viewportWidthPx.coerceAtLeast(1f)
        val availableHeightPx = (viewportHeightPx - topInsetPx).coerceAtLeast(1f)
        return minOf(availableWidthPx / pageWidthPx, availableHeightPx / pageHeightPx)
    }

    fun documentHeightForPageCount(pageCount: Int): Float {
        if (pageCount <= 0) {
            return 0f
        }
        return pageHeightPx * pageCount + pageGapPx * (pageCount - 1).coerceAtLeast(0)
    }

    fun pageCountForDocumentHeight(documentHeightPx: Float): Int {
        if (documentHeightPx <= 0f) {
            return 0
        }
        if (documentHeightPx <= pageHeightPx) {
            return 1
        }
        val extraPages = ((documentHeightPx - pageHeightPx) / pageStepPx).toInt().coerceAtLeast(0)
        return 1 + extraPages
    }

    fun pageTop(pageIndex: Int): Float {
        return pageIndex.coerceAtLeast(0) * pageStepPx
    }

    fun pageBottom(pageIndex: Int): Float {
        return pageTop(pageIndex) + pageHeightPx
    }

    fun pageSpecs(documentHeightPx: Float): List<PageSpec> {
        val count = pageCountForDocumentHeight(documentHeightPx)
        return List(count) { index ->
            PageSpec(
                index = index,
                topPx = pageTop(index),
                bottomPx = minOf(pageBottom(index), documentHeightPx)
            )
        }
    }

    fun pageSpecForCanvasY(canvasY: Float, documentHeightPx: Float): PageSpec? {
        if (documentHeightPx <= 0f || canvasY < 0f || canvasY > documentHeightPx) {
            return null
        }
        val pageCount = pageCountForDocumentHeight(documentHeightPx)
        if (pageCount <= 0) {
            return null
        }
        val pageIndex = (canvasY / pageStepPx).toInt().coerceIn(0, pageCount - 1)
        val topPx = pageTop(pageIndex)
        val bottomPx = minOf(pageBottom(pageIndex), documentHeightPx)
        return if (canvasY in topPx..bottomPx) {
            PageSpec(index = pageIndex, topPx = topPx, bottomPx = bottomPx)
        } else {
            null
        }
    }

    fun pageSpecForCanvasPoint(canvasX: Float, canvasY: Float, documentHeightPx: Float): PageSpec? {
        val pageSpec = pageSpecForCanvasY(canvasY, documentHeightPx) ?: return null
        return if (canvasX in 0f..pageWidthPx) pageSpec else null
    }

    fun pageIndexForCanvasPoint(canvasX: Float, canvasY: Float, documentHeightPx: Float): Int? {
        return pageSpecForCanvasPoint(canvasX, canvasY, documentHeightPx)?.index
    }

    fun pageIndexForCanvasY(canvasY: Float, pageCount: Int = pageCountForDocumentHeight(pageHeightPx)): Int {
        val rawIndex = (canvasY / pageStepPx).toInt().coerceAtLeast(0)
        return if (pageCount > 0) rawIndex.coerceIn(0, pageCount - 1) else 0
    }

    fun pageIndexForViewport(
        offsetY: Float,
        scale: Float,
        viewportHeightPx: Float,
        topInsetPx: Float,
        pageCount: Int
    ): Int {
        if (pageCount <= 0) {
            return 0
        }
        val currentScale = scale.coerceAtLeast(0.001f)
        val visibleCenterCanvasY = ((topInsetPx + (viewportHeightPx - topInsetPx) * 0.5f) - offsetY) / currentScale
        return pageIndexForCanvasY(visibleCenterCanvasY, pageCount)
    }

    fun appendPage(documentHeightPx: Float): Float {
        return documentHeightPx.coerceAtLeast(pageHeightPx) + pageStepPx
    }
}

data class PageSpec(
    val index: Int,
    val topPx: Float,
    val bottomPx: Float
)