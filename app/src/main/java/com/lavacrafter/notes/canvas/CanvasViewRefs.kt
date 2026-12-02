// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.ink.authoring.InProgressStrokesView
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
