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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.shape.ShapeToolMode
import com.lavacrafter.notes.data.ToolbarDockPolicy
import com.lavacrafter.notes.data.QuickColorFamily
import com.lavacrafter.notes.data.QuickColorSettingsSnapshot
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig
import com.lavacrafter.notes.ui.toolbar.ToolbarDockEdge

internal data class CanvasToolbarUiState(
    val toolbarConfig: ToolbarLayoutConfig,
    val toolbarDockPolicy: ToolbarDockPolicy,
    val selectedToolType: ToolType,
    val lastWritingToolType: ToolType,
    val activeMenuTool: ToolType?,
    val selectedPenPresetId: BrushPresetId,
    val selectedHighlighterPresetId: BrushPresetId,
    val penPresets: List<BrushPresetState>,
    val highlighterPresets: List<BrushPresetState>,
    val quickColorSettings: QuickColorSettingsSnapshot,
    val onQuickColorSelect: (QuickColorFamily, Int?) -> Unit,
    val onQuickColorUpdate: (QuickColorFamily, Int, Int) -> Unit,
    val eraserSize: Float,
    val interactionKey: Any?,
    val pdfImportInFlight: Boolean,
    val selectedShapeMode: ShapeToolMode,
    val regularShapeEnabled: Boolean,
    val imageImportInFlight: Boolean,
    val pdfExportInFlight: Boolean,
    val sidebarVisible: Boolean,
    val onSidebarVisibleChange: (Boolean) -> Unit,
    val sidebarToggleEligible: Boolean,
    val twoFingerScrollOnlyEnabled: Boolean = false,
    val onTwoFingerScrollOnlyChange: (Boolean) -> Unit = {},
    val activeStylusStroke: Boolean = false,
    val onMoreBoundsChanged: (Rect?) -> Unit = {},
    val onSidebarToggleBoundsChanged: (Rect?) -> Unit = {},
    val historyEditingEnabled: Boolean = true,
) {
    companion object {
        fun from(
            toolbarConfig: ToolbarLayoutConfig,
            toolbarDockPolicy: ToolbarDockPolicy,
            routeBindings: CanvasToolbarRouteBindings,
            brushState: CanvasBrushState,
            quickColorSettings: QuickColorSettingsSnapshot,
            onQuickColorSelect: (QuickColorFamily, Int?) -> Unit,
            onQuickColorUpdate: (QuickColorFamily, Int, Int) -> Unit,
            interactionKey: Any?,
            pdfImportInFlight: Boolean,
            imageImportInFlight: Boolean,
            pdfExportInFlight: Boolean,
            sidebarVisible: Boolean,
            onSidebarVisibleChange: (Boolean) -> Unit,
            sidebarToggleEligible: Boolean,
            twoFingerScrollOnlyEnabled: Boolean = false,
            onTwoFingerScrollOnlyChange: (Boolean) -> Unit = {},
            activeStylusStroke: Boolean = false,
            onMoreBoundsChanged: (Rect?) -> Unit = {},
            onSidebarToggleBoundsChanged: (Rect?) -> Unit = {},
        ): CanvasToolbarUiState {
            return CanvasToolbarUiState(
                toolbarConfig = toolbarConfig,
                toolbarDockPolicy = toolbarDockPolicy,
                selectedToolType = routeBindings.selectedToolType,
                lastWritingToolType = routeBindings.lastWritingToolType,
                activeMenuTool = routeBindings.activeMenuTool,
                selectedPenPresetId = routeBindings.selectedPenPresetId,
                selectedHighlighterPresetId = routeBindings.selectedHighlighterPresetId,
                penPresets = brushState.penPresets,
                highlighterPresets = brushState.highlighterPresets,
                quickColorSettings = quickColorSettings,
                onQuickColorSelect = onQuickColorSelect,
                onQuickColorUpdate = onQuickColorUpdate,
                eraserSize = routeBindings.eraserSize,
                interactionKey = interactionKey,
                pdfImportInFlight = pdfImportInFlight,
                selectedShapeMode = routeBindings.selectedShapeMode,
                regularShapeEnabled = routeBindings.regularShapeEnabled,
                imageImportInFlight = imageImportInFlight,
                pdfExportInFlight = pdfExportInFlight,
                sidebarVisible = sidebarVisible,
                onSidebarVisibleChange = onSidebarVisibleChange,
                sidebarToggleEligible = sidebarToggleEligible,
                twoFingerScrollOnlyEnabled = twoFingerScrollOnlyEnabled,
                onTwoFingerScrollOnlyChange = onTwoFingerScrollOnlyChange,
                activeStylusStroke = activeStylusStroke,
                onMoreBoundsChanged = onMoreBoundsChanged,
                onSidebarToggleBoundsChanged = onSidebarToggleBoundsChanged,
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
    val mathRenderConfig: MathRenderConfig,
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

internal data class CanvasHostedChromeContent(
    val dockEdge: com.lavacrafter.notes.ui.toolbar.ToolbarDockEdge,
    val dockedRegionThickness: androidx.compose.ui.unit.Dp =
        com.lavacrafter.notes.ui.toolbar.resolveToolbarMetrics(
            com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig(),
        ).dockedRegionThickness,
    val toolbarContent: @Composable BoxScope.() -> Unit,
    val overlayContent: @Composable BoxScope.() -> Unit,
    val menuContent: @Composable BoxScope.() -> Unit = {},
)

@Composable
internal fun BoxScope.CanvasChromeLayer(
    controller: CanvasController,
    toolbarUiState: CanvasToolbarUiState,
    dialogsUiState: CanvasDialogsUiState,
) {
    CanvasToolbarChrome(
        controller = controller,
        toolbarUiState = toolbarUiState,
    )
    if (toolbarUiState.toolbarConfig.dockEdge != ToolbarDockEdge.TOP &&
        toolbarUiState.toolbarConfig.dockEdge != ToolbarDockEdge.BOTTOM) {
        CanvasMoreMenuChrome(
            controller = controller,
            toolbarUiState = toolbarUiState,
        )
    }
    CanvasDialogsChrome(
        controller = controller,
        dialogsUiState = dialogsUiState,
    )
}

@Composable
internal fun BoxScope.CanvasToolbarChrome(
    controller: CanvasController,
    toolbarUiState: CanvasToolbarUiState,
) {
    val isHorizontalDocked = toolbarUiState.toolbarConfig.dockEdge == ToolbarDockEdge.TOP ||
        toolbarUiState.toolbarConfig.dockEdge == ToolbarDockEdge.BOTTOM
    CanvasToolbarLayer(
        toolbarConfig = toolbarUiState.toolbarConfig,
        toolbarDockPolicy = toolbarUiState.toolbarDockPolicy,
        onToolbarConfigChanged = controller.toolbarActions.onToolbarConfigChanged,
        onToolbarBoundsChanged = controller.toolbarActions.onToolbarBoundsChanged,
        selectedToolType = toolbarUiState.selectedToolType,
        activeStylusStroke = toolbarUiState.activeStylusStroke,
        lastWritingToolType = toolbarUiState.lastWritingToolType,
        activeMenuTool = toolbarUiState.activeMenuTool,
        onActiveMenuToolChange = controller.toolbarActions.onActiveMenuToolChange,
        onSelectedToolTypeChange = controller.toolbarActions.onSelectedToolTypeChange,
        onShapesModeEnabled = controller.toolbarActions.onShapesModeEnabled,
        selectedPenPresetId = toolbarUiState.selectedPenPresetId,
        onSelectedPenPresetIdChange = controller.toolbarActions.onSelectedPenPresetIdChange,
        selectedHighlighterPresetId = toolbarUiState.selectedHighlighterPresetId,
        onSelectedHighlighterPresetIdChange = controller.toolbarActions.onSelectedHighlighterPresetIdChange,
        penPresets = toolbarUiState.penPresets,
        onAddPenPreset = controller.toolbarActions.onAddPenPreset,
        onPenPresetEdited = controller.toolbarActions.onPenPresetEdited,
        onDeletePenPreset = controller.toolbarActions.onDeletePenPreset,
        onMovePenPreset = controller.toolbarActions.onMovePenPreset,
        highlighterPresets = toolbarUiState.highlighterPresets,
        quickColorSettings = toolbarUiState.quickColorSettings,
        onQuickColorSelect = toolbarUiState.onQuickColorSelect,
        onQuickColorUpdate = toolbarUiState.onQuickColorUpdate,
        eraserSize = toolbarUiState.eraserSize,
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
        historyEditingEnabled = toolbarUiState.historyEditingEnabled,
        onAddPage = controller.toolbarActions.onAddPage,
        twoFingerScrollOnlyEnabled = toolbarUiState.twoFingerScrollOnlyEnabled,
        onTwoFingerScrollOnlyChange = toolbarUiState.onTwoFingerScrollOnlyChange,
        horizontalDockLeadingInset = if (isHorizontalDocked && toolbarUiState.sidebarToggleEligible) 48.dp else 0.dp,
        horizontalDockTrailingInset = if (isHorizontalDocked) 48.dp else 0.dp,
    )
    if (isHorizontalDocked && toolbarUiState.sidebarToggleEligible) {
        CanvasSidebarToggle(
            sidebarVisible = toolbarUiState.sidebarVisible,
            onSidebarVisibleChange = toolbarUiState.onSidebarVisibleChange,
            activeStylusStroke = toolbarUiState.activeStylusStroke,
            onBoundsChanged = toolbarUiState.onSidebarToggleBoundsChanged,
            modifier = Modifier.align(
                if (toolbarUiState.toolbarConfig.dockEdge == ToolbarDockEdge.TOP) {
                    Alignment.TopStart
                } else {
                    Alignment.BottomStart
                },
            ),
            embedded = true,
        )
    }
    if (isHorizontalDocked) {
        CanvasMoreMenuLayer(
            interactionKey = toolbarUiState.interactionKey,
            activeStylusStroke = toolbarUiState.activeStylusStroke,
            onBoundsChanged = toolbarUiState.onMoreBoundsChanged,
            pdfImportInFlight = toolbarUiState.pdfImportInFlight,
            onOpenPdfImport = controller.importExportActions.onOpenPdfImport,
            imageImportInFlight = toolbarUiState.imageImportInFlight,
            onImportImage = controller.importExportActions.onImportImage,
            pdfExportInFlight = toolbarUiState.pdfExportInFlight,
            onOpenPdfExport = controller.importExportActions.onOpenPdfExport,
            onEnterReading = controller.toolbarActions.onEnterReading,
            onNavigateToMathPage = controller.mathActions.onNavigateToMathPage,
            modifier = Modifier.align(
                if (toolbarUiState.toolbarConfig.dockEdge == ToolbarDockEdge.TOP) {
                    Alignment.TopEnd
                } else {
                    Alignment.BottomEnd
                },
            ),
            embedded = true,
        )
    }
}

@Composable
internal fun BoxScope.CanvasMoreMenuChrome(
    controller: CanvasController,
    toolbarUiState: CanvasToolbarUiState,
) {
    CanvasMoreMenuLayer(
        interactionKey = toolbarUiState.interactionKey,
        activeStylusStroke = toolbarUiState.activeStylusStroke,
        onBoundsChanged = toolbarUiState.onMoreBoundsChanged,
        pdfImportInFlight = toolbarUiState.pdfImportInFlight,
        onOpenPdfImport = controller.importExportActions.onOpenPdfImport,
        imageImportInFlight = toolbarUiState.imageImportInFlight,
        onImportImage = controller.importExportActions.onImportImage,
        pdfExportInFlight = toolbarUiState.pdfExportInFlight,
        onOpenPdfExport = controller.importExportActions.onOpenPdfExport,
        onEnterReading = controller.toolbarActions.onEnterReading,
        onNavigateToMathPage = controller.mathActions.onNavigateToMathPage,
    )
}

@Composable
internal fun BoxScope.CanvasDialogsChrome(
    controller: CanvasController,
    dialogsUiState: CanvasDialogsUiState,
) {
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
        mathRenderConfig = dialogsUiState.mathRenderConfig,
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
