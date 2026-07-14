package com.lavacrafter.notes.ink

/** Pure page-center and range policy for PDF whole-page prefetch. */
internal object PageBackgroundPrefetchPolicy {
    fun mediumPageIndices(
        pageCount: Int,
        centerPageIndex: Int,
        scrollDirection: ScrollDirection,
        isFastScrolling: Boolean,
        pdfZoomingOutActive: Boolean,
    ): List<Int> = when {
        pdfZoomingOutActive -> resolve(pageCount, centerPageIndex, listOf(0, -1, 1))
        isFastScrolling -> resolve(pageCount, centerPageIndex, directionalOffsets(scrollDirection, 1, 8, 0))
        scrollDirection != ScrollDirection.None -> resolve(pageCount, centerPageIndex, directionalOffsets(scrollDirection, 1, 3, 1))
        else -> resolve(pageCount, centerPageIndex, listOf(0, -1, 1, -2, 2))
    }

    fun lowPageIndices(
        pageCount: Int,
        centerPageIndex: Int,
        scrollDirection: ScrollDirection,
        isFastScrolling: Boolean,
        pdfZoomingOutActive: Boolean,
    ): List<Int> = when {
        pdfZoomingOutActive -> resolve(pageCount, centerPageIndex, symmetricOffsets(4))
        isFastScrolling -> resolve(pageCount, centerPageIndex, directionalOffsets(scrollDirection, 1, 8, 2))
        scrollDirection != ScrollDirection.None -> resolve(pageCount, centerPageIndex, directionalOffsets(scrollDirection, 1, 4, 2))
        else -> resolve(pageCount, centerPageIndex, symmetricOffsets(4))
    }

    fun resolve(pageCount: Int, centerPageIndex: Int, offsets: List<Int>): List<Int> = offsets
        .map { centerPageIndex + it }
        .filter { it in 0 until pageCount }
        .distinct()

    private fun symmetricOffsets(radius: Int): List<Int> = buildList {
        add(0)
        for (distance in 1..radius) {
            add(-distance)
            add(distance)
        }
    }

    private fun directionalOffsets(
        direction: ScrollDirection,
        forwardStart: Int,
        forwardEnd: Int,
        backwardCount: Int,
    ): List<Int> {
        if (direction == ScrollDirection.None) return symmetricOffsets(forwardEnd)
        val sign = if (direction == ScrollDirection.Down) 1 else -1
        return buildList {
            add(0)
            for (distance in forwardStart..forwardEnd) add(distance * sign)
            for (distance in 1..backwardCount) add(distance * -sign)
        }
    }
}
