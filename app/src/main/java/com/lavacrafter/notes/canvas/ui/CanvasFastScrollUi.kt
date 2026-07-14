package com.lavacrafter.notes.canvas.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

internal val FastScrollGutterWidth = 48.dp

internal fun isFastScrollGutterHit(
    position: Offset,
    viewportWidth: Float,
    density: Density,
    fastScrollVisible: Boolean,
    fastScrollDragging: Boolean,
): Boolean {
    if (!fastScrollVisible && !fastScrollDragging) return false

    val gutterWidthPx = with(density) { FastScrollGutterWidth.toPx() }
    return position.x >= viewportWidth - gutterWidthPx
}
