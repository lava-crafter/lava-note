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

import android.content.Context
import android.graphics.Color
import android.graphics.Rect as AndroidRect
import android.util.Log
import android.view.GestureDetector
import android.view.MotionEvent
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.viewinterop.AndroidView
import com.lavacrafter.notes.FinishedStrokeHandoffOverlayView
import com.lavacrafter.notes.HistoryCanvasView
import com.lavacrafter.notes.HistoryCanvasRenderInputs
import com.lavacrafter.notes.LowLatencyInProgressStrokesHost
import com.lavacrafter.notes.SelectionOverlayView
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.math.MathOverlayView
import com.lavacrafter.notes.ink.InkBackendFactory
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.ToolType
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.canvas.math.CanvasMathState
import com.lavacrafter.notes.canvas.viewport.toInProgressStrokeMaskPath

internal data class CanvasSurfaceContentState(
    val drawingData: DrawingData,
    val activeBranchId: String,
    val canvasConfig: CanvasConfig,
    val canvasDimensions: android.util.Size?,
    val pageLayout: PageLayout?,
    val canvasPageGapPx: Float,
    val noteId: Long,
    val pageContents: List<PageContentData>,
    val imageObjects: List<ImageObjectData>,
    val noteContentFileStore: NoteContentFileStore?,
){
    companion object {
        fun from(
            drawingData: DrawingData,
            activeBranchId: String,
            canvasConfig: CanvasConfig,
            canvasDimensions: android.util.Size?,
            pageLayout: PageLayout?,
            canvasPageGapPx: Float,
            noteId: Long,
            pageContents: List<PageContentData>,
            imageObjects: List<ImageObjectData>,
            noteContentFileStore: NoteContentFileStore?,
        ): CanvasSurfaceContentState {
            return CanvasSurfaceContentState(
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
            )
        }
    }
}

internal data class CanvasSurfaceMathState(
    val currentMathPageWidgets: List<MathWidget>,
    val selectedMathWidgetIndex: Int?,
    val mathSelectionPreviewWidgetIndex: Int?,
    val mathModeEnabled: Boolean,
    val showMathEditor: Boolean,
) {
    companion object {
        fun from(
            mathState: CanvasMathState,
            currentMathPageWidgets: List<MathWidget>,
        ): CanvasSurfaceMathState {
            return CanvasSurfaceMathState(
                currentMathPageWidgets = currentMathPageWidgets,
                selectedMathWidgetIndex = mathState.selectedMathWidgetIndex,
                mathSelectionPreviewWidgetIndex = mathState.mathSelectionPreviewWidgetIndex,
                mathModeEnabled = mathState.mathModeEnabled,
                showMathEditor = mathState.showMathEditor,
            )
        }
    }
}

internal data class CanvasSurfaceRenderState(
    val viewportTransform: CanvasViewportTransform,
    val viewportRect: android.graphics.RectF,
    val isTransforming: Boolean,
    val historyPresentationTransform: CanvasViewportTransform?,
    val loadVersion: Int,
    val appliedLoadVersion: Int,
    val useAndroidxInkBackend: Boolean,
    val inProgressStrokeClipBounds: android.graphics.Rect?,
    val inProgressOverlayVisible: Boolean,
    val selectedToolType: ToolType,
    val runtimeActive: Boolean,
) {
    companion object {
        fun from(
            viewportTransform: CanvasViewportTransform,
            viewportRect: android.graphics.RectF,
            isTransforming: Boolean,
            historyPresentationTransform: CanvasViewportTransform?,
            loadVersion: Int,
            appliedLoadVersion: Int,
            useAndroidxInkBackend: Boolean,
            inputRouteState: CanvasInputRouteState,
            selectedToolType: ToolType,
            runtimeActive: Boolean,
        ): CanvasSurfaceRenderState {
            return CanvasSurfaceRenderState(
                viewportTransform = viewportTransform,
                viewportRect = viewportRect,
                isTransforming = isTransforming,
                historyPresentationTransform = historyPresentationTransform,
                loadVersion = loadVersion,
                appliedLoadVersion = appliedLoadVersion,
                useAndroidxInkBackend = useAndroidxInkBackend,
                inProgressStrokeClipBounds = inputRouteState.inProgressStrokeClipBounds(viewportTransform),
                inProgressOverlayVisible = inputRouteState.inProgressOverlayVisible,
                selectedToolType = selectedToolType,
                runtimeActive = runtimeActive,
            )
        }
    }
}

