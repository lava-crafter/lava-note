// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.tools

import com.lavacrafter.notes.data.BrushKind

internal enum class BrushSizeFamily {
    PEN,
    HIGHLIGHTER,
}

internal fun brushSizeForSlider(family: BrushSizeFamily, fraction: Float): Float =
    interpolateSize(sizeAnchors(family), fraction.coerceIn(0f, 1f))

internal fun sliderForBrushSize(family: BrushSizeFamily, size: Float): Float {
    val anchors = sizeAnchors(family)
    val clampedSize = size.coerceIn(anchors.first(), anchors.last())
    for (index in 0 until anchors.lastIndex) {
        val start = anchors[index]
        val end = anchors[index + 1]
        if (clampedSize <= end) {
            val localFraction = (clampedSize - start) / (end - start)
            return (index + localFraction) / (anchors.size - 1)
        }
    }
    return 1f
}

internal fun BrushKind.sizeFamily(): BrushSizeFamily =
    if (this == BrushKind.HIGHLIGHTER) BrushSizeFamily.HIGHLIGHTER else BrushSizeFamily.PEN

internal fun clampBrushSize(kind: BrushKind, size: Float): Float {
    val anchors = sizeAnchors(kind.sizeFamily())
    return size.coerceIn(anchors.first(), anchors.last())
}

internal fun formatBrushSize(size: Float): String =
    "%.2f".format(java.util.Locale.US, size).trimEnd('0').trimEnd('.')

private fun sizeAnchors(family: BrushSizeFamily): FloatArray = when (family) {
    BrushSizeFamily.PEN -> floatArrayOf(0.25f, 0.5f, 1f, 2f, 5f, 16f)
    BrushSizeFamily.HIGHLIGHTER -> floatArrayOf(3f, 5f, 8f, 12f, 20f, 40f)
}

private fun interpolateSize(anchors: FloatArray, fraction: Float): Float {
    val scaled = fraction * (anchors.size - 1)
    val index = scaled.toInt().coerceAtMost(anchors.lastIndex - 1)
    val localFraction = scaled - index
    return anchors[index] + (anchors[index + 1] - anchors[index]) * localFraction
}
