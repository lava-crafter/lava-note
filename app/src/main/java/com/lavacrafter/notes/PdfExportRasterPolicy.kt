// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import com.lavacrafter.notes.ink.pdf.PdfRenderScalePolicy
import kotlin.math.max
import kotlin.math.min

internal object PdfExportRasterPolicy {
    private const val BYTES_PER_PIXEL = 4L
    private const val DEFAULT_STRIP_BUDGET_BYTES = 16L * 1024L * 1024L
    private const val LOW_MEMORY_STRIP_BUDGET_BYTES = 8L * 1024L * 1024L
    private const val DEFAULT_MAX_DIMENSION = 16_384
    private const val LOW_MEMORY_MAX_DIMENSION = 8_192

    fun stripBudgetBytes(memoryClassMb: Int): Long =
        if (memoryClassMb < 192) LOW_MEMORY_STRIP_BUDGET_BYTES else DEFAULT_STRIP_BUDGET_BYTES

    fun maxOutputDimension(memoryClassMb: Int): Int =
        if (memoryClassMb < 192) LOW_MEMORY_MAX_DIMENSION else DEFAULT_MAX_DIMENSION

    fun maxPdfRasterWidth(memoryClassMb: Int): Int = min(
        maxOutputDimension(memoryClassMb),
        PdfRenderScalePolicy.MAX_RENDER_DIMENSION,
    )

    fun stripHeightPx(widthPx: Int, remainingHeightPx: Int, budgetBytes: Long): Int {
        require(widthPx > 0 && remainingHeightPx > 0 && budgetBytes >= BYTES_PER_PIXEL)
        val rowBytes = widthPx.toLong() * BYTES_PER_PIXEL
        return min(remainingHeightPx, max(1L, budgetBytes / rowBytes).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }
}
