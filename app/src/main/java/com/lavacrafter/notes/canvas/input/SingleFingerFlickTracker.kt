// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.view.MotionEvent
import androidx.compose.ui.unit.Velocity
import kotlin.math.hypot
import kotlin.math.max

internal data class CompletedFingerFlick(
    val velocity: Velocity,
    val distancePx: Float,
    val lastMotionUptimeMs: Long,
)

/** Recognizes a completed, fast swipe without showing speculative viewport movement. */
internal class SingleFingerFlickTracker(private val touchSlopPx: Float) {
    private var pointerId = -1
    private var startTime = 0L
    private var lastTime = 0L
    private var lastMotionTime = 0L
    private var startX = 0f
    private var startY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var pathLength = 0f
    private var sawSubstantialMove = false
    private var valid = false

    fun reset() {
        valid = false
        pointerId = -1
        pathLength = 0f
        sawSubstantialMove = false
    }

    fun observe(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            reset()
            if (event.pointerCount == 1 && event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER) {
                pointerId = event.getPointerId(0)
                startTime = event.eventTime
                lastTime = startTime
                lastMotionTime = startTime
                startX = event.x
                startY = event.y
                lastX = startX
                lastY = startY
                valid = startX.isFinite() && startY.isFinite()
            }
            return
        }
        if (!valid) return
        if (event.eventTime - startTime > MAX_FLICK_DURATION_MS ||
            event.pointerCount != 1 || event.getPointerId(0) != pointerId ||
            event.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER ||
            event.actionMasked == MotionEvent.ACTION_CANCEL ||
            event.actionMasked == MotionEvent.ACTION_POINTER_DOWN ||
            event.actionMasked == MotionEvent.ACTION_POINTER_UP ||
            event.flags and MotionEvent.FLAG_CANCELED != 0
        ) {
            valid = false
            return
        }
        for (history in 0 until event.historySize) {
            sample(event.getHistoricalEventTime(history), event.getHistoricalX(0, history), event.getHistoricalY(0, history))
        }
        sample(event.eventTime, event.x, event.y)
        if (event.actionMasked == MotionEvent.ACTION_MOVE &&
            hypot(lastX - startX, lastY - startY) >= max(touchSlopPx * 4f, 32f)
        ) sawSubstantialMove = true
    }

    fun completedFlick(event: MotionEvent): CompletedFingerFlick? {
        if (!valid || !sawSubstantialMove || event.actionMasked != MotionEvent.ACTION_UP) return null
        val duration = lastTime - startTime
        if (duration !in 8L..MAX_FLICK_DURATION_MS || event.eventTime - lastMotionTime > 32L) return null
        val dx = lastX - startX
        val dy = lastY - startY
        val distance = hypot(dx, dy)
        if (distance < max(touchSlopPx * 4f, 32f) || distance < pathLength * 0.9f) return null
        val speed = distance * 1_000f / duration
        if (speed < max(touchSlopPx * 100f, 800f)) return null
        // Use the completed path: sparse events/UP can leave the framework tracker without
        // velocity. The caller still applies the viewport's normal fling limits.
        return CompletedFingerFlick(
            velocity = Velocity(dx * 1_000f / duration, dy * 1_000f / duration),
            distancePx = distance,
            lastMotionUptimeMs = lastMotionTime,
        )
    }

    private fun sample(time: Long, x: Float, y: Float) {
        if (!x.isFinite() || !y.isFinite() || time < lastTime) {
            valid = false
            return
        }
        val distance = hypot(x - lastX, y - lastY)
        pathLength += distance
        if (distance > 0f) lastMotionTime = time
        lastTime = time
        lastX = x
        lastY = y
    }

    private companion object {
        const val MAX_FLICK_DURATION_MS = 120L
    }
}
