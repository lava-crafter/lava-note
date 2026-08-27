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

import android.graphics.Matrix
import android.graphics.RectF
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.ink.authoring.InProgressStrokeId
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePredictionSession
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import kotlinx.coroutines.Job

@Stable
internal class StrokeInputState(private val uiState: CanvasUiState) {
    var inProgressStrokeId: Int?
        get() = uiState.inProgressStrokeId
        set(value) { uiState.inProgressStrokeId = value }

    var inProgressInkId: InProgressStrokeId?
        get() = uiState.inProgressInkId
        set(value) { uiState.inProgressInkId = value }

    var activeStylusStroke: Boolean
        get() = uiState.activeStylusStroke
        set(value) { uiState.activeStylusStroke = value }

    var activePredictionSession: StrokePredictionSession?
        get() = uiState.activePredictionSession
        set(value) { uiState.activePredictionSession = value }

    var activePointerId: Int
        get() = uiState.activePointerId
        set(value) { uiState.activePointerId = value }

    var activeStrokePageIndex: Int?
        get() = uiState.activeStrokePageIndex
        set(value) { uiState.activeStrokePageIndex = value }

    var activeStrokePageBounds: RectF?
        get() = uiState.activeStrokePageBounds
        set(value) { uiState.activeStrokePageBounds = value }

    var activeStrokeCoordinateSpace: StrokeCoordinateSpace?
        get() = uiState.activeStrokeCoordinateSpace
        set(value) { uiState.activeStrokeCoordinateSpace = value }

    var activeStrokeInputBounds: RectF?
        get() = uiState.activeStrokeInputBounds
        set(value) { uiState.activeStrokeInputBounds = value }

    var inProgressStrokeClipBounds: RectF?
        get() = uiState.inProgressStrokeClipBounds
        set(value) { uiState.inProgressStrokeClipBounds = value }

    var activeStrokeEventToDocumentMatrix: Matrix?
        get() = uiState.activeStrokeEventToDocumentMatrix
        set(value) { uiState.activeStrokeEventToDocumentMatrix = value }

    var touchNavigationActive: Boolean
        get() = uiState.touchNavigationActive
        set(value) { uiState.touchNavigationActive = value }

    var touchNavigationCentroid: Offset?
        get() = uiState.touchNavigationCentroid
        set(value) { uiState.touchNavigationCentroid = value }

    var touchNavigationSpan: Float?
        get() = uiState.touchNavigationSpan
        set(value) { uiState.touchNavigationSpan = value }

    var touchNavigationPointerCount: Int
        get() = uiState.touchNavigationPointerCount
        set(value) { uiState.touchNavigationPointerCount = value }

    var inProgressOverlayVisible: Boolean
        get() = uiState.inProgressOverlayVisible
        set(value) { uiState.inProgressOverlayVisible = value }

    var cursorPosition: Offset?
        get() = uiState.cursorPosition
        set(value) { uiState.cursorPosition = value }

    var isEraserActive: Boolean
        get() = uiState.isEraserActive
        set(value) { uiState.isEraserActive = value }

    var viewportFlingJob: Job?
        get() = uiState.viewportFlingJob
        set(value) { uiState.viewportFlingJob = value }
}

@Composable
internal fun rememberStrokeInputState(noteId: Long, uiState: CanvasUiState): StrokeInputState {
    return remember(noteId, uiState) { StrokeInputState(uiState) }
}
