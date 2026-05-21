package com.lavacrafter.notes.canvas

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

import android.graphics.Matrix
import android.graphics.RectF
import android.util.Size
import android.view.GestureDetector
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.ink.authoring.InProgressStrokeId
import com.lavacrafter.notes.NotePdfExportOptions
import com.lavacrafter.notes.StrokeSelectionState
import com.lavacrafter.notes.canvas.tools.BrushPresetId
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.manager.StrokePredictionSession
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.shape.ShapeToolMode
import kotlinx.coroutines.Job

@Stable
internal class CanvasUiState(
    initialSavedCanvasPageHeight: Float?,
) {
    var loadVersion by mutableStateOf(0)
    var appliedLoadVersion by mutableStateOf(-1)

    var selectionMenuVisible by mutableStateOf(false)
    var selectionMenuAnchor by mutableStateOf<Offset?>(null)

    var scale by mutableStateOf(-1f)
    var offsetX by mutableStateOf(0f)
    var offsetY by mutableStateOf(0f)
    var isTransforming by mutableStateOf(false)

    var activeMenuTool by mutableStateOf<ToolType?>(null)
    var shapesModeEnabled by mutableStateOf(false)
    var sidebarVisible by mutableStateOf(false)

    var inProgressStrokeId by mutableStateOf<Int?>(null)
    var inProgressInkId by mutableStateOf<InProgressStrokeId?>(null)
    var activePredictionSession by mutableStateOf<StrokePredictionSession?>(null)
    var activePointerId by mutableStateOf(-1)
    var activeStrokePageIndex by mutableStateOf<Int?>(null)
    var activeStrokePageBounds by mutableStateOf<RectF?>(null)
    var inProgressStrokeClipBounds by mutableStateOf<RectF?>(null)
    var activeStrokeEventToDocumentMatrix by mutableStateOf<Matrix?>(null)
    var touchNavigationActive by mutableStateOf(false)
    var touchNavigationCentroid by mutableStateOf<Offset?>(null)
    var touchNavigationSpan by mutableStateOf<Float?>(null)
    var touchNavigationPointerCount by mutableIntStateOf(0)
    var activeLassoPageIndex by mutableStateOf<Int?>(null)
    var inProgressOverlayVisible by mutableStateOf(false)

    var pendingShapeMode by mutableStateOf<ShapeToolMode?>(null)
    var pendingShapeBrush by mutableStateOf<Brush?>(null)
    var pendingShapePageIndex by mutableStateOf<Int?>(null)
    var pendingShapeRecognitionJob by mutableStateOf<Job?>(null)

    var activeMathPageIndex by mutableStateOf(0)
    var selectedMathWidgetIndex by mutableStateOf<Int?>(null)
    var selectedImageObjectId by mutableStateOf<Long?>(null)
    var imageTransformStartObject by mutableStateOf<ImageObjectData?>(null)
    var selectionOverlayLongPressDetector by mutableStateOf<GestureDetector?>(null)
    var savedCanvasPageHeight by mutableStateOf(initialSavedCanvasPageHeight)
    var viewportFlingJob by mutableStateOf<Job?>(null)

    var mathModeEnabled by mutableStateOf(false)
    var mathMenuVisible by mutableStateOf(false)
    var showMathEditor by mutableStateOf(false)
    var stylusPointPreviewPinned by mutableStateOf(false)
    var mathEditorOperation by mutableStateOf(MathEditorOperation.FUNCTION)
    var mathSelectionPreviewWidgetIndex by mutableStateOf<Int?>(null)

    var pendingPdfExportOptions by mutableStateOf<NotePdfExportOptions?>(null)
    var toolbarBoundsPx by mutableStateOf<Rect?>(null)
    var statusBarHeightPx by mutableStateOf(0f)

    var savedCanvasWidth by mutableStateOf<Float?>(null)
    var savedCanvasHeight by mutableStateOf<Float?>(null)

    var selectedToolType by mutableStateOf(ToolType.PEN)
    var selectedPenPresetId by mutableStateOf(BrushPresetId.PEN_1)
    var selectedHighlighterPresetId by mutableStateOf(BrushPresetId.HIGHLIGHTER_1)
    var selectedShapeMode by mutableStateOf(ShapeToolMode.AUTO)
    var brushSettingsLoaded by mutableStateOf(false)

    var cursorPosition by mutableStateOf<Offset?>(null)
    var isEraserActive by mutableStateOf(false)
    var initialViewportSet by mutableStateOf(false)
    var lastViewportSize by mutableStateOf<Size?>(null)
}

@Composable
internal fun rememberCanvasUiState(
    noteId: Long,
    initialSavedCanvasPageHeight: Float?,
): CanvasUiState {
    return remember(noteId) {
        CanvasUiState(initialSavedCanvasPageHeight = initialSavedCanvasPageHeight)
    }
}
