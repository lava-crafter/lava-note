package com.lavacrafter.notes.canvas.ui

import kotlin.math.abs

internal enum class FastScrollVisibilityState {
    Hidden,
    VisiblePassive,
    VisibleInteractive,
    Dragging,
    Fading,
}

internal data class FastScrollVisibilityInput(
    val state: FastScrollVisibilityState,
    val verticalVelocityPxPerSecond: Float,
    val directDragActive: Boolean,
    val flingActive: Boolean,
    val dragging: Boolean,
    val canScroll: Boolean,
    val nowUptimeMs: Long,
    val lastFastActivityUptimeMs: Long,
    val showVelocityThresholdPxPerSecond: Float,
    val hideVelocityThresholdPxPerSecond: Float,
    val gracePeriodMs: Long = 500L,
)

internal object FastScrollVisibilityPolicy {
    fun reduce(input: FastScrollVisibilityInput): FastScrollVisibilityState {
        if (!input.canScroll) return FastScrollVisibilityState.Hidden
        if (input.dragging) return FastScrollVisibilityState.Dragging
        val velocity = abs(input.verticalVelocityPxPerSecond)
        val fastActivity = velocity >= input.showVelocityThresholdPxPerSecond &&
            (input.directDragActive || input.flingActive)
        if (fastActivity) {
            return if (input.directDragActive) {
                FastScrollVisibilityState.VisibleInteractive
            } else if (input.state == FastScrollVisibilityState.VisibleInteractive) {
                // A fast direct drag may transition into fling before the user can grab the thumb.
                FastScrollVisibilityState.VisibleInteractive
            } else {
                FastScrollVisibilityState.VisiblePassive
            }
        }
        if (input.state == FastScrollVisibilityState.Hidden) {
            return FastScrollVisibilityState.Hidden
        }
        if (input.state == FastScrollVisibilityState.Fading) {
            return FastScrollVisibilityState.Hidden
        }
        return if (velocity <= input.hideVelocityThresholdPxPerSecond &&
            input.nowUptimeMs - input.lastFastActivityUptimeMs >= input.gracePeriodMs
        ) {
            FastScrollVisibilityState.Fading
        } else {
            input.state
        }
    }
}
