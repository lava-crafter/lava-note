// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import com.lavacrafter.notes.ink.HistoryViewportInteraction
import com.lavacrafter.notes.ink.HistoryViewportMotion
import com.lavacrafter.notes.ink.ScrollDirection
import com.lavacrafter.notes.canvas.render.CanvasViewportMotionSnapshot
import com.lavacrafter.notes.canvas.render.CanvasViewportMotionState
import kotlin.math.hypot

internal object HistoryScaleBucketPolicy {
    private const val MAX_LINEAR_OVERSAMPLING = 1.25f

    val DEFAULT_BUCKETS: List<HistoryScaleBucketId> = listOf(
        750, 900, 1_000, 1_250, 1_562, 1_952, 2_440, 3_050, 3_810, 4_760, 5_950, 6_750,
        8_437, 10_000,
    ).map(::HistoryScaleBucketId)

    fun select(requiredScale: Float): HistoryScaleBucketId {
        val safeScale = requiredScale.takeIf { it.isFinite() && it > 0f } ?: 1f
        return DEFAULT_BUCKETS.firstOrNull { it.rasterScale >= safeScale } ?: DEFAULT_BUCKETS.last()
    }

    fun validate(): Boolean = DEFAULT_BUCKETS.zipWithNext().all { (lower, upper) ->
        lower < upper && upper.rasterScale / lower.rasterScale <= MAX_LINEAR_OVERSAMPLING
    }
}

internal enum class HistoryMotionState {
    SETTLED,
    PAN,
    FAST_MOVE,
    ZOOM_UNSETTLED,
    REALTIME_INK,
}

internal data class HistoryMotionPlan(
    val enqueueVisibleHigh: Boolean,
    val includeHighGuard: Boolean,
    val includeAdjacentBase: Boolean,
    val holdStableHighBucket: Boolean,
)

internal object HistoryMotionPolicy {
    fun stateFor(
        interaction: HistoryViewportInteraction,
        realtimeInk: Boolean,
    ): HistoryMotionState = when {
        realtimeInk -> HistoryMotionState.REALTIME_INK
        interaction == HistoryViewportInteraction.Zoom -> HistoryMotionState.ZOOM_UNSETTLED
        interaction == HistoryViewportInteraction.FastPanOrFling -> HistoryMotionState.FAST_MOVE
        interaction == HistoryViewportInteraction.Pan -> HistoryMotionState.PAN
        else -> HistoryMotionState.SETTLED
    }

    fun planFor(
        state: HistoryMotionState,
        smallPan: Boolean = false,
        highRequiredWhileMoving: Boolean = false,
    ): HistoryMotionPlan = when (state) {
        HistoryMotionState.SETTLED -> HistoryMotionPlan(true, true, true, false)
        // Small, reliably slow pans may prefetch one bounded ring; medium and far-slow pans
        // promote only visible tiles without waiting for UP.
        HistoryMotionState.PAN -> HistoryMotionPlan(true, smallPan, false, true)
        // Fast and zooming motion still owe NearHigh unless the far-fast scrollbar exemption applies (P7-D).
        HistoryMotionState.FAST_MOVE,
        HistoryMotionState.ZOOM_UNSETTLED,
        -> HistoryMotionPlan(highRequiredWhileMoving, false, false, true)
        HistoryMotionState.REALTIME_INK -> HistoryMotionPlan(false, false, false, true)
    }

    /** Same bounded fraction as PDF's [com.lavacrafter.notes.ink.pdf.PdfMotionPolicy.LOOKAHEAD_VIEWPORT_FRACTION]. */
    const val LOOKAHEAD_VIEWPORT_FRACTION: Float = 0.25f

