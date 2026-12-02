// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.performance

/**
 * Binds a frame-commit callback to the traversal that actually draws it (Phase 9 record §12.12).
 *
 * `ViewRootImpl.performDraw` captures the registered frame-commit callbacks *before* `draw()` dispatches
 * `OnDrawListener`, so a callback registered from `OnDrawListener` belongs to the NEXT draw: the frame of a
 * traversal was stamped with the commit of whatever drew after it (up to the next input when nothing did).
 * Callbacks are therefore registered from `OnPreDrawListener`, which runs before `performDraw`, against an empty
 * [Slot]; the traversal's `OnDrawListener` then [bind]s its frame token to that slot. A pre-draw whose draw was
 * cancelled leaves its slot unbound: the next pre-draw replaces it, and an unbound slot commits nothing.
 *
 * Not thread-safe: UI thread only, like the View callbacks that drive it.
 */
internal class CanvasFrameCommitBinding {
    class Slot internal constructor() {
        /** 0 until a traversal draws with this slot armed. */
        var frameToken: Long = 0L
            internal set
    }

    private var pending: Slot? = null

    /** Pre-draw: a new slot for the draw that may follow; any earlier unbound slot will stay unbound. */
    fun arm(): Slot = Slot().also { pending = it }

    /** The traversal's draw: gives its [frameToken] to the slot armed for it, or null when none was armed. */
    fun bind(frameToken: Long): Slot? = pending?.also {
        it.frameToken = frameToken
        pending = null
    }

    fun clear() {
        pending = null
    }

    companion object {
        /** Recorded in the measurement snapshot so tools can tell this binding from the legacy one. */
        const val VERSION = "pre-draw-v1"
    }
}
