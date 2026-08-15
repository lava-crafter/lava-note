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
import com.lavacrafter.notes.canvas.CanvasController
import com.lavacrafter.notes.PdfImportInsertionPoint
import com.lavacrafter.notes.canvas.tools.BrushPresetId
import com.lavacrafter.notes.canvas.tools.BrushPresetState
import com.lavacrafter.notes.canvas.tools.CanvasBrushState
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.math.MathEditorRequest
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.shape.ShapeToolMode
import com.lavacrafter.notes.data.ToolbarDockPolicy
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig

internal data class CanvasToolbarUiState(
    val toolbarConfig: ToolbarLayoutConfig,
    val toolbarDockPolicy: ToolbarDockPolicy,
    val selectedToolType: ToolType,
    val activeMenuTool: ToolType?,
    val selectedPenPresetId: BrushPresetId,
    val selectedHighlighterPresetId: BrushPresetId,
    val penPreset1: BrushPresetState,
    val penPreset2: BrushPresetState,
    val pencilPreset: BrushPresetState,
    val highlighterPreset1: BrushPresetState,
    val highlighterPreset2: BrushPresetState,
    val eraserSize: Float,
    val interactionKey: Any?,
    val pdfImportInFlight: Boolean,
    val selectedShapeMode: ShapeToolMode,
    val regularShapeEnabled: Boolean,
    val imageImportInFlight: Boolean,
    val pdfExportInFlight: Boolean,
) {
    companion object {
        fun from(
            toolbarConfig: ToolbarLayoutConfig,
            toolbarDockPolicy: ToolbarDockPolicy,
            routeBindings: CanvasToolbarRouteBindings,
            brushState: CanvasBrushState,
            interactionKey: Any?,
            pdfImportInFlight: Boolean,
            imageImportInFlight: Boolean,
            pdfExportInFlight: Boolean,
        ): CanvasToolbarUiState {
            return CanvasToolbarUiState(
                toolbarConfig = toolbarConfig,
                toolbarDockPolicy = toolbarDockPolicy,
                selectedToolType = routeBindings.selectedToolType,
                activeMenuTool = routeBindings.activeMenuTool,
                selectedPenPresetId = routeBindings.selectedPenPresetId,
                selectedHighlighterPresetId = routeBindings.selectedHighlighterPresetId,
                penPreset1 = brushState.penPreset1,
                penPreset2 = brushState.penPreset2,
                pencilPreset = brushState.pencilPreset,
                highlighterPreset1 = brushState.highlighterPreset1,
                highlighterPreset2 = brushState.highlighterPreset2,
                eraserSize = routeBindings.eraserSize,
                interactionKey = interactionKey,
                pdfImportInFlight = pdfImportInFlight,
                selectedShapeMode = routeBindings.selectedShapeMode,
                regularShapeEnabled = routeBindings.regularShapeEnabled,
                imageImportInFlight = imageImportInFlight,
                pdfExportInFlight = pdfExportInFlight,
            )
        }
    }
}

internal data class CanvasDialogsUiState(
    val pageLayout: PageLayout?,
    val noteId: Long,
    val pdfExportDefaultFileName: String,
    val drawingData: DrawingData,
    val canvasConfig: CanvasConfig,
    val pageContents: List<PageContentData>,
    val imageObjects: List<ImageObjectData>,
    val mathWidgets: List<MathWidget>,
    val noteContentFileStore: NoteContentFileStore?,
    val pdfExportInFlight: Boolean,
    val pdfImportAnchorPageIndex: Int,
    val pdfImportAnchorPageCount: Int,
    val pdfImportInsertionPoint: PdfImportInsertionPoint,
    val showPdfImportDialog: Boolean,
    val showPdfExportScreen: Boolean,
    val pdfImportErrorMessage: String?,
    val imageImportErrorMessage: String?,
    val pdfExportErrorMessage: String?,
    val showMathEditor: Boolean,
    val mathEditorRequest: MathEditorRequest,
    val currentMathPageWidgets: List<MathWidget>,
    val activeMathPageIndex: Int,
)

