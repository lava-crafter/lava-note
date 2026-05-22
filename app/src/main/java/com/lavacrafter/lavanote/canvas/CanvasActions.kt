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
import androidx.compose.ui.geometry.Rect
import com.lavacrafter.notes.NotePdfExportOptions
import com.lavacrafter.notes.PdfImportInsertionPoint
import com.lavacrafter.notes.canvas.pdf.CanvasPdfExportController
import com.lavacrafter.notes.math.MathEditorRequest
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.shape.ShapeToolMode
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig
import com.lavacrafter.notes.ui.toolbar.ToolbarPosition

internal data class CanvasToolbarActions(
    val onToolbarPositionChanged: (ToolbarPosition) -> Unit,
    val onToolbarBoundsChanged: (Rect?) -> Unit,
    val onActiveMenuToolChange: (ToolType?) -> Unit,
    val onSelectedToolTypeChange: (ToolType) -> Unit,
    val onShapesModeEnabled: () -> Unit,
    val onSelectedPenPresetIdChange: (com.lavacrafter.notes.canvas.tools.BrushPresetId) -> Unit,
    val onSelectedHighlighterPresetIdChange: (com.lavacrafter.notes.canvas.tools.BrushPresetId) -> Unit,
    val onEraserSizeChange: (Float) -> Unit,
    val onUndo: () -> Unit,
    val onRedo: () -> Unit,
    val onAddPage: () -> Unit,
)

internal data class CanvasImportExportActions(
    val onOpenPdfImport: () -> Unit,
    val onChoosePdfImport: () -> Unit,
    val onImportImage: () -> Unit,
    val onImportImageError: (String) -> Unit,
    val onOpenPdfExport: () -> Unit,
    val onConfirmPdfExport: (String, NotePdfExportOptions) -> Unit,
)

internal data class CanvasMathActions(
    val onNavigateToMathPage: () -> Unit,
    val onOpenMathEditor: (com.lavacrafter.notes.math.MathEditorOperation) -> Unit,
    val onSelectedShapeModeChange: (ShapeToolMode) -> Unit,
    val onFlushPendingShapeStrokesForModeChange: () -> Unit,
    val onDismissMathEditor: () -> Unit,
    val onMathEditorRequestChange: (MathEditorRequest) -> Unit,
    val onCreateMathWidgets: (List<MathWidget>) -> Unit,
    val onRenameSelectedWidget: (String?) -> Unit,
)

internal data class CanvasDialogActions(
    val onPdfImportInsertionPointChange: (PdfImportInsertionPoint) -> Unit,
    val onDismissPdfImportDialog: () -> Unit,
    val onDismissPdfExportScreen: () -> Unit,
    val onDismissPdfImportError: () -> Unit,
    val onDismissImageImportError: () -> Unit,
    val onDismissPdfExportError: () -> Unit,
)

internal data class CanvasController(
    val toolbarActions: CanvasToolbarActions,
    val importExportActions: CanvasImportExportActions,
    val mathActions: CanvasMathActions,
    val dialogActions: CanvasDialogActions,
)

@Composable
internal fun rememberCanvasController(
    toolbarActions: CanvasToolbarActions,
    importExportActions: CanvasImportExportActions,
    mathActions: CanvasMathActions,
    dialogActions: CanvasDialogActions,
): CanvasController {
    return remember(toolbarActions, importExportActions, mathActions, dialogActions) {
        CanvasController(
            toolbarActions = toolbarActions,
            importExportActions = importExportActions,
            mathActions = mathActions,
            dialogActions = dialogActions,
        )
    }
}

internal fun rememberCanvasToolbarActions(
    toolbarConfig: ToolbarLayoutConfig,
    onToolbarConfigChange: (ToolbarLayoutConfig) -> Unit,
    onToolbarBoundsChange: (Rect?) -> Unit,
    onActiveMenuToolChange: (ToolType?) -> Unit,
    onSelectedToolTypeChange: (ToolType) -> Unit,
    onShapesModeEnabled: () -> Unit,
    onSelectedPenPresetIdChange: (com.lavacrafter.notes.canvas.tools.BrushPresetId) -> Unit,
    onSelectedHighlighterPresetIdChange: (com.lavacrafter.notes.canvas.tools.BrushPresetId) -> Unit,
    onEraserSizeChange: (Float) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onAddPage: () -> Unit,
): CanvasToolbarActions {
    return CanvasToolbarActions(
        onToolbarPositionChanged = { newPos -> onToolbarConfigChange(toolbarConfig.copy(position = newPos)) },
        onToolbarBoundsChanged = onToolbarBoundsChange,
        onActiveMenuToolChange = onActiveMenuToolChange,
        onSelectedToolTypeChange = onSelectedToolTypeChange,
        onShapesModeEnabled = onShapesModeEnabled,
        onSelectedPenPresetIdChange = onSelectedPenPresetIdChange,
        onSelectedHighlighterPresetIdChange = onSelectedHighlighterPresetIdChange,
        onEraserSizeChange = onEraserSizeChange,
        onUndo = onUndo,
        onRedo = onRedo,
        onAddPage = onAddPage,
    )
}

