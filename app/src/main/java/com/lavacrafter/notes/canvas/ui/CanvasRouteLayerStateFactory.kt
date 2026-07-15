package com.lavacrafter.notes.canvas.ui

import android.graphics.RectF
import android.util.Size
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.canvas.math.CanvasMathState
import com.lavacrafter.notes.canvas.tools.CanvasBrushState
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteBranchMeta
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig

internal data class CanvasRouteSurfaceLayerState(
    val content: CanvasSurfaceContentState,
    val math: CanvasSurfaceMathState,
    val render: CanvasSurfaceRenderState,
)

/** Resolves the single viewport presented by every retained canvas layer during a gesture. */
internal object CanvasHistoryPresentationPolicy {
    fun resolve(
        isTransforming: Boolean,
        viewportTransform: CanvasViewportTransform,
        historyPresentationTransform: CanvasViewportTransform?,
    ): CanvasViewportTransform? {
        if (!isTransforming) return null
        return historyPresentationTransform ?: viewportTransform
    }
}

/** Builds the typed state snapshots consumed by CanvasScreen's visual layers. */
internal object CanvasRouteLayerStateFactory {
    fun surface(
        drawingData: DrawingData,
        activeBranchId: String,
        canvasConfig: CanvasConfig,
        canvasDimensions: Size?,
        pageLayout: PageLayout?,
        canvasPageGapPx: Float,
        noteId: Long,
        pageContents: List<PageContentData>,
        imageObjects: List<ImageObjectData>,
        noteContentFileStore: NoteContentFileStore?,
        mathState: CanvasMathState,
        currentMathPageWidgets: List<MathWidget>,
        viewportTransform: CanvasViewportTransform,
        viewportRect: RectF,
        isTransforming: Boolean,
        historyPresentationTransform: CanvasViewportTransform?,
        loadVersion: Int,
        appliedLoadVersion: Int,
        useAndroidxInkBackend: Boolean,
        inputRouteState: CanvasInputRouteState,
        selectedToolType: ToolType,
        runtimeActive: Boolean,
    ): CanvasRouteSurfaceLayerState {
        return CanvasRouteSurfaceLayerState(
            content = CanvasSurfaceContentState.from(
                drawingData = drawingData,
                activeBranchId = activeBranchId,
                canvasConfig = canvasConfig,
                canvasDimensions = canvasDimensions,
                pageLayout = pageLayout,
                canvasPageGapPx = canvasPageGapPx,
                noteId = noteId,
                pageContents = pageContents,
                imageObjects = imageObjects,
                noteContentFileStore = noteContentFileStore,
            ),
            math = CanvasSurfaceMathState.from(
                mathState = mathState,
                currentMathPageWidgets = currentMathPageWidgets,
            ),
            render = CanvasSurfaceRenderState.from(
                viewportTransform = viewportTransform,
                viewportRect = viewportRect,
                isTransforming = isTransforming,
                historyPresentationTransform = historyPresentationTransform,
                loadVersion = loadVersion,
                appliedLoadVersion = appliedLoadVersion,
                useAndroidxInkBackend = useAndroidxInkBackend,
                inputRouteState = inputRouteState,
                selectedToolType = selectedToolType,
                runtimeActive = runtimeActive,
            ),
        )
    }

    fun overlay(
        pageLayout: PageLayout?,
        pageCount: Int,
        viewportTransform: CanvasViewportTransform,
        viewportScale: Float,
        offsetX: Float,
        offsetY: Float,
        inputRouteState: CanvasInputRouteState,
        eraserSize: Float,
        selectionMenuVisible: Boolean,
        selectionMenuAnchor: Offset?,
        selectedImageObjectId: Long?,
        fastScrollVisible: Boolean,
        fastScrollInteractive: Boolean,
        scrollProgress: Float,
        sidebarVisible: Boolean,
        keepSidebarComposed: Boolean,
        drawingData: DrawingData,
        canvasConfig: CanvasConfig,
        canvasPageGapPx: Float,
        noteId: Long,
        pageContents: List<PageContentData>,
        imageObjects: List<ImageObjectData>,
        noteBranches: List<NoteBranchMeta>,
        activeNoteBranchId: String,
        branchActionInFlight: Boolean,
        pageActionInFlight: Boolean,
        pageDefaults: NotePageDefaults,
        noteContentFileStore: NoteContentFileStore?,
    ): CanvasOverlayUiState {
        return CanvasOverlayUiState.from(
            pageLayout = pageLayout,
            pageCount = pageCount,
            viewportTransform = viewportTransform,
            viewportScale = viewportScale,
            offsetX = offsetX,
            offsetY = offsetY,
            inputRouteState = inputRouteState,
            eraserSize = eraserSize,
            selectionMenuVisible = selectionMenuVisible,
            selectionMenuAnchor = selectionMenuAnchor,
            selectedImageObjectId = selectedImageObjectId,
            fastScrollVisible = fastScrollVisible,
            fastScrollInteractive = fastScrollInteractive,
            scrollProgress = scrollProgress,
            sidebarVisible = sidebarVisible,
            keepSidebarComposed = keepSidebarComposed,
            drawingData = drawingData,
            canvasConfig = canvasConfig,
            canvasPageGapPx = canvasPageGapPx,
            noteId = noteId,
            pageContents = pageContents,
            imageObjects = imageObjects,
            noteBranches = noteBranches,
            activeNoteBranchId = activeNoteBranchId,
            branchActionInFlight = branchActionInFlight,
            pageActionInFlight = pageActionInFlight,
            pageDefaults = pageDefaults,
            noteContentFileStore = noteContentFileStore,
        )
    }

    fun toolbar(
        toolbarConfig: ToolbarLayoutConfig,
        routeBindings: CanvasToolbarRouteBindings,
        brushState: CanvasBrushState,
        interactionKey: Any?,
        pdfImportInFlight: Boolean,
        imageImportInFlight: Boolean,
        pdfExportInFlight: Boolean,
    ): CanvasToolbarUiState {
        return CanvasToolbarUiState.from(
            toolbarConfig = toolbarConfig,
            routeBindings = routeBindings,
            brushState = brushState,
            interactionKey = interactionKey,
            pdfImportInFlight = pdfImportInFlight,
            imageImportInFlight = imageImportInFlight,
            pdfExportInFlight = pdfExportInFlight,
        )
    }
}
