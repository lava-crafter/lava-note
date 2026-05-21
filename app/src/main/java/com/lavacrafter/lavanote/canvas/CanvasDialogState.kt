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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import com.lavacrafter.notes.PdfImportInsertionPoint
import com.lavacrafter.notes.canvas.math.CanvasMathState
import com.lavacrafter.notes.canvas.pdf.defaultPdfExportFileName
import com.lavacrafter.notes.canvas.ui.CanvasDialogsUiState
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout

@Stable
internal class CanvasDialogState(
    showPdfImportDialogState: androidx.compose.runtime.MutableState<Boolean>,
    pdfImportInsertionPointState: androidx.compose.runtime.MutableState<PdfImportInsertionPoint>,
    pdfImportErrorMessageState: androidx.compose.runtime.MutableState<String?>,
    pdfImportInFlightState: androidx.compose.runtime.MutableState<Boolean>,
    pdfImportRefreshTokenState: androidx.compose.runtime.MutableIntState,
    pdfImportAnchorPageIndexState: androidx.compose.runtime.MutableIntState,
    pdfImportAnchorPageCountState: androidx.compose.runtime.MutableIntState,
    imageImportErrorMessageState: androidx.compose.runtime.MutableState<String?>,
    imageImportInFlightState: androidx.compose.runtime.MutableState<Boolean>,
    imageImportAnchorPageIndexState: androidx.compose.runtime.MutableIntState,
    imageImportAnchorPageWidthState: androidx.compose.runtime.MutableState<Float>,
    imageImportAnchorPageHeightState: androidx.compose.runtime.MutableState<Float>,
    pdfExportErrorMessageState: androidx.compose.runtime.MutableState<String?>,
    pdfExportInFlightState: androidx.compose.runtime.MutableState<Boolean>,
    showPdfExportScreenState: androidx.compose.runtime.MutableState<Boolean>,
    pdfExportDefaultFileNameState: androidx.compose.runtime.MutableState<String>,
) {
    var showPdfImportDialog by showPdfImportDialogState
    var pdfImportInsertionPoint by pdfImportInsertionPointState
    var pdfImportErrorMessage by pdfImportErrorMessageState
    var pdfImportInFlight by pdfImportInFlightState
    var pdfImportRefreshToken by pdfImportRefreshTokenState
    var pdfImportAnchorPageIndex by pdfImportAnchorPageIndexState
    var pdfImportAnchorPageCount by pdfImportAnchorPageCountState
    var imageImportErrorMessage by imageImportErrorMessageState
    var imageImportInFlight by imageImportInFlightState
    var imageImportAnchorPageIndex by imageImportAnchorPageIndexState
    var imageImportAnchorPageWidth by imageImportAnchorPageWidthState
    var imageImportAnchorPageHeight by imageImportAnchorPageHeightState
    var pdfExportErrorMessage by pdfExportErrorMessageState
    var pdfExportInFlight by pdfExportInFlightState
    var showPdfExportScreen by showPdfExportScreenState
    var pdfExportDefaultFileName by pdfExportDefaultFileNameState

    fun toCanvasDialogsUiState(
        noteId: Long,
        pageLayout: PageLayout?,
        drawingData: DrawingData,
        canvasConfig: CanvasConfig,
        pageContents: List<PageContentData>,
        imageObjects: List<ImageObjectData>,
        noteContentFileStore: NoteContentFileStore?,
        mathState: CanvasMathState,
        currentMathPageWidgets: List<MathWidget>,
    ): CanvasDialogsUiState {
        return CanvasDialogsUiState(
            pageLayout = pageLayout,
            noteId = noteId,
            pdfExportDefaultFileName = pdfExportDefaultFileName,
            drawingData = drawingData,
            canvasConfig = canvasConfig,
            pageContents = pageContents,
            imageObjects = imageObjects,
            noteContentFileStore = noteContentFileStore,
            pdfExportInFlight = pdfExportInFlight,
            pdfImportAnchorPageIndex = pdfImportAnchorPageIndex,
            pdfImportAnchorPageCount = pdfImportAnchorPageCount,
            pdfImportInsertionPoint = pdfImportInsertionPoint,
            showPdfImportDialog = showPdfImportDialog,
            showPdfExportScreen = showPdfExportScreen,
            pdfImportErrorMessage = pdfImportErrorMessage,
            imageImportErrorMessage = imageImportErrorMessage,
            pdfExportErrorMessage = pdfExportErrorMessage,
            showMathEditor = mathState.showMathEditor,
            mathEditorRequest = mathState.mathEditorRequest,
            currentMathPageWidgets = currentMathPageWidgets,
            activeMathPageIndex = mathState.activeMathPageIndex,
        )
    }
}