internal data class CanvasSurfaceCallbacks(
    val onAppliedLoadVersionChange: (Int) -> Unit,
    val onRequestHistoryRedraw: (reason: String, immediate: Boolean) -> Unit,
    val onPageBackgroundCanvasViewCreated: (HistoryCanvasView?) -> Unit,
    val onHistoryStrokeIdsRendered: (Set<Int>) -> Unit,
    val onHandoffOverlayStrokeIdsRendered: (Set<Int>) -> Unit,
    val onMathOverlayViewCreated: (MathOverlayView?) -> Unit,
    val onMathOverlayTouchEvent: (MotionEvent) -> Boolean,
    val onHistoryCanvasViewCreated: (HistoryCanvasView?) -> Unit,
    val onFinishedStrokeHandoffOverlayCreated: (FinishedStrokeHandoffOverlayView?) -> Unit,
    val onLowLatencyHostCreated: (LowLatencyInProgressStrokesHost?) -> Unit,
    val onInProgressViewCreated: (InProgressStrokesView?) -> Unit,
    val onLowLatencyTouchEvent: (InProgressStrokesView, MotionEvent) -> Boolean,
    val onFinishedInkStrokes: (InProgressStrokesView, Map<InProgressStrokeId, InkStroke>) -> Unit,
    val onDrainFinishedInkCleanupQueue: (InProgressStrokesView) -> Unit,
    val onLowLatencyHostRender: () -> Unit,
    val onSelectionOverlayTouchEvent: (MotionEvent) -> Boolean,
    val selectionOverlayLongPressDetectorFactory: (Context) -> GestureDetector?,
    val onSelectionOverlayLongPressDetectorCreated: (GestureDetector?) -> Unit,
    val onSelectionOverlayViewCreated: (SelectionOverlayView?) -> Unit,
)

