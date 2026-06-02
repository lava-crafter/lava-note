package com.lavacrafter.notes.model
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
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageContentType

data class PageLayout(
    val pageSpecs: List<PageSpec>,
    val pageGapPx: Float
) {
    /**
     * PageLayout defines the physical layout of a multi-page document.
     * It handles the vertical stacking of pages, calculating exactly where each page starts
     * and ends in "document coordinates", which are later mapped to "screen coordinates"
     * via the CanvasViewportTransform.
     */
    init {
        require(pageGapPx >= 0f)
        require(pageSpecs.all { it.widthPx > 0f && it.heightPx > 0f })
    }

    val pageCount: Int
        get() = pageSpecs.size

    private val widestPagePx: Float = pageSpecs.maxOfOrNull { it.widthPx } ?: 0f
    private val tallestPagePx: Float = pageSpecs.maxOfOrNull { it.heightPx } ?: 0f

    val documentWidthPx: Float = widestPagePx

    val documentHeightPx: Float = pageSpecs.lastOrNull()?.bottomPx ?: 0f

    val hasPdfContent: Boolean = pageSpecs.any { it.content.type == PageContentType.PDF }

    val renderSignature: Int = buildRenderSignature()

    fun orderedPageSpecs(): List<PageSpec> = pageSpecs

    fun pageSpec(pageIndex: Int): PageSpec? = pageSpecs.getOrNull(pageIndex)

    fun pageLeft(pageSpec: PageSpec): Float = ((documentWidthPx - pageSpec.widthPx) * 0.5f).coerceAtLeast(0f)

    fun pageRight(pageSpec: PageSpec): Float = pageLeft(pageSpec) + pageSpec.widthPx

    fun pageRect(pageSpec: PageSpec): RectF {
        val left = pageLeft(pageSpec)
        return RectF(left, pageSpec.topPx, left + pageSpec.widthPx, pageSpec.bottomPx)
    }

    fun pageRect(pageIndex: Int): RectF? = pageSpec(pageIndex)?.let(::pageRect)

    fun pageTop(pageIndex: Int): Float = pageSpec(pageIndex)?.topPx ?: insertionTop(pageIndex)

    fun pageBottom(pageIndex: Int): Float = pageSpec(pageIndex)?.bottomPx ?: insertionTop(pageIndex)

    fun insertionTop(pageIndex: Int): Float {
        if (pageSpecs.isEmpty()) {
            return 0f
        }
        if (pageIndex <= 0) {
            return 0f
        }
        if (pageIndex >= pageSpecs.size) {
            return pageSpecs.last().bottomPx + pageGapPx
        }
        return pageSpecs[pageIndex].topPx
    }

    fun minScaleToFit(viewportWidthPx: Float, viewportHeightPx: Float, topInsetPx: Float = 0f): Float {
        val widestPage = widestPagePx.coerceAtLeast(1f)
        val tallestPage = tallestPagePx.coerceAtLeast(1f)
        val availableWidthPx = viewportWidthPx.coerceAtLeast(1f)
        val availableHeightPx = (viewportHeightPx - topInsetPx).coerceAtLeast(1f)
        return minOf(availableWidthPx / widestPage, availableHeightPx / tallestPage)
    }

    fun visiblePageSpecs(viewportRect: RectF, verticalOverscanPx: Float = 0f): List<PageSpec> {
        if (viewportRect.width() <= 0f || viewportRect.height() <= 0f || pageSpecs.isEmpty()) {
            return emptyList()
        }
        val verticalCandidates = pageSpecsOverlappingVerticalRange(
            topPx = viewportRect.top - verticalOverscanPx,
            bottomPx = viewportRect.bottom + verticalOverscanPx,
        )
        if (verticalCandidates.isEmpty()) {
            return emptyList()
        }
        return verticalCandidates.filter { pageSpec ->
            val left = pageLeft(pageSpec)
            val right = left + pageSpec.widthPx
            left < viewportRect.right && right > viewportRect.left
        }
    }

    fun pageSpecsOverlappingVerticalRange(topPx: Float, bottomPx: Float): List<PageSpec> {
        if (pageSpecs.isEmpty() || bottomPx <= topPx) {
            return emptyList()
        }
        val firstIndex = firstPageIndexWithBottomGreaterThan(topPx)
        if (firstIndex !in pageSpecs.indices) {
            return emptyList()
        }
        val result = ArrayList<PageSpec>()
        for (index in firstIndex until pageSpecs.size) {
            val pageSpec = pageSpecs[index]
            if (pageSpec.topPx >= bottomPx) {
                break
            }
            result += pageSpec
        }
        return result
    }

    fun pageSpecForCanvasY(canvasY: Float): PageSpec? {
        if (canvasY < 0f || pageSpecs.isEmpty()) {
            return null
        }
        var low = 0
        var high = pageSpecs.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val spec = pageSpecs[mid]
            when {
                canvasY < spec.topPx -> high = mid - 1
                canvasY > spec.bottomPx -> low = mid + 1
                else -> return spec
            }
        }
        return null
    }

    fun nearestPageSpecForCanvasY(canvasY: Float): PageSpec? {
        pageSpecForCanvasY(canvasY)?.let { return it }
        if (pageSpecs.isEmpty()) {
            return null
        }
        val insertionIndex = firstPageIndexWithBottomGreaterThan(canvasY)
        val previous = pageSpecs.getOrNull(insertionIndex - 1)
        val next = pageSpecs.getOrNull(insertionIndex)
        return when {
            previous == null -> next ?: pageSpecs.first()
            next == null -> previous
            verticalDistanceToPage(canvasY, previous) <= verticalDistanceToPage(canvasY, next) -> previous
            else -> next
        }
    }

    fun pageSpecForCanvasPoint(canvasX: Float, canvasY: Float): PageSpec? {
        val pageSpec = pageSpecForCanvasY(canvasY) ?: return null
        val left = pageLeft(pageSpec)
        val right = left + pageSpec.widthPx
        return if (canvasX in left..right) pageSpec else null
    }

    fun pageIndexForCanvasPoint(canvasX: Float, canvasY: Float): Int? {
        return pageSpecForCanvasPoint(canvasX, canvasY)?.index
    }

    fun pageIndexForViewport(
        offsetY: Float,
        scale: Float,
        viewportHeightPx: Float,
        topInsetPx: Float
    ): Int {
        if (pageSpecs.isEmpty()) {
            return 0
        }
        val currentScale = scale.coerceAtLeast(0.001f)
        val visibleCenterCanvasY = ((topInsetPx + (viewportHeightPx - topInsetPx) * 0.5f) - offsetY) / currentScale
        return nearestPageSpecForCanvasY(visibleCenterCanvasY)?.index ?: pageSpecs.last().index
    }

    private fun firstPageIndexWithBottomGreaterThan(canvasY: Float): Int {
        var low = 0
        var high = pageSpecs.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (pageSpecs[mid].bottomPx > canvasY) {
                high = mid
            } else {
                low = mid + 1
            }
        }
        return low
    }

    private fun verticalDistanceToPage(canvasY: Float, pageSpec: PageSpec): Float {
        return when {
            canvasY < pageSpec.topPx -> pageSpec.topPx - canvasY
            canvasY > pageSpec.bottomPx -> canvasY - pageSpec.bottomPx
            else -> 0f
        }
    }

    private fun buildRenderSignature(): Int {
        var result = pageGapPx.toBits()
        result = 31 * result + pageSpecs.size
        pageSpecs.forEach { spec ->
            result = 31 * result + spec.index
            result = 31 * result + spec.topPx.toBits()
            result = 31 * result + spec.bottomPx.toBits()
            result = 31 * result + spec.widthPx.toBits()
            result = 31 * result + spec.heightPx.toBits()
            result = 31 * result + spec.content.type.hashCode()
            result = 31 * result + (spec.content.sourcePath?.hashCode() ?: 0)
            result = 31 * result + spec.content.sourcePageIndex
            result = 31 * result + spec.content.sourcePageWidth.toBits()
            result = 31 * result + spec.content.sourcePageHeight.toBits()
            result = 31 * result + spec.content.pageWidthPx.toBits()
            result = 31 * result + spec.content.pageHeightPx.toBits()
        }
        return result
    }

    companion object {
        fun build(
            pageContents: List<PageContentData>,
            defaultPageWidthPx: Float,
            defaultPageHeightPx: Float,
            pageGapPx: Float,
            minimumPageCount: Int = 1,
            legacyDocumentHeightPx: Float? = null,
            legacyPageHeightPx: Float? = null
        ): PageLayout {
            require(defaultPageWidthPx > 0f)
            require(defaultPageHeightPx > 0f)

            val normalizedPageContents = canonicalPageContents(
                pageContents = pageContents,
                minimumPageCount = minimumPageCount,
                legacyDocumentHeightPx = legacyDocumentHeightPx,
                legacyPageHeightPx = legacyPageHeightPx ?: defaultPageHeightPx
            )

            val specs = ArrayList<PageSpec>(normalizedPageContents.size)
            var runningTop = 0f
            normalizedPageContents.forEachIndexed { index, content ->
                val widthPx = when {
                    content.pageWidthPx > 0f -> content.pageWidthPx
                    content.type == PageContentType.PDF && content.sourcePageWidth > 0f -> content.sourcePageWidth
                    else -> defaultPageWidthPx
                }
                val heightPx = when {
                    content.pageHeightPx > 0f -> content.pageHeightPx
                    content.type == PageContentType.PDF && content.sourcePageHeight > 0f -> content.sourcePageHeight
                    else -> defaultPageHeightPx
                }
                val bottomPx = runningTop + heightPx
                specs += PageSpec(
                    index = index,
                    topPx = runningTop,
                    bottomPx = bottomPx,
                    widthPx = widthPx,
                    heightPx = heightPx,
                    content = content.copy(pageIndex = index)
                )
                runningTop = bottomPx + pageGapPx
            }

            return PageLayout(pageSpecs = specs, pageGapPx = pageGapPx)
        }

        fun canonicalPageContents(
            pageContents: List<PageContentData>,
            minimumPageCount: Int = 1,
            legacyDocumentHeightPx: Float? = null,
            legacyPageHeightPx: Float? = null
        ): List<PageContentData> {
            val sanitized = pageContents
                .sortedBy { it.pageIndex.coerceAtLeast(0) }
                .map { entry ->
                    if (entry.type == PageContentType.PDF) {
                        entry.copy(pageIndex = entry.pageIndex.coerceAtLeast(0))
                    } else {
                        entry.copy(
                            pageIndex = entry.pageIndex.coerceAtLeast(0),
                            type = PageContentType.STANDARD,
                            sourcePath = null,
                            sourcePageIndex = 0,
                            sourcePageWidth = 0f,
                            sourcePageHeight = 0f,
                        )
                    }
                }

            val inferredLegacyPageCount = if (
                sanitized.isEmpty() &&
                legacyDocumentHeightPx != null &&
                legacyPageHeightPx != null &&
                legacyPageHeightPx > 0f
            ) {
                val normalizedDocumentHeight = legacyDocumentHeightPx.coerceAtLeast(legacyPageHeightPx)
                kotlin.math.ceil(normalizedDocumentHeight / legacyPageHeightPx).toInt().coerceAtLeast(1)
            } else {
                0
            }

            val targetPageCount = maxOf(
                minimumPageCount.coerceAtLeast(0),
                inferredLegacyPageCount,
                (sanitized.maxOfOrNull { it.pageIndex } ?: -1) + 1
            )

            if (targetPageCount <= 0) {
                return emptyList()
            }

            val byIndex = sanitized.associateBy { it.pageIndex }
            return List(targetPageCount) { pageIndex ->
                byIndex[pageIndex] ?: PageContentData(
                    pageIndex = pageIndex,
                    type = PageContentType.STANDARD
                )
            }
        }
    }
}

data class PageSpec(
    val index: Int,
    val topPx: Float,
    val bottomPx: Float,
    val widthPx: Float,
    val heightPx: Float,
    val content: PageContentData
)
