package com.lavacrafter.notes.canvas.render

import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.hypot

/** Resource-neutral motion classification. PDF-specific page distance stays in the PDF adapter. */
internal class CanvasViewportMotionTracker {
    private var stableRect: RectF? = null
    private var stableScale = 1f
    private var anchorGeneration = 0L
    private var lastState = CanvasViewportMotionState.Settled

    fun reset() {
        stableRect = null
        stableScale = 1f
        anchorGeneration = 0L
        lastState = CanvasViewportMotionState.Settled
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
        return snapshot(state, viewport, screenfulDistance, input.documentVelocityX, input.documentVelocityY, normalizedLiveScale)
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
