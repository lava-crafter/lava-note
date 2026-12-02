// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import kotlin.math.max
import kotlin.math.min

/** Conservative, page-clipped dirty bounds with a fixed maximum number of records. */
internal object HistoryDirtyRegionSet {
    const val MAX_REGIONS = 32

    fun merge(
        existing: List<HistoryRect>,
        incoming: List<HistoryRect>,
        fallbackPageRect: HistoryRect,
    ): List<HistoryRect> {
        require(fallbackPageRect.isValid) { "Dirty-region fallback geometry must be known and valid" }
        val regions = mutableListOf<HistoryRect>()

        fun add(rect: HistoryRect) {
            if (!rect.isValid) {
                regions.clear()
                regions.add(fallbackPageRect)
                return
            }
            val clipped = rect.intersection(fallbackPageRect) ?: return
            if (clipped == fallbackPageRect) {
                regions.clear()
                regions.add(fallbackPageRect)
            } else if (!regions.contains(fallbackPageRect)) {
                // A prior invalid input already requires repainting the entire page.
                if (regions.none { contains(it, clipped) }) {
                    regions.removeAll { contains(clipped, it) }
                    regions.add(clipped)
                }
            }
            if (regions.size > MAX_REGIONS) reduce(regions)
        }

        existing.forEach(::add)
        incoming.forEach(::add)
        return regions.sortedWith(RECT_ORDER)
    }

    private fun reduce(regions: MutableList<HistoryRect>) {
        while (regions.size > MAX_REGIONS) {
            regions.sortWith(RECT_ORDER)
            var bestI = 0
            var bestJ = 1
            var bestCost = Double.POSITIVE_INFINITY
            for (i in 0 until regions.lastIndex) for (j in i + 1 until regions.size) {
                val a = regions[i]
                val b = regions[j]
                val union = bounds(a, b)
                val cost = area(union) - area(a) - area(b) + overlapArea(a, b)
                if (cost < bestCost) {
                    bestCost = cost
                    bestI = i
                    bestJ = j
                }
            }
            val merged = bounds(regions[bestI], regions[bestJ])
            regions.removeAt(bestJ)
            regions.removeAt(bestI)
            regions.add(merged)
        }
    }

    private fun contains(a: HistoryRect, b: HistoryRect) =
        a.left <= b.left && a.top <= b.top && a.right >= b.right && a.bottom >= b.bottom

    private fun bounds(a: HistoryRect, b: HistoryRect) = HistoryRect(
        min(a.left, b.left), min(a.top, b.top), max(a.right, b.right), max(a.bottom, b.bottom),
    )

    private fun area(r: HistoryRect): Double = r.width.toDouble() * r.height.toDouble()
    private fun overlapArea(a: HistoryRect, b: HistoryRect): Double =
        a.intersection(b)?.let(::area) ?: 0.0

    private val RECT_ORDER = compareBy<HistoryRect>({ it.left }, { it.top }, { it.right }, { it.bottom })
}
