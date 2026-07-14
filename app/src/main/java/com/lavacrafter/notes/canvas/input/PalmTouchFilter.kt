package com.lavacrafter.notes.canvas.input

import android.view.MotionEvent
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInteropFilter

internal fun Modifier.consumePalmTouches(
    enabled: Boolean,
    isPalmTouchEvent: (MotionEvent) -> Boolean,
): Modifier {
    if (!enabled) {
        return this
    }
    return pointerInteropFilter { event -> isPalmTouchEvent(event) }
}
