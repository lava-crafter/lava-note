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
import com.lavacrafter.notes.NotePdfExportOptions
import com.lavacrafter.notes.PdfImportInsertionPoint
import com.lavacrafter.notes.math.MathEditorRequest
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.shape.ShapeToolMode
import androidx.compose.ui.geometry.Rect
import com.lavacrafter.notes.ui.toolbar.ToolbarPosition
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig

internal data class CanvasToolbarActions(
    val onToolbarPositionChanged: (ToolbarPosition) -> Unit,
    val onToolbarBoundsChanged: (Rect?) -> Unit,
    val onActiveMenuToolChange: (ToolType?) -> Unit,
    val onSelectedToolTypeChange: (ToolType) -> Unit,
    val onShapesModeEnabled: () -> Unit,
    val onSelectedPenPresetIdChange: (com.lavacrafter.notes.canvas.tools.BrushPresetId) -> Unit,
    val onSelectedHighlighterPresetIdChange: (com.lavacrafter.notes.canvas.tools.BrushPresetId) -> Unit,
    val onEraserSizeChange: (Float) -> Unit,
    val onOpenPdfImport: () -> Unit,
    val onNavigateToMathPage: () -> Unit,
    val onOpenMathEditor: (com.lavacrafter.notes.math.MathEditorOperation) -> Unit,
    val onSelectedShapeModeChange: (ShapeToolMode) -> Unit,
    val onFlushPendingShapeStrokesForModeChange: () -> Unit,
    val onUndo: () -> Unit,
    val onRedo: () -> Unit,
    val onAddPage: () -> Unit,
    val onImportImage: () -> Unit,
    val onOpenPdfExport: () -> Unit,
)

internal data class CanvasDialogActions(
    val onPdfImportInsertionPointChange: (PdfImportInsertionPoint) -> Unit,
    val onDismissPdfImportDialog: () -> Unit,
    val onChoosePdfImport: () -> Unit,
    val onDismissPdfExportScreen: () -> Unit,
    val onConfirmPdfExport: (String, NotePdfExportOptions) -> Unit,
    val onDismissPdfImportError: () -> Unit,
    val onDismissImageImportError: () -> Unit,
    val onDismissPdfExportError: () -> Unit,
    val onDismissMathEditor: () -> Unit,
    val onMathEditorRequestChange: (MathEditorRequest) -> Unit,
    val onCreateMathWidgets: (List<MathWidget>) -> Unit,
    val onRenameSelectedWidget: (String?) -> Unit,
)

internal data class CanvasController(
    val toolbarActions: CanvasToolbarActions,
    val dialogActions: CanvasDialogActions,
)

@Composable
internal fun rememberCanvasController(
    toolbarConfig: ToolbarLayoutConfig,
    currentPageIndex: Int,
    pageCount: Int,
    pageLayoutProvider: () -> PageLayout?,
    onToolbarConfigChange: (ToolbarLayoutConfig) -> Unit,
    onToolbarBoundsChange: (Rect?) -> Unit,
    onActiveMenuToolChange: (ToolType?) -> Unit,
    onSelectedToolTypeChange: (ToolType) -> Unit,
    onShapesModeEnabled: () -> Unit,
    onSelectedPenPresetIdChange: (com.lavacrafter.notes.canvas.tools.BrushPresetId) -> Unit,
    onSelectedHighlighterPresetIdChange: (com.lavacrafter.notes.canvas.tools.BrushPresetId) -> Unit,
    onEraserSizeChange: (Float) -> Unit,
    onPdfImportInsertionPointChange: (PdfImportInsertionPoint) -> Unit,
    onSetPdfImportAnchorPageIndex: (Int) -> Unit,
    onSetPdfImportAnchorPageCount: (Int) -> Unit,
    onSetPdfImportDialogVisible: (Boolean) -> Unit,
    onChoosePdfImport: () -> Unit,
    onNavigateToMathPage: () -> Unit,
    onOpenMathEditor: (com.lavacrafter.notes.math.MathEditorOperation) -> Unit,
    onSelectedShapeModeChange: (ShapeToolMode) -> Unit,
    onFlushPendingShapeStrokesForModeChange: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onAddPage: () -> Unit,
    onImportImageError: (String) -> Unit,
    onLaunchImageImport: () -> Unit,
    onOpenPdfExport: () -> Unit,
    onDismissPdfExportScreen: () -> Unit,
    onConfirmPdfExport: (String, NotePdfExportOptions) -> Unit,
    onDismissPdfImportError: () -> Unit,
    onDismissImageImportError: () -> Unit,
    onDismissPdfExportError: () -> Unit,
    onDismissMathEditor: () -> Unit,
    onMathEditorRequestChange: (MathEditorRequest) -> Unit,
    onCreateMathWidgets: (List<MathWidget>) -> Unit,
    onRenameSelectedWidget: (String?) -> Unit,
): CanvasController {
    return remember(toolbarConfig, currentPageIndex, pageCount, pageLayoutProvider) {
        CanvasController(
            toolbarActions = CanvasToolbarActions(
                onToolbarPositionChanged = { newPos ->
                    onToolbarConfigChange(toolbarConfig.copy(position = newPos))
                },
                onToolbarBoundsChanged = onToolbarBoundsChange,
                onActiveMenuToolChange = onActiveMenuToolChange,
                onSelectedToolTypeChange = onSelectedToolTypeChange,
                onShapesModeEnabled = onShapesModeEnabled,
                onSelectedPenPresetIdChange = onSelectedPenPresetIdChange,
                onSelectedHighlighterPresetIdChange = onSelectedHighlighterPresetIdChange,
                onEraserSizeChange = onEraserSizeChange,
                onOpenPdfImport = {
                    onPdfImportInsertionPointChange(PdfImportInsertionPoint.AFTER_CURRENT_PAGE)
                    onSetPdfImportAnchorPageIndex(currentPageIndex)
                    onSetPdfImportAnchorPageCount(pageCount)
                    onSetPdfImportDialogVisible(true)
                },
                onNavigateToMathPage = onNavigateToMathPage,
                onOpenMathEditor = onOpenMathEditor,
                onSelectedShapeModeChange = onSelectedShapeModeChange,
                onFlushPendingShapeStrokesForModeChange = onFlushPendingShapeStrokesForModeChange,
                onUndo = onUndo,
                onRedo = onRedo,
                onAddPage = onAddPage,
                onImportImage = {
                    val targetPageSpec = pageLayoutProvider()?.pageSpec(currentPageIndex)
                    if (targetPageSpec == null) {
                        onImportImageError("Unable to resolve current page.")
                    } else {
                        onLaunchImageImport()
                    }
                },
                onOpenPdfExport = onOpenPdfExport,
            ),
            dialogActions = CanvasDialogActions(
                onPdfImportInsertionPointChange = onPdfImportInsertionPointChange,
                onDismissPdfImportDialog = { onSetPdfImportDialogVisible(false) },
                onChoosePdfImport = onChoosePdfImport,
                onDismissPdfExportScreen = onDismissPdfExportScreen,
                onConfirmPdfExport = onConfirmPdfExport,
                onDismissPdfImportError = onDismissPdfImportError,
                onDismissImageImportError = onDismissImageImportError,
                onDismissPdfExportError = onDismissPdfExportError,
                onDismissMathEditor = onDismissMathEditor,
                onMathEditorRequestChange = onMathEditorRequestChange,
                onCreateMathWidgets = onCreateMathWidgets,
                onRenameSelectedWidget = onRenameSelectedWidget,
            ),
        )
    }
}
