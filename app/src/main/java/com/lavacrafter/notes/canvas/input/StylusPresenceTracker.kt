// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.view.MotionEvent

/** Tracks whether a stylus is hovering over or touching the canvas. */
internal class StylusPresenceTracker(
    private val isSamsungSpenLike: (MotionEvent) -> Boolean,
) {
    private var hoverActive = false
    private val activeStylusPointerIds = mutableSetOf<Int>()

    val stylusPresent: Boolean
        get() = hoverActive || activeStylusPointerIds.isNotEmpty()

    fun onMotionEvent(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER,
            MotionEvent.ACTION_HOVER_MOVE -> {
                if (isStylusLike(event, event.actionIndex)) {
                    hoverActive = true
                }
            }

            MotionEvent.ACTION_HOVER_EXIT -> hoverActive = false

            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_POINTER_DOWN -> {
                val pointerIndex = event.actionIndex
                if (isStylusLike(event, pointerIndex)) {
                    // Contact supersedes hover even when Android omits HOVER_EXIT.
                    hoverActive = false
                    activeStylusPointerIds += event.getPointerId(pointerIndex)
                }
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_POINTER_UP -> {
                activeStylusPointerIds -= event.getPointerId(event.actionIndex)
            }

            MotionEvent.ACTION_CANCEL -> clear()
        }
    }

    /**
     * The ink view declined this stream's first DOWN, so Android sends it no more events of the
     * stream, including its UP. Forget the contact now instead of waiting for an UP that never
     * comes (Phase 10 W2, record §3.4 mechanism 1: lasso or eraser DOWN outside every page).
     */
    fun onStreamDeclined(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            activeStylusPointerIds -= event.getPointerId(event.actionIndex)
        }
    }

    /**
     * A window-level event seen before any view (record §3.4 mechanism 2). HOVER_EXIT anywhere, or
     * a stylus touching anywhere, ends hover even when the ink view never received the exit. It
     * only clears hover: contacts are still tracked from the ink view's own stream.
     */
    fun onWindowEvent(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_EXIT -> hoverActive = false
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_POINTER_DOWN -> if (isStylusLike(event, event.actionIndex)) hoverActive = false
        }
    }

    fun clear() {
        hoverActive = false
        activeStylusPointerIds.clear()
    }

    private fun isStylusLike(event: MotionEvent, pointerIndex: Int): Boolean =
        StylusInputPolicy.isStylusLike(event, pointerIndex, isSamsungSpenLike)
}
