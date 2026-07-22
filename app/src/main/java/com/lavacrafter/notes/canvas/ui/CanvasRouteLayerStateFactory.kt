package com.lavacrafter.notes.canvas.ui

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.canvas.math.CanvasMathState
import com.lavacrafter.notes.canvas.scene.CanvasSceneSnapshot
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

internal data class CanvasBackgroundViewport(
    val transform: CanvasViewportTransform,
    val documentRect: RectF,
)

/** Resolves presentation for retained layers and live render inputs for the PDF background. */
internal object CanvasHistoryPresentationPolicy {
    fun resolve(
        isTransforming: Boolean,
        viewportTransform: CanvasViewportTransform,
        historyPresentationTransform: CanvasViewportTransform?,
    ): CanvasViewportTransform? {
        if (!isTransforming) return null
        return historyPresentationTransform
    }

    /**
     * The scene snapshot intentionally freezes during a gesture.  The background renderer cannot
     * use that frozen viewport because PDF tile selection is part of its draw inputs, not just a
     * visual View transform.  Convert the live presentation transform back into document bounds.
     */
    fun resolveBackgroundViewport(
        isTransforming: Boolean,
        settledTransform: CanvasViewportTransform,
        settledViewport: RectF,
        historyPresentationTransform: CanvasViewportTransform?,
        surfaceWidthPx: Int,
        surfaceHeightPx: Int,
    ): CanvasBackgroundViewport {
        val liveTransform = if (isTransforming) historyPresentationTransform else null
        if (liveTransform == null || surfaceWidthPx <= 0 || surfaceHeightPx <= 0) {
            return CanvasBackgroundViewport(settledTransform, RectF(settledViewport))
        }
        val first = liveTransform.screenToDocument(Offset.Zero)
        val last = liveTransform.screenToDocument(
            Offset(surfaceWidthPx.toFloat(), surfaceHeightPx.toFloat()),
        )
        return CanvasBackgroundViewport(
            transform = liveTransform,
            documentRect = RectF(
                minOf(first.x, last.x),
                minOf(first.y, last.y),
                maxOf(first.x, last.x),
                maxOf(first.y, last.y),
            ),
        )
    }
}

/** Builds the typed state snapshots consumed by CanvasScreen's visual layers. */
internal object CanvasRouteLayerStateFactory {
    fun surface(
        sceneSnapshot: CanvasSceneSnapshot,
        mathState: CanvasMathState,
        loadVersion: Int,
        appliedLoadVersion: Int,
        useAndroidxInkBackend: Boolean,
        inputRouteState: CanvasInputRouteState,
        selectedToolType: ToolType,
        runtimeActive: Boolean,
    ): CanvasRouteSurfaceLayerState {
        return CanvasRouteSurfaceLayerState(
            content = CanvasSurfaceContentState.from(
                sceneSnapshot = sceneSnapshot,
            ),
            math = CanvasSurfaceMathState.from(
                mathState = mathState,
                currentMathPageWidgets = sceneSnapshot.mathWidgets,
            ),
            render = CanvasSurfaceRenderState.from(
                sceneSnapshot = sceneSnapshot,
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
