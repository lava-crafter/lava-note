// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.geometry

import android.graphics.RectF

internal data class PageGeometry(
    val pageIndex: Int,
    val visualPageRect: RectF,
    val inputAcceptRect: RectF,
    val pageId: Long = 0L,
) {
    val pageLeft: Float
        get() = visualPageRect.left

    val pageTop: Float
        get() = visualPageRect.top

    val pageWidth: Float
        get() = visualPageRect.width()

    val pageHeight: Float
        get() = visualPageRect.height()
}
