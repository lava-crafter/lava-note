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

    fun clear() {
        hoverActive = false
        activeStylusPointerIds.clear()
    }

    private fun isStylusLike(event: MotionEvent, pointerIndex: Int): Boolean =
        StylusInputPolicy.isStylusLike(event, pointerIndex, isSamsungSpenLike)
}
