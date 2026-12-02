// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.model.CanvasViewportTransform
import kotlin.math.roundToInt

fun snapIntegerPointForStylus(
    documentPoint: Offset,
    screenPoint: Offset,
    viewportTransform: CanvasViewportTransform,
    maxScreenDistancePx: Float = 24f
): Offset {
    val snappedPoint = Offset(
        x = documentPoint.x.roundToInt().toFloat(),
        y = documentPoint.y.roundToInt().toFloat()
    )
    val snappedScreenPoint = viewportTransform.documentToScreen(snappedPoint)
    return if (distance(snappedScreenPoint, screenPoint) <= maxScreenDistancePx) {
        snappedPoint
    } else {
        documentPoint
    }
}
