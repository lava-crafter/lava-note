package com.lavacrafter.notes.canvas.ui

import androidx.compose.ui.geometry.Offset
import kotlin.math.abs

/** Stateful touch-only fast-scroll drag resolver, independent from the visual indicator. */
internal class CanvasFastScrollInteraction(
    private val touchSlopPx: Float = 0f,
    private val confirmationTimeMs: Long = 0L,
) {
    private var activePointerId: Int? = null
    private var dragAnchorOffsetPx: Float = 0f
    private var initialY = 0f
    private var initialProgress = 0f
    private var motionSince: Long? = null
    private var confirmed = false

    fun start(
        pointerId: Int,
        position: Offset,
        track: CanvasFastScrollTrack,
        currentProgress: Float,
    ): Float? {
        if (!track.containsThumb(position, currentProgress)) return null
        val thumbTop = track.top + currentProgress.coerceIn(0f, 1f) * track.thumbTravel
        activePointerId = pointerId
        initialY = position.y
        initialProgress = currentProgress.coerceIn(0f, 1f)
        motionSince = null
        confirmed = confirmationTimeMs == 0L
        dragAnchorOffsetPx = (position.y - thumbTop).coerceIn(0f, track.thumbHeight)
        return currentProgress.coerceIn(0f, 1f)
    }

    fun move(
        pointerId: Int,
        position: Offset,
        track: CanvasFastScrollTrack,
        eventTime: Long = 0L,
        contactConfirmed: Boolean = true,
    ): Float? {
        if (pointerId != activePointerId) return null
        if (!confirmed) {
            if (abs(position.y - initialY) <= touchSlopPx) return null
            val start = motionSince ?: eventTime.also { motionSince = it }
            if (!contactConfirmed || eventTime - start < confirmationTimeMs) return null
            confirmed = true
            // Accept at the current position; do not replay movement from a resting hand.
            dragAnchorOffsetPx = position.y - track.top - initialProgress * track.thumbTravel
            return initialProgress
        }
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
