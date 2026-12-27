// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.view.MotionEvent
import com.lavacrafter.notes.manager.isSamsungSpenLike
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Window-level stylus signals for canvases.
 *
 * A canvas sees hover only through its ink view. When the pen hovers over the canvas and then
 * taps a toolbar button, the window receives HOVER_EXIT but the ink view does not, so the canvas
 * kept treating the pen as present and swallowed fingers. The activity forwards the few events
 * that end hover here; listeners may only clear presence, never set it.
 *
 * A page without an ink view gets no pen events of the canvas beside it, so [addPenListener] gives
 * it everything that the pen does in the window.
 */
internal object WindowStylusSignals {
    private val listeners = CopyOnWriteArrayList<(MotionEvent) -> Unit>()

    fun addListener(listener: (MotionEvent) -> Unit) {
        listeners += listener
    }

    private val penListeners = CopyOnWriteArrayList<(MotionEvent) -> Unit>()

    /** [listener] gets every touch and hover event of the window whose acting contact is a pen. */
    fun addPenListener(listener: (MotionEvent) -> Unit) {
        penListeners += listener
    }

    fun removePenListener(listener: (MotionEvent) -> Unit) {
        penListeners -= listener
    }

    fun removeListener(listener: (MotionEvent) -> Unit) {
        listeners -= listener
    }

    /** Called by the activity before its own dispatch. Canvases do not get an action that cannot end hover. */
    fun dispatch(event: MotionEvent) {
        // Fingers have a stream of their own, with the same pointer ids: its end is not the pen's.
        if (penListeners.isNotEmpty() && StylusInputPolicy.isStylusLike(event, event.actionIndex, ::isSamsungSpenLike)) penListeners.forEach { it(event) }
        if (!endsHover(event.actionMasked) || listeners.isEmpty()) return
        listeners.forEach { it(event) }
    }

    fun endsHover(actionMasked: Int): Boolean =
        actionMasked == MotionEvent.ACTION_HOVER_EXIT ||
            actionMasked == MotionEvent.ACTION_DOWN ||
            actionMasked == MotionEvent.ACTION_POINTER_DOWN
}
