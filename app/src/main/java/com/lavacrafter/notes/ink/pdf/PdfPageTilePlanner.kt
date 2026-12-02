// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

import kotlin.math.max
import kotlin.math.min

/** Page-local geometry for the fixed page-anchored PDF tile grid. */
internal data class PdfPageTileRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    fun intersection(other: PdfPageTileRect): PdfPageTileRect? {
        val result = PdfPageTileRect(
            left = max(left, other.left),
            top = max(top, other.top),
            right = min(right, other.right),
            bottom = min(bottom, other.bottom),
        )
        return result.takeIf { it.width > 0f && it.height > 0f }
    }
}
