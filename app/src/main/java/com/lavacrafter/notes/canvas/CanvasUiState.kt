// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import android.graphics.Matrix
import android.graphics.RectF
import android.util.Size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.ink.authoring.InProgressStrokeId
import com.lavacrafter.notes.canvas.viewport.PreciseViewport
import com.lavacrafter.notes.canvas.viewport.PreciseViewportPosition
import com.lavacrafter.notes.canvas.viewport.CanvasViewportGeometry
import com.lavacrafter.notes.NotePdfExportOptions
import com.lavacrafter.notes.SelectionMenuAnchor
import com.lavacrafter.notes.StrokeSelectionState
import com.lavacrafter.notes.canvas.tools.BrushPresetId
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.manager.StrokePredictionSession
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.shape.ShapeToolMode
import kotlinx.coroutines.Job

@Stable
internal class CanvasViewportState(private val state: CanvasUiState) {
    var loadVersion by state::loadVersion
    var appliedLoadVersion by state::appliedLoadVersion
    var scale by state::scale
    var offsetX by state::offsetX
    var offsetY by state::offsetY
    var preciseScreenOriginDocumentX by state::preciseScreenOriginDocumentX
    var preciseScreenOriginDocumentY by state::preciseScreenOriginDocumentY
    var isTransforming by state::isTransforming
    var savedCanvasWidth by state::savedCanvasWidth
    var savedCanvasHeight by state::savedCanvasHeight
    var savedCanvasPageHeight by state::savedCanvasPageHeight
    var toolbarBoundsPx by state::toolbarBoundsPx
    var statusBarHeightPx by state::statusBarHeightPx
    var viewportFlingJob by state::viewportFlingJob
    var initialViewportSet by state::initialViewportSet
    var lastViewportSize by state::lastViewportSize
    var hasUserInteractedWithViewport by state::hasUserInteractedWithViewport
}

@Stable
internal class CanvasToolState(private val state: CanvasUiState) {
    var activeMenuTool by state::activeMenuTool
    var toolPanelClosedByPaperTouch by state::toolPanelClosedByPaperTouch
    var shapesModeEnabled by state::shapesModeEnabled
    var selectedToolType by state::selectedToolType
    val lastWritingToolType: ToolType
        get() = state.lastWritingToolType
    val toolBeforeLasso: ToolType
        get() = state.toolBeforeLasso
    var selectedShapeMode by state::selectedShapeMode
    var regularShapeEnabled by state::regularShapeEnabled
    var selectedPenPresetId by state::selectedPenPresetId
    var selectedHighlighterPresetId by state::selectedHighlighterPresetId
}

@Stable
internal class CanvasSelectionUiState(private val state: CanvasUiState) {
    var selectionMenuVisible by state::selectionMenuVisible
    var selectionMenuAnchor by state::selectionMenuAnchor
    var activeLassoPageIndex by state::activeLassoPageIndex
    var selectedImageObjectId by state::selectedImageObjectId
    var imageTransformStartObject by state::imageTransformStartObject
}

@Stable
internal class CanvasInputState(private val state: CanvasUiState) {
    var inProgressStrokeId by state::inProgressStrokeId
    var inProgressInkId by state::inProgressInkId
    var activeStylusStroke by state::activeStylusStroke
    var activePredictionSession by state::activePredictionSession
    var activePointerId by state::activePointerId
    var activeStrokePageIndex by state::activeStrokePageIndex
    var activeStrokePageBounds by state::activeStrokePageBounds
    var activeStrokeCoordinateSpace by state::activeStrokeCoordinateSpace
    var activeStrokeInputBounds by state::activeStrokeInputBounds
    var inProgressStrokeClipBounds by state::inProgressStrokeClipBounds
    var activeStrokeEventToDocumentMatrix by state::activeStrokeEventToDocumentMatrix
    var touchNavigationActive by state::touchNavigationActive
    var touchNavigationCentroid by state::touchNavigationCentroid
    var touchNavigationSpan by state::touchNavigationSpan
    var touchNavigationPointerCount by state::touchNavigationPointerCount
    var inProgressOverlayVisible by state::inProgressOverlayVisible
}

