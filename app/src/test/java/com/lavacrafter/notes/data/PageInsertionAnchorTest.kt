// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import com.lavacrafter.notes.model.PageLayout
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * #141 PR7: the anchor is taken from the stored page list as read and resolved against the
 * canonical list the commit loads; the two differ only on lists canonicalisation repairs.
 */
class PageInsertionAnchorTest {
    private fun stored(vararg ids: Long) = ids.mapIndexed { index, id -> PageContentData(pageId = id, pageIndex = index) }

    private fun canonical(pages: List<PageContentData>): List<PageContentData> {
        var next = 100L
        return PageLayout.canonicalPageContents(pages, minimumPageCount = 1, allocatePageId = { next++ })
    }

    private fun insertionPoint(stored: List<PageContentData>, index: Int) =
        PageInsertionAnchor.at(stored, index).resolve(canonical(stored))

    @Test
    fun anUnchangedListKeepsTheChosenIndex() {
        val pages = stored(1, 2, 3)
        (0..3).forEach { index -> assertEquals(index, insertionPoint(pages, index)) }
    }

    /** An empty stored list loads as one page; "after page 1" is index 1, not 0. */
    @Test
    fun anEmptyStoredListUsesTheIndexAgainstTheLoadedPage() {
        assertEquals(1, insertionPoint(stored(), 1))
    }

    /** The second of two pages sharing ID 7 gets a new ID: the anchor must not jump to the first. */
    @Test
    fun aRepeatedIdDoesNotAnchor() {
        assertEquals(2, insertionPoint(stored(7, 7, 9), 2))
        assertEquals(2, insertionPoint(stored(9, 7, 7), 2))
    }

    @Test
    fun aPageWithoutAnIdDoesNotAnchor() {
        assertEquals(1, insertionPoint(stored(0, 0), 1))
        assertEquals(1, insertionPoint(stored(0, 5), 1))
    }

    @Test
    fun anIndexOutOfRangeIsCoercedAgainstTheLoadedList() {
        assertEquals(2, insertionPoint(stored(1, 2), 9))
        assertEquals(0, insertionPoint(stored(1, 2), -3))
    }
}
