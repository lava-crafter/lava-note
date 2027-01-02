// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.view.MotionEvent

/**
 * Whether the touch stream of a canvas was begun by the hand that holds the pen, while the pen is on the page
 * beside it. The canvas does not see that pen itself, and would draw or scroll with the hand although the
 * focus stays with the other page. Decided once, at the start, so that one stream is not split.
 */
internal class PenHandStream(private val pen: WindowPenPresence = WindowStylusSignals.pen) {
    var active = false
        private set

    /** Before the canvas handles [event]. */
    fun onEvent(event: MotionEvent, besideAnotherPage: Boolean, ofPen: Boolean) {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            active = besideAnotherPage && !ofPen && pen.ownsFinger(event.eventTime)
        }
    }

    /** After the canvas has handled [event]: its end is still part of the stream. */
    fun afterEvent(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) active = false
    }
}