@Stable
internal class CanvasTransientState(private val state: CanvasUiState) {
    var savedCanvasPageHeight by state::savedCanvasPageHeight
    var pendingPdfExportOptions by state::pendingPdfExportOptions
    var cursorPosition by state::cursorPosition
    var isEraserActive by state::isEraserActive
}

@Stable
internal class CanvasUiState(
    initialSavedCanvasPageHeight: Float?,
) {
    var loadVersion by mutableStateOf(0)
    var appliedLoadVersion by mutableStateOf(-1)

    var selectionMenuVisible by mutableStateOf(false)
    var selectionMenuAnchor by mutableStateOf<SelectionMenuAnchor?>(null)

    private var scaleState by mutableStateOf(-1f)
    private var offsetXState by mutableStateOf(0f)
    private var offsetYState by mutableStateOf(0f)
    var preciseScreenOriginDocumentX by mutableStateOf(0.0)
    var preciseScreenOriginDocumentY by mutableStateOf(0.0)
    var scale: Float
        get() = scaleState
        set(value) {
            scaleState = value
        }
    var offsetX: Float
        get() = offsetXState
        set(value) {
            offsetXState = value
            syncPreciseViewportFromProjectedOffsets()
        }
    var offsetY: Float
        get() = offsetYState
        set(value) {
            offsetYState = value
            syncPreciseViewportFromProjectedOffsets()
        }
    var isTransforming by mutableStateOf(false)

    var activeMenuTool by mutableStateOf<ToolType?>(null)

    /** The tool panel was last closed by a touch on the page, so it goes away without fading out. */
    var toolPanelClosedByPaperTouch by mutableStateOf(false)
    var shapesModeEnabled by mutableStateOf(false)

    var inProgressStrokeId by mutableStateOf<Int?>(null)
    private var inProgressInkIdState by mutableStateOf<InProgressStrokeId?>(null)
    var inProgressInkId: InProgressStrokeId?
        get() = inProgressInkIdState
        set(value) {
            inProgressInkIdState = value
            if (value == null) {
                // All input-clear paths already clear the AndroidX id. Keep the local
                // Compose interaction barrier coupled to that lifecycle as a safeguard.
                activeStylusStroke = false
            }
        }
    var activeStylusStroke by mutableStateOf(false)
    var activePredictionSession by mutableStateOf<StrokePredictionSession?>(null)
    private var activePointerIdState by mutableStateOf(-1)
    var activePointerId: Int
        get() = activePointerIdState
        set(value) {
            activePointerIdState = value
            if (value == -1) {
                // Input routing clears the active pointer for up, cancel, detach and reset.
                activeStylusStroke = false
            }
        }
    var activeStrokePageIndex by mutableStateOf<Int?>(null)
    var activeStrokePageBounds by mutableStateOf<RectF?>(null)
    var activeStrokeCoordinateSpace by mutableStateOf<StrokeCoordinateSpace?>(null)
    var activeStrokeInputBounds by mutableStateOf<RectF?>(null)
    var inProgressStrokeClipBounds by mutableStateOf<RectF?>(null)
    var activeStrokeEventToDocumentMatrix by mutableStateOf<Matrix?>(null)
    var touchNavigationActive by mutableStateOf(false)
    var touchNavigationCentroid by mutableStateOf<Offset?>(null)
    var touchNavigationSpan by mutableStateOf<Float?>(null)
    var touchNavigationPointerCount by mutableIntStateOf(0)
    var activeLassoPageIndex by mutableStateOf<Int?>(null)
    var inProgressOverlayVisible by mutableStateOf(false)

    var pendingShapeMode by mutableStateOf<ShapeToolMode?>(null)
    var pendingShapeRegularEnabled by mutableStateOf<Boolean?>(null)
    var pendingShapeBrush by mutableStateOf<Brush?>(null)
    var pendingShapePageIndex by mutableStateOf<Int?>(null)
    var pendingShapeRecognitionJob by mutableStateOf<Job?>(null)

    var activeMathPageIndex by mutableStateOf(0)
    var selectedMathWidgetIndex by mutableStateOf<Int?>(null)
    var selectedImageObjectId by mutableStateOf<Long?>(null)
    var imageTransformStartObject by mutableStateOf<ImageObjectData?>(null)
    var savedCanvasPageHeight by mutableStateOf(initialSavedCanvasPageHeight)
    var viewportFlingJob by mutableStateOf<Job?>(null)


    var pendingPdfExportOptions by mutableStateOf<NotePdfExportOptions?>(null)
    var toolbarBoundsPx by mutableStateOf<Rect?>(null)
    var statusBarHeightPx by mutableStateOf(0f)

    var savedCanvasWidth by mutableStateOf<Float?>(null)
    var savedCanvasHeight by mutableStateOf<Float?>(null)

    private var selectedToolTypeState by mutableStateOf(ToolType.PEN)
    var selectedToolType: ToolType
        get() = selectedToolTypeState
        set(value) {
            if (value == ToolType.LASSO && selectedToolTypeState != ToolType.LASSO) {
                toolBeforeLasso = selectedToolTypeState
            }
            selectedToolTypeState = value
            if (value == ToolType.PEN || value == ToolType.HIGHLIGHTER) {
                lastWritingToolType = value
            }
        }
    var lastWritingToolType by mutableStateOf(ToolType.PEN)
        private set

    /** The tool selected when lasso was last entered; leaving lasso returns to it. Not kept across tabs or restarts. */
    var toolBeforeLasso by mutableStateOf(ToolType.PEN)
        private set
    var selectedPenPresetId by mutableStateOf(BrushPresetId.DefaultPen1)
    var selectedHighlighterPresetId by mutableStateOf(BrushPresetId.DefaultHighlighter1)
    var selectedShapeMode by mutableStateOf(ShapeToolMode.AUTO)
    var regularShapeEnabled by mutableStateOf(false)

    var cursorPosition by mutableStateOf<Offset?>(null)
    var isEraserActive by mutableStateOf(false)
    var initialViewportSet by mutableStateOf(false)
    var lastViewportSize by mutableStateOf<Size?>(null)
    var lastViewportGeometry by mutableStateOf<CanvasViewportGeometry?>(null)
    var hasUserInteractedWithViewport by mutableStateOf(false)

    val viewport = CanvasViewportState(this)
    val tool = CanvasToolState(this)
    val selection = CanvasSelectionUiState(this)
    val input = CanvasInputState(this)
    val transient = CanvasTransientState(this)

    fun preciseViewportPosition(): PreciseViewportPosition {
        return PreciseViewportPosition(
            scale = scale,
            screenOriginDocumentX = preciseScreenOriginDocumentX,
            screenOriginDocumentY = preciseScreenOriginDocumentY,
        )
    }

    /** The position to save; null while the note loads, when the viewport is only a placeholder at its start. */
    fun viewportToSave(): PreciseViewportPosition? = preciseViewportPosition().takeIf {
        initialViewportSet && it.scale.isFinite() && it.scale > 0f &&
            it.screenOriginDocumentX.isFinite() && it.screenOriginDocumentY.isFinite()
    }

    fun updateViewport(position: PreciseViewportPosition) {
        scaleState = position.scale
        preciseScreenOriginDocumentX = position.screenOriginDocumentX
        preciseScreenOriginDocumentY = position.screenOriginDocumentY
        offsetXState = PreciseViewport.offsetX(position)
        offsetYState = PreciseViewport.offsetY(position)
    }

    fun updateViewport(scale: Float, offsetX: Float, offsetY: Float) {
        val precise = PreciseViewport.fromOffsets(
            scale = scale,
            offsetX = offsetX,
            offsetY = offsetY,
        )
        updateViewport(precise)
    }

    private fun syncPreciseViewportFromProjectedOffsets() {
        val precise = PreciseViewport.fromOffsets(
            scale = scaleState,
            offsetX = offsetXState,
            offsetY = offsetYState,
        )
        preciseScreenOriginDocumentX = precise.screenOriginDocumentX
        preciseScreenOriginDocumentY = precise.screenOriginDocumentY
    }
}

@Composable
internal fun rememberCanvasUiState(
    noteId: Long,
    initialSavedCanvasPageHeight: Float?,
): CanvasUiState {
    return remember(noteId) {
        CanvasUiState(initialSavedCanvasPageHeight = initialSavedCanvasPageHeight)
    }
}
