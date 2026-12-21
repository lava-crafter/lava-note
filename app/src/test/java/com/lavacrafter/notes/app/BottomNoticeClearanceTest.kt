// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import org.junit.Assert.assertEquals
import org.junit.Test

class BottomNoticeClearanceTest {
    @Test
    fun noticesStayPutAboveALowSheet() {
        assertEquals(0f, noticeLift(noticeBottom = 2000f, sheetTop = 2100f, gap = 40f))
        assertEquals(0f, noticeLift(noticeBottom = 2000f, sheetTop = 2040f, gap = 40f))
    }

    @Test
    fun noticesRiseToKeepTheGapAboveAHigherSheet() {
        assertEquals(840f, noticeLift(noticeBottom = 2000f, sheetTop = 1200f, gap = 40f))
    }
}
