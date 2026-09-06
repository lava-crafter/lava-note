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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import com.lavacrafter.notes.FinishedStrokeHandoffOverlayView
import com.lavacrafter.notes.HistoryCanvasView
import com.lavacrafter.notes.HistoryCanvasRenderInputs
import com.lavacrafter.notes.LowLatencyInProgressStrokesHost
import com.lavacrafter.notes.SelectionOverlayView
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
import com.lavacrafter.notes.canvas.WorkspaceInputTrace
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.math.MathOverlayView
import com.lavacrafter.notes.ink.RenderedStrokeConfirmation
import com.lavacrafter.notes.ink.HistoryViewportInteraction
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.ToolType
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.canvas.math.CanvasMathState
import com.lavacrafter.notes.canvas.scene.CanvasSceneDiagnostics
import com.lavacrafter.notes.canvas.scene.CanvasSceneSnapshot
import com.lavacrafter.notes.canvas.scene.CanvasDocumentContentView
import com.lavacrafter.notes.canvas.viewport.toInProgressStrokeMaskPath

internal data class CanvasSurfaceContentState(
    val sceneSnapshot: CanvasSceneSnapshot,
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
            sceneSnapshot: CanvasSceneSnapshot,
        ): CanvasSurfaceContentState {
            return CanvasSurfaceContentState(
                sceneSnapshot = sceneSnapshot,
                drawingData = sceneSnapshot.drawingData,
                activeBranchId = sceneSnapshot.branchId,
                canvasConfig = sceneSnapshot.canvasConfig,
                canvasDimensions = sceneSnapshot.canvasDimensions,
                pageLayout = sceneSnapshot.pageLayout,
                canvasPageGapPx = sceneSnapshot.pageGapPx,
                noteId = sceneSnapshot.noteId,
                pageContents = sceneSnapshot.pageContents,
                imageObjects = sceneSnapshot.imageObjects,
                noteContentFileStore = sceneSnapshot.noteContentFileStore,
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
    val sceneSnapshot: CanvasSceneSnapshot,
    val viewportTransform: CanvasViewportTransform,
    val viewportRect: android.graphics.RectF,
    val settledRenderScaleBucket: Float,
    val minimumReachableViewportScale: Float,
    val isTransforming: Boolean,
    val historyZoomGestureActive: Boolean,
    val historyPresentationTransform: CanvasViewportTransform?,
    val loadVersion: Int,
    val appliedLoadVersion: Int,
    val useAndroidxInkBackend: Boolean,
    val inProgressStrokeClipBounds: android.graphics.Rect?,
    val inProgressStrokeMaskOcclusionBounds: List<android.graphics.Rect>,
    val inProgressOverlayVisible: Boolean,
    val selectedToolType: ToolType,
    val runtimeActive: Boolean,
) {
    companion object {
        fun from(
            sceneSnapshot: CanvasSceneSnapshot,
            loadVersion: Int,
            appliedLoadVersion: Int,
            useAndroidxInkBackend: Boolean,
            inputRouteState: CanvasInputRouteState,
            selectedToolType: ToolType,
            runtimeActive: Boolean,
            minimumReachableViewportScale: Float,
            historyZoomGestureActive: Boolean = false,
            inProgressStrokeMaskOcclusionBounds: List<android.graphics.Rect> = emptyList(),
        ): CanvasSurfaceRenderState {
            return CanvasSurfaceRenderState(
                sceneSnapshot = sceneSnapshot,
                viewportTransform = sceneSnapshot.viewport.transform,
                viewportRect = android.graphics.RectF(sceneSnapshot.viewport.documentRect),
                settledRenderScaleBucket = sceneSnapshot.viewport.transform.safeScale,
                minimumReachableViewportScale = minimumReachableViewportScale,
                isTransforming = sceneSnapshot.isInteracting,
                historyZoomGestureActive = historyZoomGestureActive,
                historyPresentationTransform = sceneSnapshot.viewport.presentationTransform,
                loadVersion = loadVersion,
                appliedLoadVersion = appliedLoadVersion,
                useAndroidxInkBackend = useAndroidxInkBackend,
                inProgressStrokeClipBounds = inputRouteState.inProgressStrokeClipBounds(sceneSnapshot.viewport.transform),
                inProgressStrokeMaskOcclusionBounds = inProgressStrokeMaskOcclusionBounds,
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
    val onPersistentLayerHostCreated: (CanvasPersistentLayerHost?) -> Unit,
    val onHistoryStrokeIdsRendered: (RenderedStrokeConfirmation) -> Unit,
    val onHandoffOverlayStrokeIdsRendered: (Set<Int>) -> Unit,
    val onMathOverlayViewCreated: (MathOverlayView?) -> Unit,
    val onDocumentContentViewCreated: (CanvasDocumentContentView?) -> Unit,
    val onMathOverlayTouchEvent: (MotionEvent) -> Boolean,
    val onHistoryCanvasViewCreated: (HistoryCanvasView?) -> Unit,
    val onFinishedStrokeHandoffOverlayCreated: (FinishedStrokeHandoffOverlayView?) -> Unit,
    val onLowLatencyHostCreated: (LowLatencyInProgressStrokesHost?) -> Unit,
    val onInProgressViewCreated: (InProgressStrokesView?) -> Unit,
    val onLowLatencyHoverEvent: (MotionEvent) -> Unit,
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
    val backgroundDrawingData = androidx.compose.runtime.remember { DrawingData() }
    // This is the physical Compose surface occupied by the background AndroidView, not the
    // document canvas dimensions (which can span many pages).
    val backgroundSurfaceSize = remember { mutableStateOf(IntSize.Zero) }
    // Content keeps the retained presentation transform. Background and history consume one live
    // viewport; history composes cached tiles first and may fill bounded pan misses while keeping
    // the last settled render-scale bucket as its quality reference.
    val sharedPresentationTransform = CanvasHistoryPresentationPolicy.resolve(
        isTransforming = renderState.isTransforming,
        viewportTransform = renderState.viewportTransform,
        historyPresentationTransform = renderState.historyPresentationTransform,
    )
    val liveViewport = CanvasHistoryPresentationPolicy.resolveLiveViewport(
        isTransforming = renderState.isTransforming,
        settledTransform = renderState.viewportTransform,
        settledViewport = renderState.viewportRect,
        historyPresentationTransform = renderState.historyPresentationTransform,
        surfaceWidthPx = backgroundSurfaceSize.value.width,
        surfaceHeightPx = backgroundSurfaceSize.value.height,
    )

    AndroidView(
        modifier = modifier.onSizeChanged { surfaceSize ->
            backgroundSurfaceSize.value = surfaceSize
        },
        factory = { ctx ->
            CanvasPersistentLayerHost(ctx).apply {
                backgroundView.setRenderingActive(renderState.runtimeActive)
                backgroundView.externalInvalidationDisabled = true
                backgroundView.applyRenderInputs(
                    backgroundHistoryCanvasRenderInputs(
                        contentState,
                        renderState,
                        backgroundDrawingData,
                        liveViewport,
                    )
                )
                contentView.applyScene(renderState.sceneSnapshot)
                contentView.setVisibleDocumentRect(liveViewport.documentRect)
                contentView.setImageDisplayScale(liveViewport.transform.safeScale)
                historyView.setRenderingActive(renderState.runtimeActive)
                historyView.externalInvalidationDisabled = true
                historyView.applyRenderInputs(
                    historyCanvasRenderInputs(contentState, renderState, liveViewport),
                )
                dispatchRenderState(
                    snapshot = renderState.sceneSnapshot,
                    liveViewport = liveViewport,
                    isTransforming = renderState.isTransforming,
                    zoomUnsettled = renderState.historyZoomGestureActive,
                    renderingActive = renderState.runtimeActive,
                )
                callbacksState.value.onPersistentLayerHostCreated(this)
                callbacks.onPageBackgroundCanvasViewCreated(backgroundView)
                callbacks.onDocumentContentViewCreated(contentView)
                callbacks.onHistoryCanvasViewCreated(historyView)
            }
        },
        update = { host ->
            callbacksState.value.onPersistentLayerHostCreated(host)
            val backgroundView = host.backgroundView
            val contentView = host.contentView
            val historyView = host.historyView

            backgroundView.setRenderingActive(renderState.runtimeActive)
            backgroundView.setInteracting(renderState.isTransforming)
            // Unlike ink/history, PDF viewport and tile inputs must follow the live transform.
            // Do not leave this layer frozen behind a View-only presentation transform.
            backgroundView.setViewportTransformPresentation(null)
            val backgroundChanged = backgroundView.applyRenderInputs(
                backgroundHistoryCanvasRenderInputs(contentState, renderState, backgroundDrawingData, liveViewport),
            )
            if (renderState.runtimeActive && (
                    renderState.appliedLoadVersion != renderState.loadVersion ||
                        backgroundChanged ||
                        renderState.isTransforming
                )
            ) {
                backgroundView.postInvalidateOnAnimation()
            }
            CanvasSceneDiagnostics.record("background", renderState.sceneSnapshot)
            callbacks.onPageBackgroundCanvasViewCreated(backgroundView)

            contentView.applyScene(renderState.sceneSnapshot)
            contentView.setVisibleDocumentRect(liveViewport.documentRect)
            contentView.setImageDisplayScale(liveViewport.transform.safeScale)
            callbacks.onDocumentContentViewCreated(contentView)
            if (sharedPresentationTransform != null) {
                contentView.setViewportTransformPresentation(sharedPresentationTransform)
                CanvasSceneDiagnostics.record("document-content", renderState.sceneSnapshot)
            } else {
                contentView.setViewportTransformPresentation(null)
                contentView.visibility = if (
                    contentState.imageObjects.isNotEmpty() || mathState.currentMathPageWidgets.isNotEmpty()
                ) {
                    android.view.View.VISIBLE
                } else {
                    android.view.View.INVISIBLE
                }
                CanvasSceneDiagnostics.record("document-content", renderState.sceneSnapshot)
            }

            historyView.setRenderingActive(renderState.runtimeActive)
            historyView.externalInvalidationDisabled = true
            historyView.onRenderedStrokeIds = callbacks.onHistoryStrokeIdsRendered
            historyView.setInteracting(renderState.isTransforming)
            val cacheOnlyCompositionWasActive = historyView.isCacheOnlyCompositionActive()
            // Like document content, history must let cached neighboring content enter the live
            // viewport without a retained whole-layer image hiding newly composed pixels.
            historyView.setViewportTransformPresentation(null)
            val historyChanged = historyView.applyRenderInputs(
                historyCanvasRenderInputs(contentState, renderState, liveViewport),
            )
            host.dispatchRenderState(
                snapshot = renderState.sceneSnapshot,
                liveViewport = liveViewport,
                isTransforming = renderState.isTransforming,
                zoomUnsettled = renderState.historyZoomGestureActive,
                renderingActive = renderState.runtimeActive,
            )
            if (!renderState.runtimeActive) {
                // Keep retained inputs current without scheduling work for a hidden tab.
            } else if (renderState.appliedLoadVersion != renderState.loadVersion) {
                callbacks.onAppliedLoadVersionChange(renderState.loadVersion)
                historyView.postInvalidateOnAnimation()
                callbacks.onRequestHistoryRedraw("surface-load-version", true)
            } else if (cacheOnlyCompositionWasActive && !renderState.isTransforming) {
                historyView.postInvalidateOnAnimation()
                callbacks.onRequestHistoryRedraw("surface-presentation-settle", true)
            } else if (historyChanged) {
                historyView.postInvalidateOnAnimation()
            }
            CanvasSceneDiagnostics.record("history", renderState.sceneSnapshot)
            callbacks.onHistoryCanvasViewCreated(historyView)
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
                renderWidgetBody = false
                renderEmbedBody = false
                showWidgetChrome = true
                this.viewportTransform = renderState.viewportTransform
                sceneGeneration = renderState.sceneSnapshot.generation.value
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
            view.sceneGeneration = renderState.sceneSnapshot.generation.value
            view.viewportRect = renderState.viewportRect
            view.mathWidgets = mathState.currentMathPageWidgets
            view.selectedWidgetIndex = mathState.selectedMathWidgetIndex
            view.previewWidgetIndex = mathState.mathSelectionPreviewWidgetIndex
            view.showAnchors = mathState.mathModeEnabled
            if (sharedPresentationTransform != null) {
                view.setViewportTransformPresentation(sharedPresentationTransform)
                CanvasSceneDiagnostics.record("math-interactive", renderState.sceneSnapshot)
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
            view.renderWidgetBody = false
            view.renderEmbedBody = false
            view.showWidgetChrome = true
            view.viewportTransform = renderState.viewportTransform
            view.invalidate()
            CanvasSceneDiagnostics.record("math-interactive", renderState.sceneSnapshot)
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
                sceneGeneration = renderState.sceneSnapshot.generation.value
                viewportRect = renderState.viewportRect
                pageLayout = contentState.pageLayout
                onRenderedStrokeIds = callbacks.onHandoffOverlayStrokeIdsRendered
                callbacks.onFinishedStrokeHandoffOverlayCreated(this)
            }
        },
        update = { view ->
            view.onRenderedStrokeIds = callbacks.onHandoffOverlayStrokeIdsRendered
            view.sceneGeneration = renderState.sceneSnapshot.generation.value
            if (sharedPresentationTransform != null) {
                view.setViewportTransformPresentation(sharedPresentationTransform)
                CanvasSceneDiagnostics.record("finished-stroke", renderState.sceneSnapshot)
                callbacks.onFinishedStrokeHandoffOverlayCreated(view)
                return@AndroidView
            }

            view.setViewportTransformPresentation(null)
            view.viewportTransform = renderState.viewportTransform
            view.viewportRect = renderState.viewportRect
            view.pageLayout = contentState.pageLayout
            CanvasSceneDiagnostics.record("finished-stroke", renderState.sceneSnapshot)
            callbacks.onFinishedStrokeHandoffOverlayCreated(view)
        }
    )

    // Keep the selection view visual-only and compose it before the stable input host.
    // Normal sibling order then places the ink host above it without a z-index that could
    // escape the surface layer and cover Compose menus.
    if (renderState.selectedToolType == ToolType.LASSO) {
        AndroidView(
            modifier = modifier,
            factory = { ctx ->
                SelectionOverlayView(ctx).apply {
                    setBackgroundColor(Color.TRANSPARENT)
                    setViewportTransform(renderState.viewportTransform)
                    visibility = android.view.View.VISIBLE
                    isClickable = false
                    isFocusable = false
                    isFocusableInTouchMode = false
                    importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    callbacks.onSelectionOverlayLongPressDetectorCreated(callbacks.selectionOverlayLongPressDetectorFactory(ctx))
                    callbacks.onSelectionOverlayViewCreated(this)
                }
            },
            update = { overlayView ->
                overlayView.setViewportTransform(renderState.viewportTransform)
                overlayView.setViewportTransformPresentation(sharedPresentationTransform)
                overlayView.visibility = android.view.View.VISIBLE
                overlayView.isClickable = false
                callbacks.onSelectionOverlayViewCreated(overlayView)
            }
        )
        DisposableEffect(Unit) {
            onDispose {
                callbacks.onSelectionOverlayLongPressDetectorCreated(null)
                callbacks.onSelectionOverlayViewCreated(null)
            }
        }
    }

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
                        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED && WorkspaceInputTrace.isBoundaryEvent(rawEvent)) {
                            Log.d(
                                LONG_NOTE_INK_EXPERIMENT_TAG,
                                "lowLatencyInkViewTouch: phase=enter noteId=${contentState.noteId} " +
                                    "${WorkspaceInputTrace.eventSummary(rawEvent)} host@${System.identityHashCode(this)} " +
                                    "ink@${System.identityHashCode(inkView)} hostAttached=${isAttachedToWindow} " +
                                    "inkAttached=${inkView.isAttachedToWindow}",
                            )
                        }
                        val handled = callbacksState.value.onLowLatencyTouchEvent(inkView, rawEvent)
                        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED && WorkspaceInputTrace.isBoundaryEvent(rawEvent)) {
                            Log.d(
                                LONG_NOTE_INK_EXPERIMENT_TAG,
                                "lowLatencyInkViewTouch: phase=exit noteId=${contentState.noteId} " +
                                    "handled=$handled ${WorkspaceInputTrace.eventSummary(rawEvent)}",
                            )
                        }
                        handled
                    }
                    inkView.setOnHoverListener { _, rawEvent ->
                        callbacksState.value.onLowLatencyHoverEvent(rawEvent)
                        false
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
                inkView.maskPath = appliedClipRect.toInProgressStrokeMaskPath(
                    viewWidth = host.width,
                    viewHeight = host.height,
                    occlusionBounds = renderState.inProgressStrokeMaskOcclusionBounds,
                )
                host.visibility = android.view.View.VISIBLE
                host.alpha = if (shouldRender) 1f else 0f
                inkView.visibility = android.view.View.VISIBLE
                host.recordSurfaceState(
                    noteId = contentState.noteId,
                    shouldRender = shouldRender,
                    clipRect = appliedClipRect,
                )
            }
        )
    }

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
    liveViewport: CanvasLiveViewport,
): HistoryCanvasRenderInputs {
    return HistoryCanvasRenderInputs(
        drawingData = contentState.drawingData,
        activeBranchId = contentState.activeBranchId,
        allowInteractiveTileMissRenders = renderState.selectedToolType.allowsInteractiveTileMissRenders(),
        cacheOnlyComposition = renderState.isTransforming,
        viewportInteraction = when {
            !renderState.isTransforming -> HistoryViewportInteraction.Settled
            renderState.historyZoomGestureActive -> HistoryViewportInteraction.Zoom
            else -> HistoryViewportInteraction.Pan
        },
        canvasConfig = contentState.canvasConfig,
        canvasDimensions = contentState.canvasDimensions,
        viewportTransform = liveViewport.transform,
        // This is deliberately the last settled scale, not the live pinch scale.
        renderScaleBucket = renderState.settledRenderScaleBucket,
        minimumReachableViewportScale = renderState.minimumReachableViewportScale,
        renderPageBackgrounds = false,
        viewportRect = liveViewport.documentRect,
        pageLayout = contentState.pageLayout,
        pageGapPx = contentState.canvasPageGapPx,
        noteId = contentState.noteId,
        pageContents = contentState.pageContents,
        noteContentFileStore = contentState.noteContentFileStore,
        sceneGeneration = contentState.sceneSnapshot.generation.value,
    )
}

private fun backgroundHistoryCanvasRenderInputs(
    contentState: CanvasSurfaceContentState,
    renderState: CanvasSurfaceRenderState,
    backgroundDrawingData: DrawingData,
    liveViewport: CanvasLiveViewport,
): HistoryCanvasRenderInputs {
    return HistoryCanvasRenderInputs(
        drawingData = backgroundDrawingData,
        activeBranchId = contentState.activeBranchId,
        allowInteractiveTileMissRenders = false,
        canvasConfig = contentState.canvasConfig,
        canvasDimensions = contentState.canvasDimensions,
        viewportTransform = liveViewport.transform,
        renderScaleBucket = liveViewport.transform.safeScale,
        minimumReachableViewportScale = liveViewport.transform.safeScale,
        renderPageBackgrounds = true,
        viewportRect = liveViewport.documentRect,
        pageLayout = contentState.pageLayout,
        pageGapPx = contentState.canvasPageGapPx,
        noteId = contentState.noteId,
        pageContents = contentState.pageContents,
        noteContentFileStore = contentState.noteContentFileStore,
        sceneGeneration = contentState.sceneSnapshot.generation.value,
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