@Composable
internal fun rememberCanvasDialogState(noteId: Long): CanvasDialogState {
    val showPdfImportDialogState = rememberSaveable(noteId) { mutableStateOf(false) }
    val pdfImportInsertionPointState = rememberSaveable(noteId) {
        mutableStateOf(PdfImportInsertionPoint.AFTER_CURRENT_PAGE)
    }
    val pdfImportErrorMessageState = rememberSaveable(noteId) { mutableStateOf<String?>(null) }
    val pdfImportInFlightState = rememberSaveable(noteId) { mutableStateOf(false) }
    val pdfImportRefreshTokenState = rememberSaveable(noteId) { mutableIntStateOf(0) }
    val pdfImportAnchorPageIndexState = rememberSaveable(noteId) { mutableIntStateOf(0) }
    val pdfImportAnchorPageCountState = rememberSaveable(noteId) { mutableIntStateOf(0) }
    val imageImportErrorMessageState = rememberSaveable(noteId) { mutableStateOf<String?>(null) }
    val imageImportInFlightState = rememberSaveable(noteId) { mutableStateOf(false) }
    val imageImportAnchorPageIndexState = rememberSaveable(noteId) { mutableIntStateOf(0) }
    val imageImportAnchorPageWidthState = rememberSaveable(noteId) { mutableStateOf(0f) }
    val imageImportAnchorPageHeightState = rememberSaveable(noteId) { mutableStateOf(0f) }
    val pdfExportErrorMessageState = rememberSaveable(noteId) { mutableStateOf<String?>(null) }
    val pdfExportInFlightState = rememberSaveable(noteId) { mutableStateOf(false) }
    val showPdfExportScreenState = rememberSaveable(noteId) { mutableStateOf(false) }
    val pdfExportDefaultFileNameState = rememberSaveable(noteId) {
        mutableStateOf(defaultPdfExportFileName(null))
    }

    return remember(noteId) {
        CanvasDialogState(
            showPdfImportDialogState = showPdfImportDialogState,
            pdfImportInsertionPointState = pdfImportInsertionPointState,
            pdfImportErrorMessageState = pdfImportErrorMessageState,
            pdfImportInFlightState = pdfImportInFlightState,
            pdfImportRefreshTokenState = pdfImportRefreshTokenState,
            pdfImportAnchorPageIndexState = pdfImportAnchorPageIndexState,
            pdfImportAnchorPageCountState = pdfImportAnchorPageCountState,
            imageImportErrorMessageState = imageImportErrorMessageState,
            imageImportInFlightState = imageImportInFlightState,
            imageImportAnchorPageIndexState = imageImportAnchorPageIndexState,
            imageImportAnchorPageWidthState = imageImportAnchorPageWidthState,
            imageImportAnchorPageHeightState = imageImportAnchorPageHeightState,
            pdfExportErrorMessageState = pdfExportErrorMessageState,
            pdfExportInFlightState = pdfExportInFlightState,
            showPdfExportScreenState = showPdfExportScreenState,
            pdfExportDefaultFileNameState = pdfExportDefaultFileNameState,
        )
    }
}
