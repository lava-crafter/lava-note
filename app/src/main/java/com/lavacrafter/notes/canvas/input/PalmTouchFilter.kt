// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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
