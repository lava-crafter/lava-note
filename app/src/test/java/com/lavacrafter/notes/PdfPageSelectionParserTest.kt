// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfPageSelectionParserTest {
    @Test
    fun parsesAllPages() {
        val result = parsePdfPageSelection("all", 4).getOrThrow()

        assertEquals(listOf(0, 1, 2, 3), result.pageIndices)
        assertEquals("1-4", result.normalizedText)
    }

    @Test
    fun parsesOddAndEvenPages() {
        assertEquals(listOf(0, 2, 4), parsePdfPageSelection("only odds", 5).getOrThrow().pageIndices)
        assertEquals(listOf(1, 3), parsePdfPageSelection("only even", 5).getOrThrow().pageIndices)
    }

    @Test
    fun parsesRangesListsAndCombinationsInDocumentOrder() {
        val result = parsePdfPageSelection("3, 1-2, 2, only even", 6).getOrThrow()

        assertEquals(listOf(0, 1, 2, 3, 5), result.pageIndices)
        assertEquals("1-4,6", result.normalizedText)
    }

    @Test
    fun rejectsInvalidFragments() {
        assertTrue(parsePdfPageSelection("1, nope", 3).isFailure)
        assertTrue(parsePdfPageSelection("3-1", 3).isFailure)
        assertTrue(parsePdfPageSelection("4", 3).isFailure)
        assertTrue(parsePdfPageSelection("1,,2", 3).isFailure)
        assertTrue(parsePdfPageSelection("", 3).isFailure)
    }
}
