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

import android.net.Uri
import com.lavacrafter.notes.data.BrushKind
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Rect
import com.lavacrafter.notes.NotePdfExportOptions
import com.lavacrafter.notes.PdfImportInsertionPoint
import com.lavacrafter.notes.canvas.input.CanvasStrokeSession
import com.lavacrafter.notes.canvas.ImageImportDialogState
import com.lavacrafter.notes.canvas.PdfExportDialogState
import com.lavacrafter.notes.canvas.PdfImportDialogState
import com.lavacrafter.notes.canvas.pdf.CanvasPdfExportController
import com.lavacrafter.notes.canvas.pdf.CanvasPdfImportController
import com.lavacrafter.notes.canvas.image.CanvasImageImportController
import com.lavacrafter.notes.canvas.selection.CanvasSelectionController
import com.lavacrafter.notes.canvas.ui.CanvasToolbarRouteBindings
import com.lavacrafter.notes.math.MathEditorRequest
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.shape.ShapeToolMode
import com.lavacrafter.notes.shape.ShapeDebugRecorder
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig

internal data class CanvasToolbarActions(
    val onToolbarConfigChanged: (ToolbarLayoutConfig) -> Unit,
    val onToolbarBoundsChanged: (Rect?) -> Unit,
    val onActiveMenuToolChange: (ToolType?) -> Unit,
    val onSelectedToolTypeChange: (ToolType) -> Unit,
    val onShapesModeEnabled: () -> Unit,
    val onSelectedPenPresetIdChange: (com.lavacrafter.notes.canvas.tools.BrushPresetId) -> Unit,
    val onSelectedHighlighterPresetIdChange: (com.lavacrafter.notes.canvas.tools.BrushPresetId) -> Unit,
    val onAddPenPreset: (BrushKind?) -> Unit,
    val onPenPresetEdited: (com.lavacrafter.notes.canvas.tools.BrushPresetId) -> Unit = {},
    val onDeletePenPreset: (com.lavacrafter.notes.canvas.tools.BrushPresetId) -> Unit,
    val onMovePenPreset: (com.lavacrafter.notes.canvas.tools.BrushPresetId, Int) -> Unit = { _, _ -> },
    val onEraserSizeChange: (Float) -> Unit,
    val onUndo: () -> Unit,
    val onRedo: () -> Unit,
    val onAddPage: () -> Unit,
    val onEnterReading: () -> Unit,
)

internal data class CanvasToolChangeActions(
    val onToolChanged: (ToolType) -> Unit,
)

internal data class CanvasImportExportActions(
    val onOpenPdfImport: () -> Unit,
    val onChoosePdfImport: () -> Unit,
    val onImportImage: () -> Unit,
    val onImportImageError: (String) -> Unit,
    val onOpenPdfExport: () -> Unit,
    val onConfirmPdfExport: (String, NotePdfExportOptions) -> Unit,
)

internal data class CanvasImportExportLaunchActions(
    val onPdfImportResult: (Uri?) -> Unit,
    val onImageImportResult: (Uri?) -> Unit,
    val onPdfExportResult: (Uri?) -> Unit,
)

internal data class CanvasImportExportText(
    val pdfImportAlreadyInProgress: String,
    val pdfImportStillInProgress: String,
    val imageImported: String,
    val pdfImportCompleted: String,
    val pdfExported: String,
)

internal fun activateImportedImageInteraction(
    imageObject: com.lavacrafter.notes.data.ImageObjectData,
    selectTool: (ToolType) -> Unit,
    selectImageObject: (com.lavacrafter.notes.data.ImageObjectData) -> Unit,
) {
    selectTool(ToolType.LASSO)
    selectImageObject(imageObject)
}

@Composable
internal fun rememberCanvasToolChangeActions(
    strokeSession: CanvasStrokeSession,
    selectionUiController: CanvasSelectionController,
    setShapesModeEnabled: (Boolean) -> Unit,
    resetLassoState: () -> Unit,
    resetLassoInputState: () -> Unit = {},
    rollbackPendingViewportTransaction: () -> Unit = {},
): CanvasToolChangeActions {
    return remember(
        strokeSession,
        selectionUiController,
        setShapesModeEnabled,
        resetLassoState,
        resetLassoInputState,
        rollbackPendingViewportTransaction,
    ) {
        CanvasToolChangeActions(
            onToolChanged = { selectedToolType ->
                ShapeDebugRecorder.log("tool_changed", "tool=$selectedToolType")
                rollbackPendingViewportTransaction()
                strokeSession.resetInputRoutingState()
                if (selectedToolType != ToolType.SHAPES) {
                    strokeSession.flushPendingShapeStrokes("tool-changed")
                }
                setShapesModeEnabled(selectedToolType == ToolType.SHAPES)
                if (selectedToolType != ToolType.LASSO) {
                    selectionUiController.clearSelectionUi()
                    resetLassoInputState()
                    resetLassoState()
                }
            },
        )
    }
}