@Composable
internal fun BoxScope.CanvasChromeLayer(
    controller: CanvasController,
    toolbarUiState: CanvasToolbarUiState,
    dialogsUiState: CanvasDialogsUiState,
) {
    CanvasToolbarLayer(
        toolbarConfig = toolbarUiState.toolbarConfig,
        toolbarDockPolicy = toolbarUiState.toolbarDockPolicy,
        onToolbarConfigChanged = controller.toolbarActions.onToolbarConfigChanged,
        onToolbarBoundsChanged = controller.toolbarActions.onToolbarBoundsChanged,
        selectedToolType = toolbarUiState.selectedToolType,
        activeMenuTool = toolbarUiState.activeMenuTool,
        onActiveMenuToolChange = controller.toolbarActions.onActiveMenuToolChange,
        onSelectedToolTypeChange = controller.toolbarActions.onSelectedToolTypeChange,
        onShapesModeEnabled = controller.toolbarActions.onShapesModeEnabled,
        selectedPenPresetId = toolbarUiState.selectedPenPresetId,
        onSelectedPenPresetIdChange = controller.toolbarActions.onSelectedPenPresetIdChange,
        selectedHighlighterPresetId = toolbarUiState.selectedHighlighterPresetId,
        onSelectedHighlighterPresetIdChange = controller.toolbarActions.onSelectedHighlighterPresetIdChange,
        penPreset1 = toolbarUiState.penPreset1,
        penPreset2 = toolbarUiState.penPreset2,
        pencilPreset = toolbarUiState.pencilPreset,
        highlighterPreset1 = toolbarUiState.highlighterPreset1,
        highlighterPreset2 = toolbarUiState.highlighterPreset2,
        eraserSize = toolbarUiState.eraserSize,
        interactionKey = toolbarUiState.interactionKey,
        onEraserSizeChange = controller.toolbarActions.onEraserSizeChange,
        pdfImportInFlight = toolbarUiState.pdfImportInFlight,
        onOpenPdfImport = controller.importExportActions.onOpenPdfImport,
        onNavigateToMathPage = controller.mathActions.onNavigateToMathPage,
        onOpenMathEditor = controller.mathActions.onOpenMathEditor,
        selectedShapeMode = toolbarUiState.selectedShapeMode,
        regularShapeEnabled = toolbarUiState.regularShapeEnabled,
        onSelectedShapeModeChange = controller.mathActions.onSelectedShapeModeChange,
        onRegularShapeEnabledChange = controller.mathActions.onRegularShapeEnabledChange,
        onFlushPendingShapeStrokesForModeChange = controller.mathActions.onFlushPendingShapeStrokesForModeChange,
        onUndo = controller.toolbarActions.onUndo,
        onRedo = controller.toolbarActions.onRedo,
        onAddPage = controller.toolbarActions.onAddPage,
        onEnterReading = controller.toolbarActions.onEnterReading,
        imageImportInFlight = toolbarUiState.imageImportInFlight,
        onImportImage = controller.importExportActions.onImportImage,
        pdfExportInFlight = toolbarUiState.pdfExportInFlight,
        onOpenPdfExport = controller.importExportActions.onOpenPdfExport,
    )

    CanvasDialogs(
        showPdfImportDialog = dialogsUiState.showPdfImportDialog,
        pdfImportAnchorPageIndex = dialogsUiState.pdfImportAnchorPageIndex,
        pdfImportAnchorPageCount = dialogsUiState.pdfImportAnchorPageCount,
        pdfImportInsertionPoint = dialogsUiState.pdfImportInsertionPoint,
        onPdfImportInsertionPointChange = controller.dialogActions.onPdfImportInsertionPointChange,
        onDismissPdfImportDialog = controller.dialogActions.onDismissPdfImportDialog,
        onChoosePdfImport = controller.importExportActions.onChoosePdfImport,
        showPdfExportScreen = dialogsUiState.showPdfExportScreen,
        pageLayout = dialogsUiState.pageLayout,
        noteId = dialogsUiState.noteId,
        pdfExportDefaultFileName = dialogsUiState.pdfExportDefaultFileName,
        drawingData = dialogsUiState.drawingData,
        canvasConfig = dialogsUiState.canvasConfig,
        pageContents = dialogsUiState.pageContents,
        imageObjects = dialogsUiState.imageObjects,
        mathWidgets = dialogsUiState.mathWidgets,
        noteContentFileStore = dialogsUiState.noteContentFileStore,
        pdfExportInFlight = dialogsUiState.pdfExportInFlight,
        onDismissPdfExportScreen = controller.dialogActions.onDismissPdfExportScreen,
        onConfirmPdfExport = controller.importExportActions.onConfirmPdfExport,
        pdfImportErrorMessage = dialogsUiState.pdfImportErrorMessage,
        onDismissPdfImportError = controller.dialogActions.onDismissPdfImportError,
        imageImportErrorMessage = dialogsUiState.imageImportErrorMessage,
        onDismissImageImportError = controller.dialogActions.onDismissImageImportError,
        pdfExportErrorMessage = dialogsUiState.pdfExportErrorMessage,
        onDismissPdfExportError = controller.dialogActions.onDismissPdfExportError,
        showMathEditor = dialogsUiState.showMathEditor,
        mathEditorRequest = dialogsUiState.mathEditorRequest,
        currentMathPageWidgets = dialogsUiState.currentMathPageWidgets,
        activeMathPageIndex = dialogsUiState.activeMathPageIndex,
        onDismissMathEditor = controller.mathActions.onDismissMathEditor,
        onMathEditorRequestChange = controller.mathActions.onMathEditorRequestChange,
        onCreateMathWidgets = controller.mathActions.onCreateMathWidgets,
        onRenameSelectedWidget = controller.mathActions.onRenameSelectedWidget,
    )
}
