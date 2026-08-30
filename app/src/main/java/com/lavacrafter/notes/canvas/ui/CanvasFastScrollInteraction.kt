package com.lavacrafter.notes.canvas.ui

import androidx.compose.ui.geometry.Offset

/** Stateful touch-only fast-scroll drag resolver, independent from the visual indicator. */
internal class CanvasFastScrollInteraction {
    private var activePointerId: Int? = null
    private var dragAnchorOffsetPx: Float = 0f

    fun start(
        pointerId: Int,
        position: Offset,
        track: CanvasFastScrollTrack,
        currentProgress: Float,
    ): Float? {
        if (!track.containsThumb(position, currentProgress)) return null
        val thumbTop = track.top + currentProgress.coerceIn(0f, 1f) * track.thumbTravel
        activePointerId = pointerId
        dragAnchorOffsetPx = (position.y - thumbTop).coerceIn(0f, track.thumbHeight)
        return currentProgress.coerceIn(0f, 1f)
    }

    fun move(
        pointerId: Int,
        position: Offset,
        track: CanvasFastScrollTrack,
    ): Float? {
        if (pointerId != activePointerId) return null
        if (track.thumbTravel == 0f) return 0f
        return ((position.y - dragAnchorOffsetPx - track.top) / track.thumbTravel).coerceIn(0f, 1f)
    }

    fun finish(pointerId: Int? = null): Boolean {
        if (activePointerId == null || (pointerId != null && pointerId != activePointerId)) return false
        activePointerId = null
        dragAnchorOffsetPx = 0f
        return true
    }

    fun activePointerId(): Int? = activePointerId
}
