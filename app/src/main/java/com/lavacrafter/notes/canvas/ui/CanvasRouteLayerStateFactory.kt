// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.lavacrafter.notes.canvas.math.CanvasMathState
import com.lavacrafter.notes.SelectionMenuAnchor
import com.lavacrafter.notes.canvas.scene.CanvasSceneSnapshot
import com.lavacrafter.notes.canvas.render.CanvasRuntimeState
import com.lavacrafter.notes.canvas.tools.CanvasBrushState
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteBranchMeta
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig
import com.lavacrafter.notes.data.ToolbarDockPolicy
import com.lavacrafter.notes.data.QuickColorFamily
import com.lavacrafter.notes.data.QuickColorSettingsSnapshot
import com.lavacrafter.notes.canvas.viewport.toInProgressStrokeMaskBounds

internal data class CanvasRouteSurfaceLayerState(
    val content: CanvasSurfaceContentState,
    val math: CanvasSurfaceMathState,
    val render: CanvasSurfaceRenderState,
)

internal data class CanvasLiveViewport(
    val transform: CanvasViewportTransform,
    val documentRect: RectF,
)

/** Resolves retained presentation and the shared live viewport used by cache-composed layers. */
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
     * The scene snapshot intentionally freezes during a gesture. Background and history tile
     * selection cannot use that frozen viewport, so convert the live presentation transform back
     * into the document bounds covered by the physical surface.
     */
    fun resolveLiveViewport(
        isTransforming: Boolean,
        settledTransform: CanvasViewportTransform,
        settledViewport: RectF,
        historyPresentationTransform: CanvasViewportTransform?,
        surfaceWidthPx: Int,
        surfaceHeightPx: Int,
    ): CanvasLiveViewport {
        val liveTransform = if (isTransforming) historyPresentationTransform else null
        if (liveTransform == null || surfaceWidthPx <= 0 || surfaceHeightPx <= 0) {
            return CanvasLiveViewport(settledTransform, RectF(settledViewport))
        }
        val first = liveTransform.screenToDocument(Offset.Zero)
        val last = liveTransform.screenToDocument(
            Offset(surfaceWidthPx.toFloat(), surfaceHeightPx.toFloat()),
        )
        return CanvasLiveViewport(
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
        mathRenderConfig: MathRenderConfig,
        loadVersion: Int,
        appliedLoadVersion: Int,
        useAndroidxInkBackend: Boolean,
        inputRouteState: CanvasInputRouteState,
        selectedToolType: ToolType,
        runtimeState: CanvasRuntimeState,
        minimumReachableViewportScale: Float,
        historyZoomGestureActive: Boolean = false,
        toolbarBoundsPx: Rect? = null,
        sidebarToggleBoundsPx: Rect? = null,
        tabsBoundsPx: Rect? = null,
    ): CanvasRouteSurfaceLayerState {
        return CanvasRouteSurfaceLayerState(
            content = CanvasSurfaceContentState.from(
                sceneSnapshot = sceneSnapshot,
            ),
            math = CanvasSurfaceMathState.from(
                mathState = mathState,
                currentMathPageWidgets = sceneSnapshot.mathWidgets,
                renderConfig = mathRenderConfig,
            ),
            render = CanvasSurfaceRenderState.from(
                sceneSnapshot = sceneSnapshot,
                loadVersion = loadVersion,
                appliedLoadVersion = appliedLoadVersion,
                useAndroidxInkBackend = useAndroidxInkBackend,
                inputRouteState = inputRouteState,
                selectedToolType = selectedToolType,
                runtimeState = runtimeState,
                minimumReachableViewportScale = minimumReachableViewportScale,
                historyZoomGestureActive = historyZoomGestureActive,
                inProgressStrokeMaskOcclusionBounds = listOfNotNull(
                    toolbarBoundsPx,
                    sidebarToggleBoundsPx,
                    tabsBoundsPx,
                ).map(Rect::toInProgressStrokeMaskBounds),
            ),
        )
    }

    fun overlay(
        pageLayout: PageLayout?,
        pageCount: Int,
        bottomEdgePageCreationProgress: Float,
        viewportTransform: CanvasViewportTransform,
        viewportScale: Float,
        offsetX: Float,
        offsetY: Float,
        inputRouteState: CanvasInputRouteState,
        eraserSize: Float,
        selectionMenuVisible: Boolean,
        selectionMenuAnchor: SelectionMenuAnchor?,
        selectedImageObjectId: Long?,
        fastScrollVisible: Boolean,
        scrollProgress: Float,
        fastScrollDocumentHeightPx: Float?,
        fastScrollVisibleDocumentHeightPx: Float,
        drawingData: DrawingData,
        canvasConfig: CanvasConfig,
        canvasPageGapPx: Float,
        noteId: Long,
        pageContents: List<PageContentData>,
        imageObjects: List<ImageObjectData>,
        mathWidgets: List<MathWidget>,
        mathRenderConfig: MathRenderConfig,
        noteBranches: List<NoteBranchMeta>,
        activeNoteBranchId: String,
        branchActionInFlight: Boolean,
        pageActionInFlight: Boolean,
        pageDefaults: NotePageDefaults,
        noteContentFileStore: NoteContentFileStore?,
        loadedPageIds: Set<Long>,
        isPageLoaded: (Long) -> Boolean,
        pageReader: com.lavacrafter.notes.data.NoteDocumentReader?,
        mathRefreshToken: Long,
    ): CanvasOverlayUiState {
        return CanvasOverlayUiState.from(
            pageLayout = pageLayout,
            pageCount = pageCount,
            bottomEdgePageCreationProgress = bottomEdgePageCreationProgress,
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
            fastScrollDocumentHeightPx = fastScrollDocumentHeightPx,
            fastScrollVisibleDocumentHeightPx = fastScrollVisibleDocumentHeightPx,
            drawingData = drawingData,
            canvasConfig = canvasConfig,
            canvasPageGapPx = canvasPageGapPx,
            noteId = noteId,
            pageContents = pageContents,
            imageObjects = imageObjects,
            mathWidgets = mathWidgets,
            mathRenderConfig = mathRenderConfig,
            noteBranches = noteBranches,
            activeNoteBranchId = activeNoteBranchId,
            branchActionInFlight = branchActionInFlight,
            pageActionInFlight = pageActionInFlight,
            pageDefaults = pageDefaults,
            noteContentFileStore = noteContentFileStore,
            loadedPageIds = loadedPageIds,
            isPageLoaded = isPageLoaded,
            pageReader = pageReader,
            mathRefreshToken = mathRefreshToken,
        )
    }

    fun toolbar(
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
        onSidebarToggleBoundsChanged: (Rect?) -> Unit = {},
    ): CanvasToolbarUiState {
        return CanvasToolbarUiState.from(
            toolbarConfig = toolbarConfig,
            toolbarDockPolicy = toolbarDockPolicy,
            routeBindings = routeBindings,
            brushState = brushState,
            quickColorSettings = quickColorSettings,
            onQuickColorSelect = onQuickColorSelect,
            onQuickColorUpdate = onQuickColorUpdate,
            interactionKey = interactionKey,
            pdfImportInFlight = pdfImportInFlight,
            imageImportInFlight = imageImportInFlight,
            pdfExportInFlight = pdfExportInFlight,
            sidebarVisible = sidebarVisible,
            onSidebarVisibleChange = onSidebarVisibleChange,
            sidebarToggleEligible = sidebarToggleEligible,
            twoFingerScrollOnlyEnabled = twoFingerScrollOnlyEnabled,
            onTwoFingerScrollOnlyChange = onTwoFingerScrollOnlyChange,
            activeStylusStroke = activeStylusStroke,
            onSidebarToggleBoundsChanged = onSidebarToggleBoundsChanged,
        )
    }
}
