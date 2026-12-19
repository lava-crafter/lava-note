// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.RectF
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.model.PageLayout

/**
 * A math widget's [MathWidget.bounds] were placed at page origin ([originX], [originY]) in document
 * coordinates; [boundsOnPage] are the same bounds relative to the page. A widget read from storage has
 * origin (0, 0): its bounds are page coordinates until [placedAt] puts them on a page.
 */
/**
 * The gap between the canvas's pages, in dp: the layout that math an older version saved in document
 * coordinates was drawn in, and is placed by.
 */
const val CANVAS_PAGE_GAP_DP = 18f

data class MathPagePlacement(
    val originX: Float,
    val originY: Float,
    val boundsOnPage: RectF,
)

/**
 * [MathWidget.bounds] relative to the widget's page, or null when the widget is not tied to a page.
 * Bounds left as they were placed give back [MathPagePlacement.boundsOnPage] exactly, so saving an
 * unchanged widget writes the same numbers it was read with.
 */
fun MathWidget.boundsOnPageOrNull(): RectF? {
    val placement = pagePlacement ?: return null
    val onPage = placement.boundsOnPage
    if (sameRect(bounds, offsetRect(onPage, placement.originX, placement.originY))) return copyRect(onPage)
    return offsetRect(bounds, -placement.originX, -placement.originY)
}

/**
 * This widget placed on a page whose top-left corner is ([originX], [originY]) in document coordinates.
 * A widget tied to a page moves with it; one that is not (null [MathWidget.pagePlacement]) keeps its
 * document bounds and is tied to the page from now on. Placing twice at the same origin changes nothing.
 */
fun MathWidget.placedAt(originX: Float, originY: Float): MathWidget {
    val placement = pagePlacement
    if (placement != null && placement.originX == originX && placement.originY == originY) return this
    val boundsOnPage = boundsOnPageOrNull() ?: offsetRect(bounds, -originX, -originY)
    return copy(
        bounds = offsetRect(boundsOnPage, originX, originY),
        pagePlacement = MathPagePlacement(originX, originY, boundsOnPage),
    )
}

/** Page ID to the top-left corner of the page in document coordinates, as the canvas lays [pages] out with [pageGapPx]. */
fun pageOriginsOf(pages: List<PageContentData>, pageGapPx: Float): Map<Long, Pair<Float, Float>> {
    val layout = PageLayout.build(
        pageContents = pages,
        defaultPageWidthPx = 1f,
        defaultPageHeightPx = 1f,
        pageGapPx = pageGapPx,
        minimumPageCount = 0,
    )
    return layout.orderedPageSpecs().associate { spec -> spec.pageId to (layout.pageLeft(spec) to spec.topPx) }
}

/**
 * This widget placed on its page among [pages], whose origins [pageOriginsOf] gave; null when it is not
 * math on a note page or its page is not among them.
 */
fun MathWidget.placedOnPageOrNull(pages: List<PageContentData>, origins: Map<Long, Pair<Float, Float>>): MathWidget? {
    if (!isRenderableOnMainNote()) return null
    val pageId = notePageId ?: notePageIndexForCanvas()?.let { pages.getOrNull(it)?.pageId } ?: return null
    val (originX, originY) = origins[pageId] ?: return null
    return placedAt(originX, originY)
}

/**
 * [widgets] with the math an older version saved in document coordinates tied to its page, in the layout
 * [pages] and [pageGapPx] give (the layout it was drawn in); null when there is no such math. Must run
 * before that layout changes: afterwards the document coordinates no longer match the pages.
 */
fun mathPlacedOnPagesIfSavedInDocumentCoordinates(
    widgets: List<MathWidget>,
    pages: List<PageContentData>,
    pageGapPx: Float,
): List<MathWidget>? {
    val origins = pageOriginsOf(pages, pageGapPx)
    var placedAny = false
    val placed = widgets.map { widget ->
        if (widget.pagePlacement != null) return@map widget
        widget.placedOnPageOrNull(pages, origins)?.also { placedAny = true } ?: widget
    }
    return placed.takeIf { placedAny }
}

// Field arithmetic only (no RectF methods), so plain JVM tests can run this too.
private fun offsetRect(rect: RectF, dx: Float, dy: Float): RectF = RectF().also {
    it.left = rect.left + dx
    it.top = rect.top + dy
    it.right = rect.right + dx
    it.bottom = rect.bottom + dy
}

private fun copyRect(rect: RectF): RectF = offsetRect(rect, 0f, 0f)

private fun sameRect(first: RectF, second: RectF): Boolean =
    first.left == second.left && first.top == second.top && first.right == second.right && first.bottom == second.bottom