@Composable
internal fun rememberCanvasImportExportLaunchActions(
    pdfImport: PdfImportDialogState,
    imageImport: ImageImportDialogState,
    pdfExport: PdfExportDialogState,
    text: CanvasImportExportText,
    pdfImportController: CanvasPdfImportController,
    imageImportController: CanvasImageImportController,
    pdfExportController: CanvasPdfExportController,
    resolvePdfImportInsertAtPageIndex: (PdfImportInsertionPoint, Int, Int) -> Int,
    onImageImported: (com.lavacrafter.notes.data.ImageObjectData) -> Unit,
    showToast: (String) -> Unit,
    pendingPdfExportOptionsProvider: () -> NotePdfExportOptions?,
    setPendingPdfExportOptions: (NotePdfExportOptions?) -> Unit,
): CanvasImportExportLaunchActions {
    return remember(
        pdfImport,
        imageImport,
        pdfExport,
        text,
        pdfImportController,
        imageImportController,
        pdfExportController,
        resolvePdfImportInsertAtPageIndex,
        onImageImported,
        showToast,
        pendingPdfExportOptionsProvider,
        setPendingPdfExportOptions,
    ) {
        CanvasImportExportLaunchActions(
            onPdfImportResult = { uri ->
                val selectedUri = uri ?: return@CanvasImportExportLaunchActions
                if (pdfImport.inFlight) {
                    showToast(text.pdfImportAlreadyInProgress)
                    return@CanvasImportExportLaunchActions
                }
                pdfImportController.importPdf(
                    sourceUri = selectedUri,
                    insertionPoint = pdfImport.insertionPoint,
                    currentPageIndex = pdfImport.anchorPageIndex,
                    pageCount = pdfImport.anchorPageCount,
                    resolveInsertAtPageIndex = resolvePdfImportInsertAtPageIndex,
                    onStarted = {
                        pdfImport.inFlight = true
                        pdfImport.errorMessage = null
                    },
                    onImported = { _ ->
                        pdfImport.refreshToken += 1
                        showToast(text.pdfImportCompleted)
                    },
                    onError = { errorMessage ->
                        pdfImport.errorMessage = errorMessage
                    },
                    onFinished = {
                        pdfImport.inFlight = false
                    },
                )
            },
            onImageImportResult = { uri ->
                val selectedUri = uri ?: return@CanvasImportExportLaunchActions
                if (pdfImport.inFlight) {
                    showToast(text.pdfImportStillInProgress)
                    return@CanvasImportExportLaunchActions
                }
                imageImportController.importImage(
                    sourceUri = selectedUri,
                    pageIndex = imageImport.anchorPageIndex,
                    pageWidthPx = imageImport.anchorPageWidth,
                    pageHeightPx = imageImport.anchorPageHeight,
                    onStarted = {
                        imageImport.inFlight = true
                        imageImport.errorMessage = null
                    },
                    onImported = { imageObject ->
                        onImageImported(imageObject)
                        showToast(text.imageImported)
                    },
                    onError = { errorMessage ->
                        imageImport.errorMessage = errorMessage
                    },
                    onFinished = {
                        imageImport.inFlight = false
                    },
                )
            },
            onPdfExportResult = { uri ->
                val targetUri = uri ?: return@CanvasImportExportLaunchActions
                if (pdfImport.inFlight) {
                    showToast(text.pdfImportStillInProgress)
                    return@CanvasImportExportLaunchActions
                }
                pdfExportController.exportToUri(
                    targetUri = targetUri,
                    options = pendingPdfExportOptionsProvider(),
                    onStarted = {
                        pdfExport.inFlight = true
                        pdfExport.errorMessage = null
                    },
                    onSuccess = {
                        showToast(text.pdfExported)
                        pdfExport.showExportScreen = false
                    },
                    onError = { errorMessage ->
                        pdfExport.errorMessage = errorMessage
                    },
                    onFinished = {
                        pdfExport.inFlight = false
                        setPendingPdfExportOptions(null)
                    },
                )
            },
        )
    }
}