    /**
     * The band just past the viewport edge the motion is heading to (P7-G, Phase 7 §17.36), or null.
     * Only the moving states P7-D opened to visible HIGH plan one; a small pan keeps its own ring.
     */
    fun lookaheadBand(
        viewport: HistoryRect,
        state: HistoryMotionState,
        smallPan: Boolean,
        highRequiredWhileMoving: Boolean,
        speculativeWorkAllowed: Boolean,
        direction: ScrollDirection,
    ): HistoryRect? {
        if (!highRequiredWhileMoving || !speculativeWorkAllowed) return null
        if (state != HistoryMotionState.FAST_MOVE && !(state == HistoryMotionState.PAN && !smallPan)) return null
        val depth = viewport.height * LOOKAHEAD_VIEWPORT_FRACTION
        if (!(depth > 0f)) return null
        return when (direction) {
            ScrollDirection.None -> null
            ScrollDirection.Up -> HistoryRect(viewport.left, viewport.top - depth, viewport.right, viewport.top)
            ScrollDirection.Down -> HistoryRect(viewport.left, viewport.bottom, viewport.right, viewport.bottom + depth)
        }
    }
}

/** History's moving quality decision; the resource-neutral tracker and PDF mapping are unchanged. */
internal data class HistoryMovingQuality(val interaction: HistoryViewportInteraction, val smallPan: Boolean = false)

internal object HistoryMovingQualityPolicy {
    private const val FAST_SCREENFULS_PER_SECOND = 3f
    private const val SMALL_SCREENFULS_PER_SECOND = 0.8f
    private const val SMALL_SCREENFUL_DISTANCE = 0.45f

    fun resolve(
        shared: CanvasViewportMotionSnapshot,
        latestMotion: HistoryViewportMotion,
        rawFastScrolling: Boolean,
        heldWithoutMove: Boolean = false,
    ): HistoryMovingQuality {
        return when (shared.state) {
            CanvasViewportMotionState.Settled -> HistoryMovingQuality(HistoryViewportInteraction.Settled)
            CanvasViewportMotionState.ZoomUnsettled -> HistoryMovingQuality(HistoryViewportInteraction.Zoom)
            CanvasViewportMotionState.RealtimeInk -> HistoryMovingQuality(HistoryViewportInteraction.FastPanOrFling)
            else -> {
                // A one-shot hold may promote only the current visible set, never the stable anchor
                // or speculative guard. Never reuse a fast sample whose age has expired.
                if (heldWithoutMove) return HistoryMovingQuality(HistoryViewportInteraction.Pan)
                val rect = shared.currentViewportRect
                if (rawFastScrolling || rect == null || !latestMotion.isReliable ||
                    rect.width() <= 0f || rect.height() <= 0f
                ) return HistoryMovingQuality(HistoryViewportInteraction.FastPanOrFling)
                val speed = hypot(
                    latestMotion.velocityX / rect.width(),
                    latestMotion.velocityY / rect.height(),
                )
                if (!speed.isFinite() || speed >= FAST_SCREENFULS_PER_SECOND) {
                    HistoryMovingQuality(HistoryViewportInteraction.FastPanOrFling)
                } else {
                    HistoryMovingQuality(
                        HistoryViewportInteraction.Pan,
                        smallPan = shared.screenfulDistance <= SMALL_SCREENFUL_DISTANCE &&
                            speed <= SMALL_SCREENFULS_PER_SECOND,
                    )
                }
            }
        }
    }
}

internal class HistoryStableScaleBucket {
    private var stableBucket: HistoryScaleBucketId? = null

    fun select(requiredScale: Float, holdStable: Boolean): HistoryScaleBucketId {
        if (holdStable) return stableBucket ?: HistoryScaleBucketPolicy.select(requiredScale).also { stableBucket = it }
        return HistoryScaleBucketPolicy.select(requiredScale).also { stableBucket = it }
    }

    fun current(requiredScale: Float): HistoryScaleBucketId = stableBucket ?: HistoryScaleBucketPolicy.select(requiredScale)

    fun reset() {
        stableBucket = null
    }
}