@Composable
internal fun BoxScope.CanvasSurfaceLayer(
    modifier: Modifier = Modifier,
    contentState: CanvasSurfaceContentState,
    mathState: CanvasSurfaceMathState,
    renderState: CanvasSurfaceRenderState,
    callbacks: CanvasSurfaceCallbacks,
) {
    val callbacksState = rememberUpdatedState(callbacks)
    val embedWidgets = mathState.currentMathPageWidgets.filter { widget -> widget.isEmbedWidget() }
    val backgroundDrawingData = androidx.compose.runtime.remember { DrawingData() }
    // All retained layers must present the same already-rendered viewport for the full gesture.
    // In particular, do not advance either HistoryCanvasView's render inputs until it settles.
    val sharedPresentationTransform = CanvasHistoryPresentationPolicy.resolve(
        isTransforming = renderState.isTransforming,
        viewportTransform = renderState.viewportTransform,
        historyPresentationTransform = renderState.historyPresentationTransform,
    )

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            HistoryCanvasView(
                context = ctx,
                historyRenderer = InkBackendFactory.createBackgroundOnlyHistoryRenderer(),
            ).apply {
                setRenderingActive(renderState.runtimeActive)
                setBackgroundColor(Color.rgb(232, 232, 234))
                isClickable = false
                isFocusable = false
                isFocusableInTouchMode = false
                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                externalInvalidationDisabled = true
                applyRenderInputs(backgroundHistoryCanvasRenderInputs(contentState, renderState, backgroundDrawingData))
                callbacks.onPageBackgroundCanvasViewCreated(this)
            }
        },
        update = { view ->
            view.setRenderingActive(renderState.runtimeActive)
            view.setInteracting(renderState.isTransforming)
            if (sharedPresentationTransform != null) {
                view.setViewportTransformPresentation(sharedPresentationTransform)
                callbacks.onPageBackgroundCanvasViewCreated(view)
                return@AndroidView
            }

            val presentationWasActive = view.isViewportTransformPresentationActive()
            view.setViewportTransformPresentation(null)
            val changed = view.applyRenderInputs(backgroundHistoryCanvasRenderInputs(contentState, renderState, backgroundDrawingData))
            if (renderState.runtimeActive && (
                    presentationWasActive ||
                        renderState.appliedLoadVersion != renderState.loadVersion ||
                        changed
                )
            ) {
                view.postInvalidateOnAnimation()
            }
            callbacks.onPageBackgroundCanvasViewCreated(view)
        }
    )

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            MathOverlayView(ctx).apply {
                setBackgroundColor(Color.TRANSPARENT)
                isClickable = false
                isFocusable = false
                isFocusableInTouchMode = false
                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                renderWidgetBody = true
                renderEmbedBody = true
                showWidgetChrome = false
                this.viewportTransform = renderState.viewportTransform
                this.viewportRect = renderState.viewportRect
                mathWidgets = embedWidgets
            }
        },
        update = { view ->
            if (sharedPresentationTransform != null) {
                view.setViewportTransformPresentation(sharedPresentationTransform)
                return@AndroidView
            }

            view.setViewportTransformPresentation(null)
            view.visibility = if (embedWidgets.isNotEmpty()) android.view.View.VISIBLE else android.view.View.INVISIBLE
            view.scaleX = 1f
            view.scaleY = 1f
            view.translationX = 0f
            view.translationY = 0f
            view.pivotX = 0f
            view.pivotY = 0f
            view.renderWidgetBody = true
            view.renderEmbedBody = true
            view.showWidgetChrome = false
            view.viewportTransform = renderState.viewportTransform
            view.viewportRect = renderState.viewportRect
            view.mathWidgets = embedWidgets
            view.selectedWidgetIndex = null
            view.previewWidgetIndex = null
            view.showAnchors = false
            view.invalidate()
        }
    )

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            HistoryCanvasView(ctx).apply {
                setRenderingActive(renderState.runtimeActive)
                externalInvalidationDisabled = true
                applyRenderInputs(historyCanvasRenderInputs(contentState, renderState))
                callbacks.onHistoryCanvasViewCreated(this)
            }
        },
        update = { view ->
            view.setRenderingActive(renderState.runtimeActive)
            view.externalInvalidationDisabled = true
            view.onRenderedStrokeIds = callbacks.onHistoryStrokeIdsRendered
            view.setInteracting(renderState.isTransforming)
            if (sharedPresentationTransform != null) {
                view.setViewportTransformPresentation(sharedPresentationTransform)
                callbacks.onHistoryCanvasViewCreated(view)
                return@AndroidView
            }

            val presentationWasActive = view.isViewportTransformPresentationActive()
            view.setViewportTransformPresentation(null)
            val changed = view.applyRenderInputs(historyCanvasRenderInputs(contentState, renderState))
            if (!renderState.runtimeActive) {
                // Keep retained inputs current without scheduling work for a hidden tab.
            } else if (renderState.appliedLoadVersion != renderState.loadVersion) {
                callbacks.onAppliedLoadVersionChange(renderState.loadVersion)
                view.postInvalidateOnAnimation()
                callbacks.onRequestHistoryRedraw("surface-load-version", true)
            } else if (presentationWasActive) {
                view.postInvalidateOnAnimation()
                callbacks.onRequestHistoryRedraw("surface-presentation-settle", true)
            } else if (changed) {
                callbacks.onRequestHistoryRedraw("surface-state", false)
            }
            callbacks.onHistoryCanvasViewCreated(view)
        }
    )

    AndroidView(
        modifier = modifier
            .pointerInteropFilter { event -> callbacksState.value.onMathOverlayTouchEvent(event) },
        factory = { ctx ->
            MathOverlayView(ctx).apply {
                setBackgroundColor(Color.TRANSPARENT)
                isClickable = false
                isFocusable = false
                isFocusableInTouchMode = false
                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                renderWidgetBody = true
                renderEmbedBody = false
                showWidgetChrome = true
                this.viewportTransform = renderState.viewportTransform
                this.viewportRect = renderState.viewportRect
                mathWidgets = mathState.currentMathPageWidgets
                selectedWidgetIndex = mathState.selectedMathWidgetIndex
                previewWidgetIndex = mathState.mathSelectionPreviewWidgetIndex
                showAnchors = mathState.mathModeEnabled
                visibility = if (
                    mathState.mathModeEnabled ||
                    mathState.showMathEditor ||
                    mathState.currentMathPageWidgets.isNotEmpty() ||
                    mathState.mathSelectionPreviewWidgetIndex != null
                ) {
                    android.view.View.VISIBLE
                } else {
                    android.view.View.INVISIBLE
                }
                callbacks.onMathOverlayViewCreated(this)
            }
        },
        update = { view ->
            if (sharedPresentationTransform != null) {
                view.setViewportTransformPresentation(sharedPresentationTransform)
                callbacks.onMathOverlayViewCreated(view)
                return@AndroidView
            }

            view.setViewportTransformPresentation(null)
            val mathOverlayVisible = mathState.mathModeEnabled ||
                mathState.showMathEditor ||
                mathState.currentMathPageWidgets.isNotEmpty() ||
                mathState.mathSelectionPreviewWidgetIndex != null
            view.visibility = if (mathOverlayVisible) android.view.View.VISIBLE else android.view.View.INVISIBLE
            view.scaleX = 1f
            view.scaleY = 1f
            view.translationX = 0f
            view.translationY = 0f
            view.pivotX = 0f
            view.pivotY = 0f
            view.renderWidgetBody = true
            view.renderEmbedBody = false
            view.showWidgetChrome = true
            view.viewportTransform = renderState.viewportTransform
            view.viewportRect = renderState.viewportRect
            view.mathWidgets = mathState.currentMathPageWidgets
            view.selectedWidgetIndex = mathState.selectedMathWidgetIndex
            view.previewWidgetIndex = mathState.mathSelectionPreviewWidgetIndex
            view.showAnchors = mathState.mathModeEnabled
            view.invalidate()
            callbacks.onMathOverlayViewCreated(view)
        }
    )

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            FinishedStrokeHandoffOverlayView(ctx).apply {
                setBackgroundColor(Color.TRANSPARENT)
                isClickable = false
                isFocusable = false
                isFocusableInTouchMode = false
                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                viewportTransform = renderState.viewportTransform
                viewportRect = renderState.viewportRect
                pageLayout = contentState.pageLayout
                onRenderedStrokeIds = callbacks.onHandoffOverlayStrokeIdsRendered
                callbacks.onFinishedStrokeHandoffOverlayCreated(this)
            }
        },
        update = { view ->
            view.onRenderedStrokeIds = callbacks.onHandoffOverlayStrokeIdsRendered
            if (sharedPresentationTransform != null) {
                view.setViewportTransformPresentation(sharedPresentationTransform)
                callbacks.onFinishedStrokeHandoffOverlayCreated(view)
                return@AndroidView
            }

            view.setViewportTransformPresentation(null)
            view.viewportTransform = renderState.viewportTransform
            view.viewportRect = renderState.viewportRect
            view.pageLayout = contentState.pageLayout
            callbacks.onFinishedStrokeHandoffOverlayCreated(view)
        }
    )

    if (renderState.useAndroidxInkBackend) {
        AndroidView(
            modifier = modifier,
            factory = { ctx ->
                LowLatencyInProgressStrokesHost(ctx).apply {
                    val inkView = inProgressView
                    callbacksState.value.onLowLatencyHostCreated(this)
                    callbacksState.value.onInProgressViewCreated(inkView)
                    inkView.addFinishedStrokesListener(object : androidx.ink.authoring.InProgressStrokesFinishedListener {
                        override fun onStrokesFinished(strokes: Map<InProgressStrokeId, InkStroke>) {
                            if (strokes.isNotEmpty()) {
                                callbacksState.value.onFinishedInkStrokes(inkView, strokes)
                            }
                        }
                    })
                    inkView.setOnTouchListener { _, rawEvent ->
                        callbacksState.value.onLowLatencyTouchEvent(inkView, rawEvent)
                    }
                }
            },
            update = { host ->
                val inkView = host.inProgressView
                val requestedClipRect = renderState.inProgressStrokeClipBounds
                val shouldRender = renderState.inProgressOverlayVisible && !renderState.isTransforming
                val previousClipRect = inkView.clipBounds?.let(::AndroidRect)
                val outsideHost = requestedClipRect != null && (
                    requestedClipRect.right <= 0 ||
                        requestedClipRect.bottom <= 0 ||
                        requestedClipRect.left >= host.width ||
                        requestedClipRect.top >= host.height
                    )
                val invalidClip = shouldRender && requestedClipRect != null && (requestedClipRect.isEmpty || outsideHost)
                if (invalidClip && !host.lastClipStateInvalid && LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
                    Log.w(
                        LONG_NOTE_INK_EXPERIMENT_TAG,
                        "clipUpdate invalid: clip=$requestedClipRect host=${host.width}x${host.height} empty=${requestedClipRect.isEmpty} outsideHost=$outsideHost"
                    )
                }
                host.lastClipStateInvalid = invalidClip
                val appliedClipRect = if (shouldRender && !invalidClip) requestedClipRect else null
                if (!sameRect(previousClipRect, appliedClipRect)) {
                    host.setClipRect(appliedClipRect)
                }
                inkView.clipBounds = appliedClipRect
                inkView.maskPath = appliedClipRect.toInProgressStrokeMaskPath(host.width, host.height)
                host.visibility = android.view.View.VISIBLE
                host.alpha = if (shouldRender) 1f else 0f
                inkView.visibility = android.view.View.VISIBLE
            }
        )
    }

    AndroidView(
        modifier = if (renderState.selectedToolType == ToolType.LASSO) {
            modifier
                .pointerInteropFilter { event -> callbacks.onSelectionOverlayTouchEvent(event) }
        } else {
            modifier
        },
        factory = { ctx ->
            SelectionOverlayView(ctx).apply {
                setBackgroundColor(Color.TRANSPARENT)
                setViewportTransform(renderState.viewportTransform)
                visibility = android.view.View.GONE
                isClickable = true
                isFocusable = false
                isFocusableInTouchMode = false
                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                callbacks.onSelectionOverlayLongPressDetectorCreated(callbacks.selectionOverlayLongPressDetectorFactory(ctx))
                callbacks.onSelectionOverlayViewCreated(this)
            }
        },
        update = { overlayView ->
            val lassoActive = renderState.selectedToolType == ToolType.LASSO
            overlayView.scaleX = 1f
            overlayView.scaleY = 1f
            overlayView.translationX = 0f
            overlayView.translationY = 0f
            overlayView.pivotX = 0f
            overlayView.pivotY = 0f
            overlayView.setViewportTransform(renderState.viewportTransform)
            overlayView.isClickable = lassoActive
            if (lassoActive && overlayView.visibility != android.view.View.VISIBLE) {
                overlayView.visibility = android.view.View.VISIBLE
            }
            callbacks.onSelectionOverlayViewCreated(overlayView)
        }
    )
}

