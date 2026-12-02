// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.ui.geometry.Offset
import kotlin.math.abs

internal enum class FastScrollAdmission {
    Idle,
    Pending,
    Accepted,
}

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
    private var admission = FastScrollAdmission.Idle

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
        admission = if (confirmationTimeMs == 0L) FastScrollAdmission.Accepted else FastScrollAdmission.Pending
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
        if (admission == FastScrollAdmission.Pending) {
            if (abs(position.y - initialY) <= touchSlopPx) return null
            val start = motionSince ?: eventTime.also { motionSince = it }
            if (!contactConfirmed || eventTime - start < confirmationTimeMs) return null
            admission = FastScrollAdmission.Accepted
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
        motionSince = null
        admission = FastScrollAdmission.Idle
        return true
    }

    fun activePointerId(): Int? = activePointerId

    fun admission(): FastScrollAdmission = admission
}
