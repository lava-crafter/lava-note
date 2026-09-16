package com.lavacrafter.notes.canvas.input

/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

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
