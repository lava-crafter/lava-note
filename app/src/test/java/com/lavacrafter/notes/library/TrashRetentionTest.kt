// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import org.junit.Assert.assertEquals
import org.junit.Test

class TrashRetentionTest {
    private val hour = 60L * 60 * 1000
    private val deletedAt = 1_700_000_000_000L

    private fun daysLeftAfter(hours: Long) = trashDaysLeft(deletedAt, deletedAt + hours * hour)

    @Test
    fun aPartOfADayCountsAsOne() {
        assertEquals(7, daysLeftAfter(0))
        assertEquals(7, daysLeftAfter(1))
        assertEquals(6, daysLeftAfter(24))
        assertEquals(1, daysLeftAfter(7 * 24 - 1))
    }

    @Test
    fun nothingIsLeftOnceTheTimeIsOver() {
        assertEquals(0, daysLeftAfter(7 * 24))
        assertEquals(0, daysLeftAfter(30 * 24))
    }

    @Test
    fun aClockThatWasSetBackAddsNoDays() {
        assertEquals(7, daysLeftAfter(-100))
    }
}