internal data class CanvasImportExportUiState(
    val currentPageIndex: Int,
    val pageCount: Int,
    val pageLayoutProvider: () -> PageLayout?,
    val pdfImport: PdfImportDialogState,
    val imageImport: ImageImportDialogState,
    val pdfExport: PdfExportDialogState,
    val pdfImportLauncher: (Array<String>) -> Unit,
    val imageImportLauncher: (Array<String>) -> Unit,
    val pdfExportController: CanvasPdfExportController,
    val setPendingPdfExportOptions: (NotePdfExportOptions?) -> Unit,
    val launchPdfExport: (String) -> Unit,
    val documentMutationBlocked: Boolean,
    val documentMutationBlockedMessage: String,
    val unableToResolveCurrentPageMessage: String,
    val showToast: (String) -> Unit,
) {
    companion object {
        fun from(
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
            documentMutationBlocked: Boolean,
            documentMutationBlockedMessage: String,
            unableToResolveCurrentPageMessage: String,
            showToast: (String) -> Unit,
        ): CanvasImportExportUiState {
            return CanvasImportExportUiState(
                currentPageIndex = currentPageIndex,
                pageCount = pageCount,
                pageLayoutProvider = pageLayoutProvider,
                pdfImport = pdfImport,
                imageImport = imageImport,
                pdfExport = pdfExport,
                pdfImportLauncher = pdfImportLauncher,
                imageImportLauncher = imageImportLauncher,
                pdfExportController = pdfExportController,
                setPendingPdfExportOptions = setPendingPdfExportOptions,
                launchPdfExport = launchPdfExport,
                documentMutationBlocked = documentMutationBlocked,
                documentMutationBlockedMessage = documentMutationBlockedMessage,
                unableToResolveCurrentPageMessage = unableToResolveCurrentPageMessage,
                showToast = showToast,
            )
        }
    }
}

