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
    onPdfImportInsertionPointChange: (PdfImportInsertionPoint) -> Unit,
    onSetPdfImportAnchorPageIndex: (Int) -> Unit,
    onSetPdfImportAnchorPageCount: (Int) -> Unit,
    onSetPdfImportDialogVisible: (Boolean) -> Unit,
    onChoosePdfImport: () -> Unit,
    onImportImageError: (String) -> Unit,
    onLaunchImageImport: () -> Unit,
    onOpenPdfExport: () -> Unit,
    onConfirmPdfExport: (String, NotePdfExportOptions) -> Unit,
): CanvasImportExportActions {
    return CanvasImportExportActions(
        onOpenPdfImport = {
            onPdfImportInsertionPointChange(PdfImportInsertionPoint.AFTER_CURRENT_PAGE)
            onSetPdfImportAnchorPageIndex(currentPageIndex)
            onSetPdfImportAnchorPageCount(pageCount)
            onSetPdfImportDialogVisible(true)
        },
        onChoosePdfImport = onChoosePdfImport,
        onImportImage = {
            val targetPageSpec = pageLayoutProvider()?.pageSpec(currentPageIndex)
            if (targetPageSpec == null) {
                onImportImageError("Unable to resolve current page.")
            } else {
                onLaunchImageImport()
            }
        },
        onImportImageError = onImportImageError,
        onOpenPdfExport = onOpenPdfExport,
        onConfirmPdfExport = onConfirmPdfExport,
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
