// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import org.junit.Assert.assertEquals
import org.junit.Test

class BottomNoticeClearanceTest {
    @Test
    fun noticesStayPutAboveALowSheet() {
        assertEquals(0f, noticeLift(noticeTop = 1900f, noticeBottom = 2000f, sheetTop = 2100f, gap = 40f, minTop = 0f))
        assertEquals(0f, noticeLift(noticeTop = 1900f, noticeBottom = 2000f, sheetTop = 2040f, gap = 40f, minTop = 0f))
    }

    @Test
    fun noticesRiseToKeepTheGapAboveAHigherSheet() {
        assertEquals(840f, noticeLift(noticeTop = 1900f, noticeBottom = 2000f, sheetTop = 1200f, gap = 40f, minTop = 0f))
    }

    @Test
    fun noticesStayInTheWindowAboveAFullHeightSheet() {
        // 100 tall with 60 free above the sheet: the top stops below the status bar.
        assertEquals(1870f, noticeLift(noticeTop = 1900f, noticeBottom = 2000f, sheetTop = 100f, gap = 40f, minTop = 30f))
    }
}
