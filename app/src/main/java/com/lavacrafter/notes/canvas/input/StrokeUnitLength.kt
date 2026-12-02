// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.content.Context
import androidx.ink.strokes.StrokeInput

internal fun currentStrokeUnitLengthCm(
    context: Context,
    canvasScale: Float,
): Float {
    val metrics = context.resources.displayMetrics
    val xdpi = if (metrics.xdpi > 0f) metrics.xdpi else metrics.densityDpi.toFloat()
    val ydpi = if (metrics.ydpi > 0f) metrics.ydpi else metrics.densityDpi.toFloat()
    val dpi = listOf(xdpi, ydpi).filter { it > 0f }.takeIf { it.isNotEmpty() }?.average()?.toFloat() ?: 0f
    if (dpi <= 0f) {
        return StrokeInput.NO_STROKE_UNIT_LENGTH
    }
    return 2.54f / dpi * canvasScale
}
