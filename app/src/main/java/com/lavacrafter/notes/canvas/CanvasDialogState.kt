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
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout

@Stable
internal class PdfImportDialogState(
    showDialogState: androidx.compose.runtime.MutableState<Boolean>,
    insertionPointState: androidx.compose.runtime.MutableState<PdfImportInsertionPoint>,
    errorMessageState: androidx.compose.runtime.MutableState<String?>,
    inFlightState: androidx.compose.runtime.MutableState<Boolean>,
    refreshTokenState: androidx.compose.runtime.MutableIntState,
    anchorPageIndexState: androidx.compose.runtime.MutableIntState,
    anchorPageCountState: androidx.compose.runtime.MutableIntState,
) {
    var showDialog by showDialogState
    var insertionPoint by insertionPointState
    var errorMessage by errorMessageState
    var inFlight by inFlightState
    var refreshToken by refreshTokenState
    var anchorPageIndex by anchorPageIndexState
    var anchorPageCount by anchorPageCountState
}

@Stable
internal class ImageImportDialogState(
    errorMessageState: androidx.compose.runtime.MutableState<String?>,
    inFlightState: androidx.compose.runtime.MutableState<Boolean>,
    anchorPageIndexState: androidx.compose.runtime.MutableIntState,
    anchorPageWidthState: androidx.compose.runtime.MutableState<Float>,
    anchorPageHeightState: androidx.compose.runtime.MutableState<Float>,
) {
    var errorMessage by errorMessageState
    var inFlight by inFlightState
    var anchorPageIndex by anchorPageIndexState
    var anchorPageWidth by anchorPageWidthState
    var anchorPageHeight by anchorPageHeightState
}

@Stable
internal class PdfExportDialogState(
    errorMessageState: androidx.compose.runtime.MutableState<String?>,
    inFlightState: androidx.compose.runtime.MutableState<Boolean>,
    showExportScreenState: androidx.compose.runtime.MutableState<Boolean>,
    defaultFileNameState: androidx.compose.runtime.MutableState<String>,
) {
    var errorMessage by errorMessageState
    var inFlight by inFlightState
    var showExportScreen by showExportScreenState
    var defaultFileName by defaultFileNameState
}

@Stable
internal class CanvasDialogState(
    val pdfImport: PdfImportDialogState,
    val imageImport: ImageImportDialogState,
    val pdfExport: PdfExportDialogState,
) {

    fun toCanvasDialogsUiState(
        noteId: Long,
        pageLayout: PageLayout?,
        drawingData: DrawingData,
        canvasConfig: CanvasConfig,
        pageContents: List<PageContentData>,
        imageObjects: List<ImageObjectData>,
        mathWidgets: List<MathWidget>,
        noteContentFileStore: NoteContentFileStore?,
        mathRenderConfig: MathRenderConfig,
        mathState: CanvasMathState,
        currentMathPageWidgets: List<MathWidget>,
    ): CanvasDialogsUiState {
        return CanvasDialogsUiState(
            pageLayout = pageLayout,
            noteId = noteId,
            pdfExportDefaultFileName = pdfExport.defaultFileName,
            drawingData = drawingData,
            canvasConfig = canvasConfig,
            pageContents = pageContents,
            imageObjects = imageObjects,
            mathWidgets = mathWidgets,
            noteContentFileStore = noteContentFileStore,
            mathRenderConfig = mathRenderConfig,
            pdfExportInFlight = pdfExport.inFlight,
            pdfImportAnchorPageIndex = pdfImport.anchorPageIndex,
            pdfImportAnchorPageCount = pdfImport.anchorPageCount,
            pdfImportInsertionPoint = pdfImport.insertionPoint,
            showPdfImportDialog = pdfImport.showDialog,
            showPdfExportScreen = pdfExport.showExportScreen,
            pdfImportErrorMessage = pdfImport.errorMessage,
            imageImportErrorMessage = imageImport.errorMessage,
            pdfExportErrorMessage = pdfExport.errorMessage,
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
            pdfImport = PdfImportDialogState(
                showDialogState = showPdfImportDialogState,
                insertionPointState = pdfImportInsertionPointState,
                errorMessageState = pdfImportErrorMessageState,
                inFlightState = pdfImportInFlightState,
                refreshTokenState = pdfImportRefreshTokenState,
                anchorPageIndexState = pdfImportAnchorPageIndexState,
                anchorPageCountState = pdfImportAnchorPageCountState,
            ),
            imageImport = ImageImportDialogState(
                errorMessageState = imageImportErrorMessageState,
                inFlightState = imageImportInFlightState,
                anchorPageIndexState = imageImportAnchorPageIndexState,
                anchorPageWidthState = imageImportAnchorPageWidthState,
                anchorPageHeightState = imageImportAnchorPageHeightState,
            ),
            pdfExport = PdfExportDialogState(
                errorMessageState = pdfExportErrorMessageState,
                inFlightState = pdfExportInFlightState,
                showExportScreenState = showPdfExportScreenState,
                defaultFileNameState = pdfExportDefaultFileNameState,
            ),
        )
    }
}
