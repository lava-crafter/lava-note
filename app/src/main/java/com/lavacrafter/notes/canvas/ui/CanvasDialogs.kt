// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.res.stringResource
import com.lavacrafter.notes.NotePdfExportOptions
import com.lavacrafter.notes.PdfExportScreen
import com.lavacrafter.notes.PdfImportDialog
import com.lavacrafter.notes.PdfImportInsertionPoint
import com.lavacrafter.notes.PdfImportPreviewScreen
import com.lavacrafter.notes.app.PdfImportPreviewUiState
import com.lavacrafter.notes.app.PdfImportPreviewViewModel
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout

@Composable
internal fun BoxScope.CanvasDialogs(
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
    mathWidgets: List<MathWidget>,
    noteContentFileStore: NoteContentFileStore?,
    mathRenderConfig: MathRenderConfig,
    pdfExportInFlight: Boolean,
    onDismissPdfExportScreen: () -> Unit,
    onConfirmPdfExport: (String, NotePdfExportOptions) -> Unit,
    pdfImportErrorMessage: String?,
    onDismissPdfImportError: () -> Unit,
    pdfImportPreview: PdfImportPreviewViewModel,
    pdfImportInFlight: Boolean,
    onImportPdfPages: () -> Unit,
    imageImportErrorMessage: String?,
    onDismissImageImportError: () -> Unit,
    pdfExportErrorMessage: String?,
    onDismissPdfExportError: () -> Unit,
) {
    if (showPdfImportDialog) {
        PdfImportDialog(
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
                mathWidgets = mathWidgets,
                pageLayout = exportPageLayout,
                canvasConfig = canvasConfig,
                pageContents = pageContents,
                imageObjects = imageObjects,
                noteContentFileStore = noteContentFileStore,
                mathRenderConfig = mathRenderConfig,
                exporting = pdfExportInFlight,
                onDismiss = onDismissPdfExportScreen,
                onConfirm = onConfirmPdfExport,
            )
        }
    }

    val pdfImportPreviewState by pdfImportPreview.state.collectAsState()
    if (pdfImportPreviewState != PdfImportPreviewUiState.Idle) {
        PdfImportPreviewScreen(
            state = pdfImportPreviewState,
            importing = pdfImportInFlight,
            onTogglePage = pdfImportPreview::toggle,
            onSelectAll = pdfImportPreview::selectAll,
            onSelectNone = pdfImportPreview::selectNone,
            onImport = onImportPdfPages,
            onSkip = pdfImportPreview::skip,
            onCancel = pdfImportPreview::cancelAll,
        )
    }

    if (pdfImportErrorMessage != null) {
        AlertDialog(
            onDismissRequest = onDismissPdfImportError,
            title = { Text(text = stringResource(com.lavacrafter.notes.R.string.canvas_pdf_import_failed)) },
            text = { Text(text = pdfImportErrorMessage) },
            confirmButton = {
                TextButton(onClick = onDismissPdfImportError) {
                    Text(text = stringResource(com.lavacrafter.notes.R.string.canvas_ok))
                }
            },
        )
    }

    if (imageImportErrorMessage != null) {
        AlertDialog(
            onDismissRequest = onDismissImageImportError,
            title = { Text(text = stringResource(com.lavacrafter.notes.R.string.canvas_image_import_failed)) },
            text = { Text(text = imageImportErrorMessage) },
            confirmButton = {
                TextButton(onClick = onDismissImageImportError) {
                    Text(text = stringResource(com.lavacrafter.notes.R.string.canvas_ok))
                }
            },
        )
    }

    if (pdfExportErrorMessage != null) {
        AlertDialog(
            onDismissRequest = onDismissPdfExportError,
            title = { Text(text = stringResource(com.lavacrafter.notes.R.string.canvas_pdf_export_failed)) },
            text = { Text(text = pdfExportErrorMessage) },
            confirmButton = {
                TextButton(onClick = onDismissPdfExportError) {
                    Text(text = stringResource(com.lavacrafter.notes.R.string.canvas_ok))
                }
            },
        )
    }

}
