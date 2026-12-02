// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.view.MotionEvent
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Window-level stylus signals for canvases (Phase 10 W2, record §3.4 mechanism 2).
 *
 * A canvas sees hover only through its ink view. When the pen hovers over the canvas and then
 * taps a toolbar button, the window receives HOVER_EXIT but the ink view does not, so the canvas
 * kept treating the pen as present and swallowed fingers. The activity forwards the few events
 * that end hover here; listeners may only clear presence, never set it.
 */
internal object WindowStylusSignals {
    private val listeners = CopyOnWriteArrayList<(MotionEvent) -> Unit>()

    fun addListener(listener: (MotionEvent) -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: (MotionEvent) -> Unit) {
        listeners -= listener
    }

    /** Called by the activity before its own dispatch; ignores every action that cannot end hover. */
    fun dispatch(event: MotionEvent) {
        if (!endsHover(event.actionMasked) || listeners.isEmpty()) return
        listeners.forEach { it(event) }
    }

    fun endsHover(actionMasked: Int): Boolean =
        actionMasked == MotionEvent.ACTION_HOVER_EXIT ||
            actionMasked == MotionEvent.ACTION_DOWN ||
            actionMasked == MotionEvent.ACTION_POINTER_DOWN
}
