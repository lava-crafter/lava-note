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
import androidx.compose.runtime.remember
import kotlinx.coroutines.CoroutineScope
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.pdf.CanvasPdfImportController
import com.lavacrafter.notes.canvas.selection.ImageSelectionController
import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.canvas.selection.SelectionSessionController
import com.lavacrafter.notes.canvas.tools.CanvasBrushController
import com.lavacrafter.notes.canvas.tools.rememberCanvasBrushState
import com.lavacrafter.notes.canvas.math.rememberCanvasMathState
import com.lavacrafter.notes.canvas.tools.CanvasBrushState
import com.lavacrafter.notes.canvas.math.CanvasMathState
import com.lavacrafter.notes.StrokeSelectionState

@Composable
internal fun rememberCanvasSession(
    noteId: Long,
    contentRepository: DocumentSource,
    appPreferences: AppPreferences,
    strokeManager: StrokeManager,
    canvasConfig: CanvasConfig,
    scope: CoroutineScope,
): CanvasSession {
    val documentState = rememberCanvasDocumentState(noteId)
    val brushState = rememberCanvasBrushState(noteId)
    val mathState = rememberCanvasMathState(noteId)
    val selectionController = remember(noteId) { SelectionController() }
    val strokeSelectionState = remember(noteId) { StrokeSelectionState() }
    val historyController = remember(noteId, documentState.drawingData, documentState.imageObjects) {
        CanvasHistoryController(
            drawingData = documentState.drawingData,
            imageObjects = documentState.imageObjects,
        )
    }
    val brushController = remember(noteId, appPreferences, brushState) {
        CanvasBrushController(state = brushState, appPreferences = appPreferences)
    }
    val pdfImportController = remember(noteId, contentRepository, scope) {
        CanvasPdfImportController(
            noteId = noteId,
            contentRepository = contentRepository,
            scope = scope,
        )
    }
    val imageSelectionController = remember(noteId, documentState.imageObjects) {
        ImageSelectionController(imageObjects = documentState.imageObjects)
    }
    val selectionSessionController = remember(noteId, documentState.drawingData, selectionController, strokeSelectionState, historyController) {
        SelectionSessionController(
            drawingData = documentState.drawingData,
            selectionController = selectionController,
            strokeSelectionState = strokeSelectionState,
            historyController = historyController,
        )
    }
    return CanvasSession(
        documentState = documentState,
        brushState = brushState,
        mathState = mathState,
        selectionController = selectionController,
        strokeSelectionState = strokeSelectionState,
        historyController = historyController,
        imageSelectionController = imageSelectionController,
        selectionSessionController = selectionSessionController,
        brushController = brushController,
        pdfImportController = pdfImportController,
    )
}