private fun sameRect(left: AndroidRect?, right: AndroidRect?): Boolean {
    if (left == null || right == null) {
        return left == null && right == null
    }
    return left.left == right.left &&
        left.top == right.top &&
        left.right == right.right &&
        left.bottom == right.bottom
}

private fun historyCanvasRenderInputs(
    contentState: CanvasSurfaceContentState,
    renderState: CanvasSurfaceRenderState,
): HistoryCanvasRenderInputs {
    return HistoryCanvasRenderInputs(
        drawingData = contentState.drawingData,
        activeBranchId = contentState.activeBranchId,
        allowInteractiveTileMissRenders = renderState.selectedToolType.allowsInteractiveTileMissRenders(),
        canvasConfig = contentState.canvasConfig,
        canvasDimensions = contentState.canvasDimensions,
        viewportTransform = renderState.viewportTransform,
        renderScaleBucket = renderState.viewportTransform.safeScale,
        renderPageBackgrounds = false,
        viewportRect = renderState.viewportRect,
        pageLayout = contentState.pageLayout,
        pageGapPx = contentState.canvasPageGapPx,
        noteId = contentState.noteId,
        pageContents = contentState.pageContents,
        imageObjects = contentState.imageObjects,
        noteContentFileStore = contentState.noteContentFileStore,
    )
}

