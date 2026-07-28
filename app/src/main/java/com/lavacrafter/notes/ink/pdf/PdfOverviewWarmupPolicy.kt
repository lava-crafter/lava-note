package com.lavacrafter.notes.ink.pdf

/** Plans a small, anchor-first overview cache set without scanning an entire PDF. */
internal object PdfOverviewWarmupPolicy {
    const val MAX_WARMUP_PAGES = 12

    fun pageIndices(pageCount: Int, anchorPageIndex: Int): List<Int> {
        if (pageCount <= 0) return emptyList()

        val anchor = anchorPageIndex.coerceIn(0, pageCount - 1)
        val planned = ArrayList<Int>(minOf(pageCount, MAX_WARMUP_PAGES))
        planned += anchor
        var distance = 1
        while (planned.size < MAX_WARMUP_PAGES && (anchor - distance >= 0 || anchor + distance < pageCount)) {
            val forward = anchor + distance
            if (forward < pageCount) planned += forward
            if (planned.size == MAX_WARMUP_PAGES) break

            val backward = anchor - distance
            if (backward >= 0) planned += backward
            distance++
        }
        return planned
    }
}
