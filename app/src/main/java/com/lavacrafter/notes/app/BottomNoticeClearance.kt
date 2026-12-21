// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Keeps the app's storage notices clear of a sheet along the bottom of the window. While a sheet is
 * open it registers where its top edge is, in window pixels, and the notices rise above it; without
 * this they would cover the sheet's lower part and the controls in it.
 */
internal class BottomNoticeClearance {
    /** The top edge of the open sheet, read while laying the notices out so a moving sheet only relays them. */
    var sheetTopInWindow: (() -> Float)? by mutableStateOf(null)
}

internal val LocalBottomNoticeClearance = staticCompositionLocalOf<BottomNoticeClearance?> { null }

/**
 * How far the notices must rise so that their bottom, at [noticeBottom] in the window, stays [gap]
 * above a sheet whose top edge is at [sheetTop]; 0 when the sheet is lower than that.
 */
internal fun noticeLift(noticeBottom: Float, sheetTop: Float, gap: Float): Float =
    (noticeBottom - (sheetTop - gap)).coerceAtLeast(0f)
