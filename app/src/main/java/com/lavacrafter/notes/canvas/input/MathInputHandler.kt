// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.math.MathTouchRouter
import com.lavacrafter.notes.math.MathWidgetPickTarget

internal class MathInputHandler(
    private val mathTouchRouter: MathTouchRouter,
) {
    var bubblePreviewEnabled: Boolean
        get() = mathTouchRouter.bubblePreviewEnabled
        set(value) {
            mathTouchRouter.bubblePreviewEnabled = value
        }

    var allowStylusDirectInteraction: Boolean
        get() = mathTouchRouter.allowStylusDirectInteraction
        set(value) {
            mathTouchRouter.allowStylusDirectInteraction = value
        }

    var allowRotationHandleInteraction: Boolean
        get() = mathTouchRouter.allowRotationHandleInteraction
        set(value) {
            mathTouchRouter.allowRotationHandleInteraction = value
        }

    fun pickTargetAt(point: Offset): MathWidgetPickTarget? {
        return mathTouchRouter.pickTargetAt(point)
    }

    fun pickSearchTargetAt(point: Offset): MathWidgetPickTarget? {
        return mathTouchRouter.pickSearchTargetAt(point)
    }

    fun onTouchEvent(event: MotionEvent): Boolean {
        return mathTouchRouter.onTouchEvent(event)
    }

    fun cancelInteraction() {
        mathTouchRouter.cancelInteraction()
    }
}
