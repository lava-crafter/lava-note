package com.lavacrafter.notes.canvas.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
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
    val thumbVerticalHitSlop: Float,
) {
    val thumbTravel: Float get() = (bottom - top - thumbHeight).coerceAtLeast(1f)

    fun contains(position: Offset): Boolean {
        return position.x in left..right && position.y in top..bottom
    }

    fun thumbBounds(progress: Float): Rect {
        val thumbTop = top + progress.coerceIn(0f, 1f) * thumbTravel
        return Rect(left, thumbTop, right, thumbTop + thumbHeight)
    }

    fun containsThumb(position: Offset, progress: Float): Boolean {
        val thumb = thumbBounds(progress)
        return position.x in thumb.left..thumb.right &&
            position.y in (thumb.top - thumbVerticalHitSlop)..(thumb.bottom + thumbVerticalHitSlop)
    }
}

internal fun canvasFastScrollTrack(
    viewportWidth: Float,
    viewportHeight: Float,
    density: Density,
    visibleDocumentHeightPx: Float = viewportHeight,
    documentHeightPx: Float? = null,
): CanvasFastScrollTrack {
    val gutterWidth = with(density) { FastScrollGutterWidth.toPx() }
    val endInset = with(density) { FastScrollTrackEndInset.toPx() }
    val verticalInset = with(density) { FastScrollTrackVerticalInset.toPx() }
    val trackHeight = (viewportHeight - verticalInset * 2f).coerceAtLeast(1f)
    val minimumThumbHeight = with(density) { FastScrollThumbHeight.toPx() }
    val proportionalThumbHeight = documentHeightPx?.takeIf { it > 0f }?.let { documentHeight ->
        trackHeight * (visibleDocumentHeightPx.coerceAtLeast(0f) / documentHeight).coerceIn(0f, 1f)
    } ?: minimumThumbHeight
    return CanvasFastScrollTrack(
        left = viewportWidth - endInset - gutterWidth,
        top = verticalInset,
        right = viewportWidth - endInset,
        bottom = (viewportHeight - verticalInset).coerceAtLeast(verticalInset),
        thumbHeight = proportionalThumbHeight.coerceIn(minimumThumbHeight, trackHeight),
        thumbVerticalHitSlop = with(density) { 8.dp.toPx() },
    )
}