private fun backgroundHistoryCanvasRenderInputs(
    contentState: CanvasSurfaceContentState,
    renderState: CanvasSurfaceRenderState,
    backgroundDrawingData: DrawingData,
): HistoryCanvasRenderInputs {
    return HistoryCanvasRenderInputs(
        drawingData = backgroundDrawingData,
        activeBranchId = contentState.activeBranchId,
        allowInteractiveTileMissRenders = false,
        canvasConfig = contentState.canvasConfig,
        canvasDimensions = contentState.canvasDimensions,
        viewportTransform = renderState.viewportTransform,
        renderScaleBucket = renderState.viewportTransform.safeScale,
        renderPageBackgrounds = true,
        viewportRect = renderState.viewportRect,
        pageLayout = contentState.pageLayout,
        pageGapPx = contentState.canvasPageGapPx,
        noteId = contentState.noteId,
        pageContents = contentState.pageContents,
        imageObjects = emptyList(),
        noteContentFileStore = contentState.noteContentFileStore,
    )
}

private fun ToolType.allowsInteractiveTileMissRenders(): Boolean {
    return when (this) {
        ToolType.PEN,
        ToolType.HIGHLIGHTER,
        ToolType.ERASER,
        ToolType.SHAPES -> true
        ToolType.LASSO -> false
    }
}
