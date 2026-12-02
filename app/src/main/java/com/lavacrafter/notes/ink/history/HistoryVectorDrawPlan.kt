// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import android.graphics.Path
import android.graphics.RectF

/** UI-prepared immutable candidates. No mutable DrawingData or drawing commands are retained. */
internal data class HistoryVectorCandidate(val snapshot: HistoryStrokeSnapshot, val bounds: RectF)

internal class HistoryVectorDrawPlan(
    val pageIdentity: HistoryPageIdentity,
    val viewport: HistoryRect,
    val dirtyRects: List<HistoryRect>,
    val excludedRepairRects: List<HistoryRect>,
    val appendIds: Set<Int>,
    page: HistoryPageSnapshot,
) {
    val pageRect = pageIdentity.documentRect.toRectF()
    private val visibleRects = listOfNotNull(pageIdentity.documentRect.intersection(viewport))
    val remaining = remainingHistoryRects(dirtyRects.mapNotNull { it.intersection(viewport) }, excludedRepairRects)
    val visible = candidates(page, visibleRects)
    val repair = candidates(page, remaining.rects)
    val append = candidates(page, remainingHistoryRects(visibleRects, excludedRepairRects).rects, appendIds)
    val dirtyPath = Path().apply {
        // WINDING forms a union, so overlapping dirty rectangles never draw alpha twice.
        dirtyRects.forEach { addRect(it.left, it.top, it.right, it.bottom, Path.Direction.CW) }
    }

    private fun candidates(page: HistoryPageSnapshot, rects: List<HistoryRect>, ids: Set<Int>? = null) =
        page.chunkedStrokes().queryRegions(rects, ids).map { stroke ->
            HistoryVectorCandidate(stroke, (stroke.coverageBounds ?: page.identity.documentRect).toRectF())
        }
}

internal data class HistoryRemainingRects(val rects: List<HistoryRect>, val exact: Boolean) {
    val area: Double? get() = if (exact) rects.sumOf { it.width.toDouble() * it.height } else null
}

/** Mutually exclusive rectangles, capped independently of page ink density. */
internal fun remainingHistoryRects(included: List<HistoryRect>, excluded: List<HistoryRect>, limit: Int = 256): HistoryRemainingRects {
    fun subtract(a: HistoryRect, b: HistoryRect): List<HistoryRect> {
        val overlap = a.intersection(b) ?: return listOf(a)
        return listOf(HistoryRect(a.left, a.top, a.right, overlap.top),
            HistoryRect(a.left, overlap.bottom, a.right, a.bottom),
            HistoryRect(a.left, overlap.top, overlap.left, overlap.bottom),
            HistoryRect(overlap.right, overlap.top, a.right, overlap.bottom)).filter(HistoryRect::isValid)
    }
    val union = ArrayList<HistoryRect>()
    for (rect in included) {
        var pending = listOf(rect)
        for (claimed in union) {
            pending = pending.flatMap { subtract(it, claimed) }
            if (pending.size + union.size > limit) return HistoryRemainingRects(included, false)
        }
        union += pending
    }
    var remaining: List<HistoryRect> = union
    for (rect in excluded) {
        remaining = remaining.flatMap { subtract(it, rect) }
        if (remaining.size > limit) return HistoryRemainingRects(included, false)
    }
    return HistoryRemainingRects(remaining, true)
}