internal data class CanvasMathActions(
    val onNavigateToMathPage: () -> Unit,
    val onOpenMathEditor: (com.lavacrafter.notes.math.MathEditorOperation) -> Unit,
    val onSelectedShapeModeChange: (ShapeToolMode) -> Unit,
    val onRegularShapeEnabledChange: (Boolean) -> Unit,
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

@Composable
internal fun rememberCanvasToolbarActions(
    toolbarConfig: ToolbarLayoutConfig,
    onToolbarConfigChange: (ToolbarLayoutConfig) -> Unit,
    onToolbarBoundsChange: (Rect?) -> Unit,
    routeBindings: CanvasToolbarRouteBindings,
    onBeforeSelectedToolTypeChange: (ToolType) -> Unit = {},
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onAddPage: () -> Unit,
    onEnterReading: () -> Unit = {},
    documentMutationBlocked: Boolean = false,
    documentMutationBlockedMessage: String,
    showToast: (String) -> Unit = {},
): CanvasToolbarActions {
    val latestToolbarConfig = rememberUpdatedState(toolbarConfig)
    val latestToolbarConfigChange = rememberUpdatedState(onToolbarConfigChange)
    val latestToolbarBoundsChange = rememberUpdatedState(onToolbarBoundsChange)
    val latestRouteBindings = rememberUpdatedState(routeBindings)
    val latestBeforeSelectedToolTypeChange = rememberUpdatedState(onBeforeSelectedToolTypeChange)
    val latestUndo = rememberUpdatedState(onUndo)
    val latestRedo = rememberUpdatedState(onRedo)
    val latestAddPage = rememberUpdatedState(onAddPage)
    val latestEnterReading = rememberUpdatedState(onEnterReading)
    val latestMutationBlocked = rememberUpdatedState(documentMutationBlocked)
    val latestBlockedMessage = rememberUpdatedState(documentMutationBlockedMessage)
    val latestShowToast = rememberUpdatedState(showToast)

    return remember {
        fun runIfUnblocked(action: () -> Unit) {
            if (latestMutationBlocked.value) {
                latestShowToast.value(latestBlockedMessage.value)
                return
            }
            action()
        }

        CanvasToolbarActions(
            onToolbarConfigChanged = { latestToolbarConfigChange.value(it.sanitized()) },
            onToolbarBoundsChanged = { latestToolbarBoundsChange.value(it) },
            onActiveMenuToolChange = {
                val bindings = latestRouteBindings.value
                bindings.activeMenuTool = it?.takeIf { tool -> tool == bindings.selectedToolType }
            },
            onSelectedToolTypeChange = {
                val bindings = latestRouteBindings.value
                if (bindings.selectedToolType != it) {
                    bindings.activeMenuTool = null
                    latestBeforeSelectedToolTypeChange.value(it)
                    bindings.selectedToolType = it
                }
            },
            onShapesModeEnabled = { latestRouteBindings.value.shapesModeEnabled = true },
            onSelectedPenPresetIdChange = { latestRouteBindings.value.selectedPenPresetId = it },
            onSelectedHighlighterPresetIdChange = { latestRouteBindings.value.selectedHighlighterPresetId = it },
            onAddPenPreset = { latestRouteBindings.value.addPenPreset(it) },
            onPenPresetEdited = { latestRouteBindings.value.markPenEdited(it) },
            onDeletePenPreset = { latestRouteBindings.value.deletePenPreset(it) },
            onMovePenPreset = { id, targetIndex -> latestRouteBindings.value.movePenPreset(id, targetIndex) },
            onEraserSizeChange = { latestRouteBindings.value.eraserSize = it },
            onUndo = { runIfUnblocked { latestUndo.value() } },
            onRedo = { runIfUnblocked { latestRedo.value() } },
            // Page actions own the authoritative mutation gate and already read its latest state.
            // Gating here as well can retain a stale loading value in workspace-hosted chrome.
            onAddPage = { latestAddPage.value() },
            onEnterReading = { latestEnterReading.value() },
        )
    }
}

internal fun rememberCanvasImportExportActions(
    uiState: CanvasImportExportUiState,
): CanvasImportExportActions {
    fun blockIfNeeded(): Boolean {
        if (!uiState.documentMutationBlocked) {
            return false
        }
        uiState.showToast(uiState.documentMutationBlockedMessage)
        return true
    }

    return CanvasImportExportActions(
        onOpenPdfImport = {
            if (blockIfNeeded()) return@CanvasImportExportActions
            uiState.pdfImport.insertionPoint = PdfImportInsertionPoint.AFTER_CURRENT_PAGE
            uiState.pdfImport.anchorPageIndex = uiState.currentPageIndex
            uiState.pdfImport.anchorPageCount = uiState.pageCount
            uiState.pdfImport.showDialog = true
        },
        onChoosePdfImport = {
            if (blockIfNeeded()) return@CanvasImportExportActions
            uiState.pdfImport.showDialog = false
            uiState.pdfImport.errorMessage = null
            uiState.pdfImportLauncher(arrayOf("application/pdf"))
        },
        onImportImage = {
            if (blockIfNeeded()) return@CanvasImportExportActions
            val targetPageSpec = uiState.pageLayoutProvider()?.pageSpec(uiState.currentPageIndex)
            if (targetPageSpec == null) {
                uiState.imageImport.errorMessage = uiState.unableToResolveCurrentPageMessage
            } else {
                uiState.imageImport.anchorPageIndex = targetPageSpec.index
                uiState.imageImport.anchorPageWidth = targetPageSpec.widthPx
                uiState.imageImport.anchorPageHeight = targetPageSpec.heightPx
                uiState.imageImportLauncher(arrayOf("image/*"))
            }
        },
        onImportImageError = { uiState.imageImport.errorMessage = it },
        onOpenPdfExport = {
            if (blockIfNeeded()) return@CanvasImportExportActions
            uiState.pdfExportController.openExportScreen(
                isExportInFlight = uiState.pdfExport.inFlight,
                onReady = { fileName ->
                    uiState.pdfExport.defaultFileName = fileName
                    uiState.pdfExport.showExportScreen = true
                },
            )
        },
        onConfirmPdfExport = { fileName, options ->
            if (blockIfNeeded()) return@CanvasImportExportActions
            uiState.pdfExportController.requestExportWithFilePicker(
                isExportInFlight = uiState.pdfExport.inFlight,
                fileName = fileName,
                options = options,
                setPendingOptions = uiState.setPendingPdfExportOptions,
                launchFilePicker = uiState.launchPdfExport,
            )
        },
    )
}

internal fun rememberCanvasMathActions(
    onNavigateToMathPage: () -> Unit,
    onOpenMathEditor: (com.lavacrafter.notes.math.MathEditorOperation) -> Unit,
    onSelectedShapeModeChange: (ShapeToolMode) -> Unit,
    onRegularShapeEnabledChange: (Boolean) -> Unit,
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
        onRegularShapeEnabledChange = onRegularShapeEnabledChange,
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
