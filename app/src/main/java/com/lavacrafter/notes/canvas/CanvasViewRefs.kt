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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.ink.authoring.InProgressStrokesView
import com.lavacrafter.notes.FinishedStrokeHandoffOverlayView
import com.lavacrafter.notes.HistoryCanvasView
import com.lavacrafter.notes.LowLatencyInProgressStrokesHost
import com.lavacrafter.notes.SelectionOverlayView
import com.lavacrafter.notes.math.MathOverlayView
import com.lavacrafter.notes.canvas.scene.CanvasDocumentContentView
import com.lavacrafter.notes.canvas.ui.CanvasPersistentLayerHost

@Stable
internal class CanvasViewRefs {
    val pageBackgroundCanvasViewRef = mutableStateOf<HistoryCanvasView?>(null)
    val historyCanvasViewRef = mutableStateOf<HistoryCanvasView?>(null)
    val finishedStrokeHandoffOverlayRef = mutableStateOf<FinishedStrokeHandoffOverlayView?>(null)
    val mathOverlayViewRef = mutableStateOf<MathOverlayView?>(null)
    val documentContentViewRef = mutableStateOf<CanvasDocumentContentView?>(null)
    val selectionOverlayViewRef = mutableStateOf<SelectionOverlayView?>(null)
    val inProgressViewRef = mutableStateOf<InProgressStrokesView?>(null)
    val lowLatencyHostRef = mutableStateOf<LowLatencyInProgressStrokesHost?>(null)
    val persistentLayerHostRef = mutableStateOf<CanvasPersistentLayerHost?>(null)
}

@Composable
internal fun rememberCanvasViewRefs(): CanvasViewRefs {
    return remember {
        CanvasViewRefs()
    }
}
