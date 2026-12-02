// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import android.graphics.RectF
import com.lavacrafter.notes.data.DocumentViewportMotion
import kotlin.math.hypot

/** Classifies page I/O separately from History/PDF rendering motion. Unknown samples stay fast. */
internal class DocumentPageMotionTracker {
    private var lastRect: RectF? = null
    private var lastSampleMs = 0L
    private var lastMovingSampleMs = 0L
    private var slowPan = false

    fun reset() {
        lastRect = null
        lastSampleMs = 0L
        lastMovingSampleMs = 0L
        slowPan = false
    }

    fun resolve(
        viewport: RectF,
        nowMs: Long,
        transforming: Boolean,
        pinch: Boolean,
        flingOrFastScroll: Boolean,
    ): DocumentViewportMotion {
        if (!transforming && !flingOrFastScroll) {
            reset()
            return DocumentViewportMotion.Settled
        }
        if (pinch) {
            lastRect = null
            lastSampleMs = 0L
            lastMovingSampleMs = 0L
            slowPan = false
            return DocumentViewportMotion.Pinch
        }
        val previous = lastRect
        val elapsed = nowMs - lastSampleMs
        if (previous == null || elapsed <= 0L || elapsed > MAX_SAMPLE_INTERVAL_MS) {
            slowPan = false
        } else if (previous != viewport && elapsed < MIN_SAMPLE_MS) {
            slowPan = false
        } else if (previous != viewport) {
            val dx = (viewport.centerX() - previous.centerX()) / viewport.width().coerceAtLeast(1f)
            val dy = (viewport.centerY() - previous.centerY()) / viewport.height().coerceAtLeast(1f)
            val distance = hypot(dx, dy)
            slowPan = distance <= MAX_SAMPLE_JUMP_SCREENFULS &&
                distance * 1_000f / elapsed < FAST_SCREENFULS_PER_SECOND
            lastMovingSampleMs = nowMs
        } else if (previous == viewport && nowMs - lastMovingSampleMs > MAX_VELOCITY_AGE_MS) {
            slowPan = false
        }
        if (previous != viewport) {
            lastRect = RectF(viewport)
            lastSampleMs = nowMs
        }
        // A fast-scroll gesture can start without a new viewport sample. Its earlier slow
        // classification must not leak into the next touch-navigation update.
        if (flingOrFastScroll) slowPan = false
        return if (!flingOrFastScroll && slowPan) DocumentViewportMotion.SlowPan
        else DocumentViewportMotion.FastFling
    }

    private companion object {
        const val MIN_SAMPLE_MS = 8L
        // UI gesture samples may be spaced >250ms apart; no-MOVE velocity still expires sooner.
        const val MAX_SAMPLE_INTERVAL_MS = 500L
        const val MAX_VELOCITY_AGE_MS = 250L
        const val MAX_SAMPLE_JUMP_SCREENFULS = 0.45f
        const val FAST_SCREENFULS_PER_SECOND = 3f
    }
}
