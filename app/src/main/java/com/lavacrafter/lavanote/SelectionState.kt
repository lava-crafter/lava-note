package com.lavacrafter.lavanote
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

import androidx.compose.ui.geometry.Offset
import com.lavacrafter.lavanote.data.StrokeData

enum class SelectionMode {
    NONE,
    LASSOING,
    SELECTED,
    TRANSFORMING
}

enum class SelectionHandle {
    NONE,
    MOVE,
    ROTATE,
    TOP_LEFT,
    TOP_CENTER,
    TOP_RIGHT,
    RIGHT_CENTER,
    BOTTOM_RIGHT,
    BOTTOM_CENTER,
    BOTTOM_LEFT,
    LEFT_CENTER
}

data class SelectionBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float
        get() = right - left

    val height: Float
        get() = bottom - top

    val centerX: Float
        get() = (left + right) * 0.5f

    val centerY: Float
        get() = (top + bottom) * 0.5f

    fun isValid(): Boolean = right > left && bottom > top
}

data class SelectionTransform(
    val translationX: Float = 0f,
    val translationY: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val rotationDegrees: Float = 0f
)

data class SelectionGestureStart(
    val handle: SelectionHandle,
    val pointerCanvas: Offset,
    val bounds: SelectionBounds,
    val transform: SelectionTransform
)

class SelectionController {
    val selectedStrokeIds = linkedSetOf<Int>()
    val lassoPoints = mutableListOf<Offset>()

    var selectionBounds: SelectionBounds? = null
    var transform: SelectionTransform = SelectionTransform()
    var mode: SelectionMode = SelectionMode.NONE
    var activeHandle: SelectionHandle = SelectionHandle.NONE
    var gestureStart: SelectionGestureStart? = null
    var clipboardStrokeData: List<StrokeData> = emptyList()

    fun hasSelection(): Boolean {
        return selectedStrokeIds.isNotEmpty() && selectionBounds != null
    }

    fun beginLasso() {
        mode = SelectionMode.LASSOING
        lassoPoints.clear()
        transform = SelectionTransform()
        activeHandle = SelectionHandle.NONE
        gestureStart = null
    }

    fun finishLasso() {
        if (mode == SelectionMode.LASSOING) {
            mode = SelectionMode.NONE
        }
    }

    fun setSelection(ids: Collection<Int>, bounds: SelectionBounds?) {
        selectedStrokeIds.clear()
        selectedStrokeIds.addAll(ids)
        selectionBounds = bounds
        lassoPoints.clear()
        transform = SelectionTransform()
        activeHandle = SelectionHandle.NONE
        gestureStart = null
        mode = if (selectedStrokeIds.isEmpty() || bounds == null) SelectionMode.NONE else SelectionMode.SELECTED
    }

    fun beginTransform(handle: SelectionHandle, pointerCanvas: Offset) {
        val bounds = selectionBounds ?: return
        if (handle == SelectionHandle.NONE || !hasSelection()) {
            return
        }
        gestureStart = SelectionGestureStart(
            handle = handle,
            pointerCanvas = pointerCanvas,
            bounds = bounds,
            transform = transform
        )
        activeHandle = handle
        transform = SelectionTransform()
        mode = SelectionMode.TRANSFORMING
    }

    fun cancelTransform() {
        gestureStart = null
        activeHandle = SelectionHandle.NONE
        transform = SelectionTransform()
        mode = if (hasSelection()) SelectionMode.SELECTED else SelectionMode.NONE
    }

    fun finishTransform() {
        gestureStart = null
        activeHandle = SelectionHandle.NONE
        transform = SelectionTransform()
        mode = if (hasSelection()) SelectionMode.SELECTED else SelectionMode.NONE
    }

    fun clearSelection() {
        selectedStrokeIds.clear()
        lassoPoints.clear()
        selectionBounds = null
        transform = SelectionTransform()
        mode = SelectionMode.NONE
        activeHandle = SelectionHandle.NONE
        gestureStart = null
    }
}
