// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.render

import android.graphics.RectF
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.hypot

/** Resource-neutral motion classification. PDF-specific page distance stays in the PDF adapter. */
internal class CanvasViewportMotionTracker(private val clockMillis: () -> Long = SystemClock::uptimeMillis) {
    private var stableRect: RectF? = null
    private var stableScale = 1f
    private var anchorGeneration = 0L
    private var lastState = CanvasViewportMotionState.Settled
    private data class Sample(val time: Long, val x: Float, val y: Float)
    private val samples = ArrayDeque<Sample>()
    private var lastViewport: RectF? = null
    private var operationGeneration = Long.MIN_VALUE
    private var cumulativeDistance = 0f
    private var directionX = 0f
    private var directionY = 0f
    private var reversals = 0

    fun reset() {
        stableRect = null
        stableScale = 1f
        anchorGeneration = 0L
        lastState = CanvasViewportMotionState.Settled
        samples.clear()
        lastViewport = null
        operationGeneration = Long.MIN_VALUE
        cumulativeDistance = 0f
        directionX = 0f
        directionY = 0f
        reversals = 0
    }

    fun resolve(input: CanvasViewportMotionInput): CanvasViewportMotionSnapshot {
        val viewport = input.viewportRect ?: return snapshot(
            state = CanvasViewportMotionState.Settled,
            current = null,
            screenfulDistance = 0f,
            velocityX = input.documentVelocityX,
            velocityY = input.documentVelocityY,
        )
        val normalizedStableScale = input.stableScale.coerceAtLeast(MIN_SCALE)
        val normalizedLiveScale = input.liveScale.coerceAtLeast(MIN_SCALE)
        if (operationGeneration != input.operationGeneration) {
            samples.clear()
            cumulativeDistance = 0f
            directionX = 0f
            directionY = 0f
            reversals = 0
            operationGeneration = input.operationGeneration
            lastViewport = null
        }
        val previous = lastViewport
        val dx = previous?.let { (viewport.centerX() - it.centerX()) / viewport.width().coerceAtLeast(1f) } ?: 0f
        val dy = previous?.let { (viewport.centerY() - it.centerY()) / viewport.height().coerceAtLeast(1f) } ?: 0f
        val step = hypot(dx, dy)
        cumulativeDistance += step
        if (step > SCALE_EPSILON) {
            if (dx * directionX + dy * directionY < 0f) reversals++
            directionX = dx / step
            directionY = dy / step
        }
        lastViewport = RectF(viewport)
        val now = clockMillis()
        val lastSample = samples.lastOrNull()
        val sample = Sample(now, (lastSample?.x ?: 0f) + dx, (lastSample?.y ?: 0f) + dy)
        if (lastSample?.time == now) samples.removeLast()
        samples.addLast(sample)
        while (samples.size > 64 || (samples.size > 2 && samples.elementAt(1).time <= now - CanvasMotionContract.WINDOW_MS)) samples.removeFirst()
        val first = samples.first()
        val elapsed = now - first.time
        val sampledSpeed = if (elapsed > 0L) hypot(sample.x - first.x, sample.y - first.y) * 1000f / elapsed else 0f
        val shouldPublishAnchor = !input.isMoving && !input.zoomUnsettled && !input.realtimeInk
        if (shouldPublishAnchor && !sameAnchor(stableRect, stableScale, viewport, normalizedStableScale)) {
            stableRect = RectF(viewport)
            stableScale = normalizedStableScale
            anchorGeneration += 1L
        }
        val anchor = stableRect ?: RectF(viewport).also {
            stableRect = it
            stableScale = normalizedStableScale
            anchorGeneration += 1L
        }
        val screenfulDistance = hypot(
            (viewport.centerX() - anchor.centerX()) / viewport.width().coerceAtLeast(1f),
            (viewport.centerY() - anchor.centerY()) / viewport.height().coerceAtLeast(1f),
        )
        val velocityScreenfuls = hypot(
            input.documentVelocityX / viewport.width().coerceAtLeast(1f),
            input.documentVelocityY / viewport.height().coerceAtLeast(1f),
        )
        val resolved = when {
            input.realtimeInk -> CanvasViewportMotionState.RealtimeInk
            input.zoomUnsettled -> CanvasViewportMotionState.ZoomUnsettled
            shouldPublishAnchor -> CanvasViewportMotionState.Settled
            input.isFastScrolling || velocityScreenfuls >= FAST_SCREENFULS_PER_SECOND ||
                screenfulDistance > MEDIUM_SCREENFUL_LIMIT -> CanvasViewportMotionState.FarOrFastMove
            screenfulDistance <= SMALL_SCREENFUL_LIMIT -> CanvasViewportMotionState.SmallMove
            else -> CanvasViewportMotionState.MediumMove
        }
        val state = if (
            lastState == CanvasViewportMotionState.FarOrFastMove &&
            resolved == CanvasViewportMotionState.SmallMove && input.isMoving
        ) {
            CanvasViewportMotionState.MediumMove
        } else {
            resolved
        }
        lastState = state
        val speed = if (shouldPublishAnchor) 0f else maxOf(sampledSpeed, velocityScreenfuls)
        // Near distance and slow speed overlap: the stricter HIGH target wins. Cumulative
        // travel prevents a long scroll from being reclassified as near on every small step.
        val quality = when {
            shouldPublishAnchor || input.realtimeInk -> CanvasMotionQuality.High
            input.zoomUnsettled -> CanvasMotionQuality.NearHigh
            cumulativeDistance <= CanvasMotionContract.NEAR_DISTANCE || speed < CanvasMotionContract.FAST_SPEED -> CanvasMotionQuality.High
            input.source == CanvasMotionSource.Scrollbar && speed >= CanvasMotionContract.EXTREME_SCROLLBAR_SPEED &&
                cumulativeDistance > CanvasMotionContract.FAR_DISTANCE -> CanvasMotionQuality.LatestScrollbarViewport
            else -> CanvasMotionQuality.NearHigh
        }
        return snapshot(state, viewport, screenfulDistance, input.documentVelocityX, input.documentVelocityY, normalizedLiveScale).copy(
            rasterTargetScale = normalizedLiveScale * if (quality == CanvasMotionQuality.High) 1f else CanvasMotionContract.NEAR_HIGH_TARGET,
            quality = quality,
            source = input.source,
            phase = if (shouldPublishAnchor) CanvasMotionPhase.Idle else input.phase,
            speedScreenfulsPerSecond = speed,
            cumulativeScreenfulDistance = cumulativeDistance,
            directionX = directionX,
            directionY = directionY,
            directionReversals = reversals,
            operationGeneration = input.operationGeneration,
        )
    }

    private fun snapshot(
        state: CanvasViewportMotionState,
        current: RectF?,
        screenfulDistance: Float,
        velocityX: Float,
        velocityY: Float,
        liveScale: Float = stableScale,
    ) = CanvasViewportMotionSnapshot(
        state = state,
        stableViewportRect = stableRect?.let(::RectF),
        currentViewportRect = current?.let(::RectF),
        stableScale = stableScale,
        liveScale = liveScale,
        screenfulDistance = screenfulDistance,
        documentVelocityX = velocityX,
        documentVelocityY = velocityY,
        anchorGeneration = anchorGeneration,
    )

    private fun sameAnchor(existing: RectF?, existingScale: Float, next: RectF, nextScale: Float): Boolean {
        return existing != null && existing.left == next.left && existing.top == next.top &&
            existing.right == next.right && existing.bottom == next.bottom &&
            abs(existingScale - nextScale) <= SCALE_EPSILON
    }

    private companion object {
        const val MIN_SCALE = 0.001f
        const val SCALE_EPSILON = 0.0001f
        const val SMALL_SCREENFUL_LIMIT = 0.45f
        const val MEDIUM_SCREENFUL_LIMIT = 3f
        const val FAST_SCREENFULS_PER_SECOND = 3f
    }
}
