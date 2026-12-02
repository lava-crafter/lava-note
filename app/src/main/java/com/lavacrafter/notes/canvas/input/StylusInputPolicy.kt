// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.input.pointer.PointerType

internal object StylusInputPolicy {
    fun isStylusLike(toolType: Int): Boolean {
        return toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER
    }

    fun isStylusLike(
        event: MotionEvent,
        pointerIndex: Int,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
    ): Boolean {
        if (pointerIndex !in 0 until event.pointerCount) {
            return false
        }
        return isStylusLike(event.getToolType(pointerIndex)) ||
            event.isFromSource(InputDevice.SOURCE_STYLUS) ||
            isSamsungSpenLike(event)
    }

    fun isStylusLike(pointerType: PointerType): Boolean {
        return pointerType == PointerType.Stylus || pointerType == PointerType.Eraser
    }
}