internal fun rememberCanvasImportExportActions(
    currentPageIndex: Int,
    pageCount: Int,
    pageLayoutProvider: () -> PageLayout?,
    pdfImport: PdfImportDialogState,
    imageImport: ImageImportDialogState,
    pdfExport: PdfExportDialogState,
    pdfImportLauncher: (Array<String>) -> Unit,
    imageImportLauncher: (Array<String>) -> Unit,
    pdfExportController: CanvasPdfExportController,
    setPendingPdfExportOptions: (NotePdfExportOptions?) -> Unit,
    launchPdfExport: (String) -> Unit,
): CanvasImportExportActions {
    return CanvasImportExportActions(
        onOpenPdfImport = {
            pdfImport.insertionPoint = PdfImportInsertionPoint.AFTER_CURRENT_PAGE
            pdfImport.anchorPageIndex = currentPageIndex
            pdfImport.anchorPageCount = pageCount
            pdfImport.showDialog = true
        },
        onChoosePdfImport = {
            pdfImport.showDialog = false
            pdfImport.errorMessage = null
            pdfImportLauncher(arrayOf("application/pdf"))
        },
        onImportImage = {
            val targetPageSpec = pageLayoutProvider()?.pageSpec(currentPageIndex)
            if (targetPageSpec == null) {
                imageImport.errorMessage = "Unable to resolve current page."
            } else {
                imageImport.anchorPageIndex = targetPageSpec.index
                imageImport.anchorPageWidth = targetPageSpec.widthPx
                imageImport.anchorPageHeight = targetPageSpec.heightPx
                imageImportLauncher(arrayOf("image/*"))
            }
        },
        onImportImageError = { imageImport.errorMessage = it },
        onOpenPdfExport = {
            pdfExportController.openExportScreen(
                isExportInFlight = pdfExport.inFlight,
                onReady = { fileName ->
                    pdfExport.defaultFileName = fileName
                    pdfExport.showExportScreen = true
                },
            )
        },
        onConfirmPdfExport = { fileName, options ->
            pdfExportController.requestExportWithFilePicker(
                isExportInFlight = pdfExport.inFlight,
                fileName = fileName,
                options = options,
                setPendingOptions = setPendingPdfExportOptions,
                launchFilePicker = launchPdfExport,
            )
        },
    )
}

internal fun rememberCanvasMathActions(
    onNavigateToMathPage: () -> Unit,
    onOpenMathEditor: (com.lavacrafter.notes.math.MathEditorOperation) -> Unit,
    onSelectedShapeModeChange: (ShapeToolMode) -> Unit,
    onFlushPendingShapeStrokesForModeChange: () -> Unit,
    onDismissMathEditor: () -> Unit,
    onMathEditorRequestChange: (MathEditorRequest) -> Unit,
    onCreateMathWidgets: (List<MathWidget>) -> Unit,
    onRenameSelectedWidget: (String?) -> Unit,
): CanvasMathActions {
    return CanvasMathActions(
        onNavigateToMathPage = onNavigateToMathPage,
        onOpenMathEditor = onOpenMathEditor,
        onSelectedShapeModeChange = onSelectedShapeModeChange,
        onFlushPendingShapeStrokesForModeChange = onFlushPendingShapeStrokesForModeChange,
        onDismissMathEditor = onDismissMathEditor,
        onMathEditorRequestChange = onMathEditorRequestChange,
        onCreateMathWidgets = onCreateMathWidgets,
        onRenameSelectedWidget = onRenameSelectedWidget,
    )
}

internal fun rememberCanvasDialogActions(
    onPdfImportInsertionPointChange: (PdfImportInsertionPoint) -> Unit,
    onDismissPdfImportDialog: () -> Unit,
    onDismissPdfExportScreen: () -> Unit,
    onDismissPdfImportError: () -> Unit,
    onDismissImageImportError: () -> Unit,
    onDismissPdfExportError: () -> Unit,
): CanvasDialogActions {
    return CanvasDialogActions(
        onPdfImportInsertionPointChange = onPdfImportInsertionPointChange,
        onDismissPdfImportDialog = onDismissPdfImportDialog,
        onDismissPdfExportScreen = onDismissPdfExportScreen,
        onDismissPdfImportError = onDismissPdfImportError,
        onDismissImageImportError = onDismissImageImportError,
        onDismissPdfExportError = onDismissPdfExportError,
    )
}
