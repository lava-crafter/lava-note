package com.lavacrafter.notes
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


import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.math.MathWidget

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

data class SelectionOverlayState(
    val bounds: SelectionBounds? = null,
    val transform: SelectionTransform = SelectionTransform(),
    val previewBaseTransform: SelectionTransform? = null,
    val lassoPoints: List<Offset> = emptyList(),
    val previewVisible: Boolean = false,
    val displayScale: Float = 1f,
    val edgeResizeEnabled: Boolean = true,
)

class SelectionController {
    val lassoPoints = mutableListOf<Offset>()

    var selectionBounds: SelectionBounds? = null
    var transform: SelectionTransform = SelectionTransform()
    var mode: SelectionMode = SelectionMode.NONE
    var activeHandle: SelectionHandle = SelectionHandle.NONE
    var gestureStart: SelectionGestureStart? = null
    var edgeResizeEnabled: Boolean = true
        private set

    fun hasSelection(): Boolean {
        return selectionBounds != null
    }

    fun beginLasso() {
        mode = SelectionMode.LASSOING
        lassoPoints.clear()
        transform = SelectionTransform()
        activeHandle = SelectionHandle.NONE
        gestureStart = null
        edgeResizeEnabled = true
    }

    fun finishLasso() {
        if (mode == SelectionMode.LASSOING) {
            mode = SelectionMode.NONE
        }
    }

    fun setSelection(
        bounds: SelectionBounds?,
        selectionTransform: SelectionTransform = SelectionTransform(),
        edgeResizeEnabled: Boolean = true,
    ) {
        selectionBounds = bounds
        lassoPoints.clear()
        transform = if (bounds == null) SelectionTransform() else selectionTransform
        activeHandle = SelectionHandle.NONE
        gestureStart = null
        this.edgeResizeEnabled = bounds != null && edgeResizeEnabled
        mode = if (bounds == null) SelectionMode.NONE else SelectionMode.SELECTED
    }

    fun beginTransform(handle: SelectionHandle, pointerCanvas: Offset) {
        val bounds = selectionBounds ?: return
        if (handle == SelectionHandle.NONE || !hasSelection() || (!edgeResizeEnabled && handle.isEdgeResizeHandle())) {
            return
        }
        gestureStart = SelectionGestureStart(
            handle = handle,
            pointerCanvas = pointerCanvas,
            bounds = bounds,
            transform = transform
        )
        activeHandle = handle
        mode = SelectionMode.TRANSFORMING
    }

    fun cancelTransform() {
        val restoredTransform = gestureStart?.transform ?: SelectionTransform()
        gestureStart = null
        activeHandle = SelectionHandle.NONE
        transform = restoredTransform
        mode = if (hasSelection()) SelectionMode.SELECTED else SelectionMode.NONE
    }

    fun finishTransform() {
        gestureStart = null
        activeHandle = SelectionHandle.NONE
        transform = SelectionTransform()
        mode = if (hasSelection()) SelectionMode.SELECTED else SelectionMode.NONE
    }

    fun clearSelection() {
        lassoPoints.clear()
        selectionBounds = null
        transform = SelectionTransform()
        mode = SelectionMode.NONE
        activeHandle = SelectionHandle.NONE
        gestureStart = null
        edgeResizeEnabled = true
    }

    fun overlayState(previewVisible: Boolean, displayScale: Float): SelectionOverlayState {
        return SelectionOverlayState(
            bounds = selectionBounds,
            transform = transform,
            previewBaseTransform = gestureStart?.transform?.takeIf { previewVisible },
            lassoPoints = lassoPoints.toList(),
            previewVisible = previewVisible,
            displayScale = displayScale,
            edgeResizeEnabled = edgeResizeEnabled,
        )
    }
}

fun SelectionHandle.isEdgeResizeHandle(): Boolean = when (this) {
    SelectionHandle.TOP_CENTER,
    SelectionHandle.RIGHT_CENTER,
    SelectionHandle.BOTTOM_CENTER,
    SelectionHandle.LEFT_CENTER -> true
    else -> false
}

data class CanvasElementSelection(
    val strokeIds: Set<Int> = emptySet(),
    val imageObjectIds: Set<Long> = emptySet(),
    val mathWidgetIds: Set<Long> = emptySet(),
) {
    val isEmpty: Boolean get() = strokeIds.isEmpty() && imageObjectIds.isEmpty() && mathWidgetIds.isEmpty()
    val size: Int get() = strokeIds.size + imageObjectIds.size + mathWidgetIds.size
}

data class CanvasElementClipboardPayload(
    val strokes: List<StrokeData> = emptyList(),
    /** Image x/y are document coordinates while stored in this payload. */
    val images: List<ImageObjectData> = emptyList(),
    val mathWidgets: List<MathWidget> = emptyList(),
    val sourceBounds: SelectionBounds,
    val copiedAtMillis: Long,
)

class StrokeSelectionState {
    private val selectionRevisionState = mutableIntStateOf(0)
    private val clipboardElementsState = mutableStateOf<CanvasElementClipboardPayload?>(null)
    val selectedStrokeIds = linkedSetOf<Int>()
    val selectedImageObjectIds = linkedSetOf<Long>()
    val selectedMathWidgetIds = linkedSetOf<Long>()
    var clipboardStrokeData: List<StrokeData> = emptyList()
    private val clipboardImageObjectState = mutableStateOf<ImageObjectData?>(null)
    var clipboardImageObject: ImageObjectData?
        get() = clipboardImageObjectState.value
        set(value) { clipboardImageObjectState.value = value }
    var clipboardElements: CanvasElementClipboardPayload?
        get() = clipboardElementsState.value
        set(value) {
            clipboardElementsState.value = value
        }
    var clipboardCopiedAtMillis: Long = 0L

    fun hasSelectedStrokes(): Boolean {
        return selectedStrokeIds.isNotEmpty()
    }

    fun setSelectedStrokeIds(ids: Collection<Int>) {
        selectedStrokeIds.clear()
        selectedStrokeIds.addAll(ids)
        selectionRevisionState.intValue++
    }

    fun clearSelectedStrokes() {
        selectedStrokeIds.clear()
        selectionRevisionState.intValue++
    }

    fun setElementSelection(selection: CanvasElementSelection) {
        setSelectedStrokeIds(selection.strokeIds)
        selectedImageObjectIds.clear()
        selectedImageObjectIds.addAll(selection.imageObjectIds)
        selectedMathWidgetIds.clear()
        selectedMathWidgetIds.addAll(selection.mathWidgetIds)
        selectionRevisionState.intValue++
    }

    fun clearElementSelection() {
        selectedStrokeIds.clear()
        selectedImageObjectIds.clear()
        selectedMathWidgetIds.clear()
        selectionRevisionState.intValue++
    }

    fun elementSelection(): CanvasElementSelection = CanvasElementSelection(
        strokeIds = selectedStrokeIds.toSet(),
        imageObjectIds = selectedImageObjectIds.toSet(),
        mathWidgetIds = selectedMathWidgetIds.toSet(),
    )

    /** Reads observable selection state for Compose consumers. */
    fun observableElementSelection(): CanvasElementSelection {
        selectionRevisionState.intValue
        return elementSelection()
    }
}
