package com.lavacrafter.notes.canvas.ui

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

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.lavacrafter.notes.canvas.input.stylusOnlyDialogProperties
import com.lavacrafter.notes.canvas.input.stylusOnlyInteractionGate
import com.lavacrafter.notes.NotePdfExportOptions
import com.lavacrafter.notes.PdfExportScreen
import com.lavacrafter.notes.PdfImportDialog
import com.lavacrafter.notes.PdfImportInsertionPoint
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.math.MathEditorDialog
import com.lavacrafter.notes.math.MathEditorRequest
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout

@Composable
internal fun BoxScope.CanvasDialogs(
    stylusOnlyInteractionEnabled: Boolean,
    showPdfImportDialog: Boolean,
    pdfImportAnchorPageIndex: Int,
    pdfImportAnchorPageCount: Int,
    pdfImportInsertionPoint: PdfImportInsertionPoint,
    onPdfImportInsertionPointChange: (PdfImportInsertionPoint) -> Unit,
    onDismissPdfImportDialog: () -> Unit,
    onChoosePdfImport: () -> Unit,
    showPdfExportScreen: Boolean,
    pageLayout: PageLayout?,
    noteId: Long,
    pdfExportDefaultFileName: String,
    drawingData: DrawingData,
    canvasConfig: CanvasConfig,
    pageContents: List<PageContentData>,
    imageObjects: List<ImageObjectData>,
    noteContentFileStore: NoteContentFileStore?,
    pdfExportInFlight: Boolean,
    onDismissPdfExportScreen: () -> Unit,
    onConfirmPdfExport: (String, NotePdfExportOptions) -> Unit,
    pdfImportErrorMessage: String?,
    onDismissPdfImportError: () -> Unit,
    imageImportErrorMessage: String?,
    onDismissImageImportError: () -> Unit,
    pdfExportErrorMessage: String?,
    onDismissPdfExportError: () -> Unit,
    showMathEditor: Boolean,
    mathEditorRequest: MathEditorRequest,
    currentMathPageWidgets: List<MathWidget>,
    activeMathPageIndex: Int,
    onDismissMathEditor: () -> Unit,
    onMathEditorRequestChange: (MathEditorRequest) -> Unit,
    onCreateMathWidgets: (List<MathWidget>) -> Unit,
    onRenameSelectedWidget: (String?) -> Unit,
) {
    if (showPdfImportDialog) {
        PdfImportDialog(
            stylusOnlyInteractionEnabled = stylusOnlyInteractionEnabled,
            currentPageIndex = pdfImportAnchorPageIndex,
            pageCount = pdfImportAnchorPageCount,
            selectedInsertionPoint = pdfImportInsertionPoint,
            onSelectedInsertionPointChange = onPdfImportInsertionPointChange,
            onDismissRequest = onDismissPdfImportDialog,
            onChoosePdf = onChoosePdfImport,
        )
    }

    if (showPdfExportScreen) {
        val exportPageLayout = pageLayout
        if (exportPageLayout != null) {
            PdfExportScreen(
                noteId = noteId,
                defaultFileName = pdfExportDefaultFileName,
                drawingData = drawingData,
                pageLayout = exportPageLayout,
                canvasConfig = canvasConfig,
                pageContents = pageContents,
                imageObjects = imageObjects,
                noteContentFileStore = noteContentFileStore,
                exporting = pdfExportInFlight,
                onDismiss = onDismissPdfExportScreen,
                onConfirm = onConfirmPdfExport,
            )
        }
    }

    if (pdfImportErrorMessage != null) {
        AlertDialog(
            onDismissRequest = onDismissPdfImportError,
            modifier = Modifier.stylusOnlyInteractionGate(stylusOnlyInteractionEnabled),
            properties = stylusOnlyDialogProperties(stylusOnlyInteractionEnabled),
            title = { Text(text = "PDF import failed") },
            text = { Text(text = pdfImportErrorMessage) },
            confirmButton = {
                TextButton(onClick = onDismissPdfImportError) {
                    Text(text = "OK")
                }
            },
        )
    }

    if (imageImportErrorMessage != null) {
        AlertDialog(
            onDismissRequest = onDismissImageImportError,
            modifier = Modifier.stylusOnlyInteractionGate(stylusOnlyInteractionEnabled),
            properties = stylusOnlyDialogProperties(stylusOnlyInteractionEnabled),
            title = { Text(text = "Image import failed") },
            text = { Text(text = imageImportErrorMessage) },
            confirmButton = {
                TextButton(onClick = onDismissImageImportError) {
                    Text(text = "OK")
                }
            },
        )
    }

    if (pdfExportErrorMessage != null) {
        AlertDialog(
            onDismissRequest = onDismissPdfExportError,
            modifier = Modifier.stylusOnlyInteractionGate(stylusOnlyInteractionEnabled),
            properties = stylusOnlyDialogProperties(stylusOnlyInteractionEnabled),
            title = { Text(text = "PDF export failed") },
            text = { Text(text = pdfExportErrorMessage) },
            confirmButton = {
                TextButton(onClick = onDismissPdfExportError) {
                    Text(text = "OK")
                }
            },
        )
    }

    if (showMathEditor) {
        MathEditorDialog(
            visible = showMathEditor,
            stylusOnlyInteractionEnabled = stylusOnlyInteractionEnabled,
            request = mathEditorRequest,
            widgets = currentMathPageWidgets,
            pageIndex = activeMathPageIndex,
            onDismiss = onDismissMathEditor,
            onRequestChange = onMathEditorRequestChange,
            onCreateWidgets = onCreateMathWidgets,
            onRenameSelectedWidget = onRenameSelectedWidget,
            modifier = Modifier.align(Alignment.TopStart),
        )
    }
}
