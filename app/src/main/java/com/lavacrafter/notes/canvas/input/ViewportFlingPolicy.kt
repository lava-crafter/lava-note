// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import kotlin.math.abs

internal data class ViewportFlingRequest(
    val gestureActivated: Boolean,
    val gestureHadMultiTouch: Boolean,
    val totalDragDistancePx: Float,
    val releaseUptimeMs: Long,
    val lastMeaningfulMoveUptimeMs: Long,
    val rawVelocityX: Float,
    val rawVelocityY: Float,
    val minimumFlingVelocity: Float,
    val maximumFlingVelocity: Float,
    val releaseIdleTimeoutMs: Long,
)

internal sealed interface ViewportFlingDecision {
    data class Accepted(val velocityX: Float, val velocityY: Float) : ViewportFlingDecision
    data class Rejected(val reason: ViewportFlingRejectionReason) : ViewportFlingDecision
}

internal enum class ViewportFlingRejectionReason {
    GestureNotActivated,
    MultiTouchGesture,
    NoMeaningfulDrag,
    ReleaseIdleTooLong,
    InvalidInput,
    BelowMinimumVelocity,
}

internal object ViewportFlingPolicy {
    fun evidence(request: ViewportFlingRequest, decision: ViewportFlingDecision): Map<String, Any?> = mapOf(
        "releaseUptimeMs" to request.releaseUptimeMs, "lastMeaningfulMoveUptimeMs" to request.lastMeaningfulMoveUptimeMs,
        "releaseIdleMs" to request.releaseUptimeMs - request.lastMeaningfulMoveUptimeMs,
        "rawVelocityX" to request.rawVelocityX.takeIf { it.isFinite() }, "rawVelocityY" to request.rawVelocityY.takeIf { it.isFinite() },
        "minimumVelocity" to request.minimumFlingVelocity.takeIf { it.isFinite() }, "releaseIdleTimeoutMs" to request.releaseIdleTimeoutMs,
        "gestureActivated" to request.gestureActivated, "gestureHadMultiTouch" to request.gestureHadMultiTouch,
        "totalDragDistancePx" to request.totalDragDistancePx.takeIf { it.isFinite() },
        "accepted" to (decision is ViewportFlingDecision.Accepted),
        "rejectionReason" to (decision as? ViewportFlingDecision.Rejected)?.reason?.name)

    fun evaluate(request: ViewportFlingRequest): ViewportFlingDecision {
        if (!request.gestureActivated) {
            return ViewportFlingDecision.Rejected(ViewportFlingRejectionReason.GestureNotActivated)
        }
        if (request.gestureHadMultiTouch) {
            return ViewportFlingDecision.Rejected(ViewportFlingRejectionReason.MultiTouchGesture)
        }
        if (!request.totalDragDistancePx.isFinite() || request.totalDragDistancePx <= 0f) {
            return ViewportFlingDecision.Rejected(ViewportFlingRejectionReason.NoMeaningfulDrag)
        }
        if (!request.rawVelocityX.isFinite() || !request.rawVelocityY.isFinite() ||
            !request.minimumFlingVelocity.isFinite() || !request.maximumFlingVelocity.isFinite() ||
            request.minimumFlingVelocity < 0f || request.maximumFlingVelocity < request.minimumFlingVelocity ||
            request.releaseIdleTimeoutMs < 0L
        ) {
            return ViewportFlingDecision.Rejected(ViewportFlingRejectionReason.InvalidInput)
        }
        if (request.releaseUptimeMs < request.lastMeaningfulMoveUptimeMs ||
            request.releaseUptimeMs - request.lastMeaningfulMoveUptimeMs > request.releaseIdleTimeoutMs
        ) {
            return ViewportFlingDecision.Rejected(ViewportFlingRejectionReason.ReleaseIdleTooLong)
        }
        val velocityX = request.rawVelocityX.takeIf { abs(it) >= request.minimumFlingVelocity }
            ?.coerceIn(-request.maximumFlingVelocity, request.maximumFlingVelocity) ?: 0f
        val velocityY = request.rawVelocityY.takeIf { abs(it) >= request.minimumFlingVelocity }
            ?.coerceIn(-request.maximumFlingVelocity, request.maximumFlingVelocity) ?: 0f
        return if (velocityX == 0f && velocityY == 0f) {
            ViewportFlingDecision.Rejected(ViewportFlingRejectionReason.BelowMinimumVelocity)
        } else {
            ViewportFlingDecision.Accepted(velocityX, velocityY)
        }
    }
}
