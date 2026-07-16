package com.lavacrafter.notes.canvas.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

internal val FastScrollGutterWidth = 48.dp
internal val FastScrollTrackEndInset = 10.dp
internal val FastScrollTrackVerticalInset = 12.dp
internal val FastScrollThumbHeight = 42.dp

internal data class CanvasFastScrollTrack(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val thumbHeight: Float,
) {
    val thumbTravel: Float get() = (bottom - top - thumbHeight).coerceAtLeast(1f)

    fun contains(position: Offset): Boolean {
        return position.x in left..right && position.y in top..bottom
    }
}

internal fun canvasFastScrollTrack(
    viewportWidth: Float,
    viewportHeight: Float,
    density: Density,
): CanvasFastScrollTrack {
    val gutterWidth = with(density) { FastScrollGutterWidth.toPx() }
    val endInset = with(density) { FastScrollTrackEndInset.toPx() }
    val verticalInset = with(density) { FastScrollTrackVerticalInset.toPx() }
    return CanvasFastScrollTrack(
        left = viewportWidth - endInset - gutterWidth,
        top = verticalInset,
        right = viewportWidth - endInset,
        bottom = (viewportHeight - verticalInset).coerceAtLeast(verticalInset),
        thumbHeight = with(density) { FastScrollThumbHeight.toPx() },
    )
}

internal fun isFastScrollGutterHit(
    position: Offset,
    viewportWidth: Float,
    viewportHeight: Float,
    density: Density,
    fastScrollInteractive: Boolean,
): Boolean {
    return fastScrollInteractive && canvasFastScrollTrack(viewportWidth, viewportHeight, density).contains(position)
}
