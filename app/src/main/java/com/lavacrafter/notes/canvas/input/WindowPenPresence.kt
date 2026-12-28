// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.view.MotionEvent

/**
 * Whether a finger comes down while the pen is in use anywhere in the window. Such a finger is taken
 * for the hand that holds the pen, and does not move the focus to the page it lands on.
 */
internal class WindowPenPresence(private val isSamsungSpenLike: (MotionEvent) -> Boolean) {
    private val stylus = StylusPresenceTracker(isSamsungSpenLike)

    /** When the pen's hover or contact ended last. */
    private var leftAt: Long? = null

    /** The fingers now on the screen began to come down beside the pen: the rest of the hand follows. */
    private var handDown = false

    /** Every touch and hover event of the window, before any view gets it. */
    fun onWindowEvent(event: MotionEvent) {
        val action = event.actionMasked
        // A cancel ends the whole stream and names no contact. Fingers mostly have a stream of their own,
        // with the same pointer ids: its end is not the pen's.
        val ofPen = if (action == MotionEvent.ACTION_CANCEL) {
            (0 until event.pointerCount).any { isPen(event, it) }
        } else {
            isPen(event, event.actionIndex)
        }
        if (ofPen) {
            // A new stream of the pen: the end of the last one may have gone to another window.
            if (action == MotionEvent.ACTION_DOWN) stylus.clear()
            val wasPresent = stylus.stylusPresent
            stylus.onMotionEvent(event)
            if (stylus.stylusPresent) leftAt = null else if (wasPresent) leftAt = event.eventTime
        }
        when (action) {
            MotionEvent.ACTION_DOWN -> if (!ofPen) handDown = isPenNear(event.eventTime)
            MotionEvent.ACTION_POINTER_DOWN -> if (!ofPen && isPenNear(event.eventTime)) handDown = true
            MotionEvent.ACTION_UP -> if (!ofPen) handDown = false
            MotionEvent.ACTION_CANCEL -> if ((0 until event.pointerCount).any { !isPen(event, it) }) handDown = false
        }
    }

    /** Whether a finger that comes down at [eventTime] belongs to the hand that holds the pen. */
    fun ownsFinger(eventTime: Long): Boolean = handDown || isPenNear(eventTime)

    /** For a window that no longer gets the pen's events. */
    fun clear() {
        stylus.clear()
        leftAt = null
        handDown = false
    }

    private fun isPenNear(eventTime: Long): Boolean =
        stylus.stylusPresent || leftAt?.let { eventTime - it in 0..PEN_LEFT_GRACE_MS } == true

    private fun isPen(event: MotionEvent, index: Int) = StylusInputPolicy.isStylusLike(event, index, isSamsungSpenLike)
}

/**
 * How long the pen still counts after it left. The hand that comes down makes the system end the hover first
 * (seen on a Tab S11), and between a stroke and the next hover the pen is gone for a moment.
 */
private const val PEN_LEFT_GRACE_MS = 100L
