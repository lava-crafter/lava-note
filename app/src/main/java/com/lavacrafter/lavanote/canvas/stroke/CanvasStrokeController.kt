package com.lavacrafter.notes.canvas.stroke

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

import android.util.Log
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.HistoryCanvasView
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.HistoryAction
import com.lavacrafter.notes.ink.InkInputBackend
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.Brush
import java.util.concurrent.atomic.AtomicInteger

internal class CanvasStrokeController(
    private val noteId: Long,
    private val state: CanvasUiState,
    private val drawingData: com.lavacrafter.notes.data.DrawingData,
    private val historyController: CanvasHistoryController,
    private val historyCanvasViewProvider: () -> HistoryCanvasView?,
    private val currentBrushProvider: () -> Brush,
    private val currentStrokeUnitLengthCmProvider: () -> Float,
    private val contentRepository: DocumentSource,
    private val pendingOperationCount: AtomicInteger,
    private val persistChanges: (String, suspend () -> Unit) -> kotlinx.coroutines.Job,
    private val recordPendingOperation: () -> Unit,
    private val compactNow: () -> kotlinx.coroutines.Job?,
    private val inProgressInkBrushes: MutableMap<InProgressStrokeId, Brush>,
    private val committedInkIds: MutableMap<InProgressStrokeId, Boolean>,
    private val pendingStrokesByInkId: MutableMap<InProgressStrokeId, Stroke>,
    private val onCommitFinishedStroke: (Stroke) -> Unit,
    private val onRefreshInProgressOverlayVisibility: () -> Unit,
    private val inkBackend: InkInputBackend,
) {
    fun commitFinishedStroke(stroke: Stroke) {
        Log.d(
            "CanvasScreen",
            "commitFinishedStroke: strokeId=${stroke.id} pageIndex=${stroke.pageIndex} points=${stroke.points.size} activePointerId=${state.activePointerId} inProgressInkId=${state.inProgressInkId} inProgressStrokeId=${state.inProgressStrokeId}"
        )
        synchronized(drawingData.lock) {
            drawingData.strokes.add(stroke)
            historyController.addUndoAction(HistoryAction.AddStroke(stroke))
            historyController.clearRedo()
            Log.d(
                "CanvasScreen",
                "commitFinishedStroke: stored strokeId=${stroke.id} totalStrokes=${drawingData.strokes.size} contentRevision=${drawingData.contentRevision} undo=${drawingData.undoStack.size} redo=${drawingData.redoStack.size}"
            )
        }
        if (historyCanvasViewProvider() == null) {
            Log.e("CanvasScreen", "commitFinishedStroke: historyCanvasViewRef is NULL!")
        }
        historyCanvasViewProvider()?.addStroke(stroke)
        persistChanges("appendAdd noteId=$noteId strokeId=${stroke.id}") {
            contentRepository.appendAdd(noteId, stroke)
            recordPendingOperation()
            if (pendingOperationCount.get() >= 50) {
                compactNow()
            }
        }
    }

    fun finishActiveStrokeForCompaction(): Stroke? {
        val activeStrokeId = state.inProgressStrokeId ?: return null
        val unfinishedStroke = inkBackend.finishStroke(activeStrokeId, null)
        val activeInkId = state.inProgressInkId
        if (activeInkId != null) {
            committedInkIds[activeInkId] = true
            inProgressInkBrushes.remove(activeInkId)
            pendingStrokesByInkId.remove(activeInkId)
        }
        state.activePredictionSession = null
        state.inProgressStrokeId = null
        state.inProgressInkId = null
        state.activePointerId = -1
        state.activeStrokeEventToDocumentMatrix = null
        state.inProgressOverlayVisible = false
        onRefreshInProgressOverlayVisibility()

        unfinishedStroke?.let { stroke ->
            synchronized(drawingData.lock) {
                if (drawingData.strokes.none { it.id == stroke.id }) {
                    drawingData.strokes.add(stroke)
                    historyController.addUndoAction(HistoryAction.AddStroke(stroke))
                    historyController.clearRedo()
                }
            }
            historyCanvasViewProvider()?.addStroke(stroke)
        }
        return unfinishedStroke
    }

    fun commitAndDrainFinishedSdkStrokes(
        inkView: InProgressStrokesView,
        finishedStrokes: Map<InProgressStrokeId, InkStroke>? = null,
    ): Int {
        var committedCount = 0
        try {
            val finished = finishedStrokes ?: inkBackend.getFinishedInkStrokes(inkView)
            Log.d(
                "CanvasScreen",
                "commitAndDrainFinishedSdkStrokes: enter finishedCount=${finished.size} activePointerId=${state.activePointerId} inProgressInkId=${state.inProgressInkId} inProgressStrokeId=${state.inProgressStrokeId} overlayVisible=${state.inProgressOverlayVisible}"
            )
            if (finished.isNotEmpty()) {
                for ((inkId, inkStroke) in finished) {
                    val pendingStroke = pendingStrokesByInkId[inkId]
                    val fallbackBrush = pendingStroke?.brush ?: inProgressInkBrushes[inkId] ?: currentBrushProvider()
                    val fallbackPageIndex = pendingStroke?.pageIndex ?: state.activeStrokePageIndex ?: 0
                    val fallbackStrokeId = pendingStroke?.id ?: inkBackend.allocateStrokeId()
                    val renderReadyStroke = inkBackend.buildStrokeFromInkStroke(
                        fallbackStrokeId,
                        fallbackBrush,
                        inkStroke,
                        fallbackPageIndex,
                        pendingStroke?.points ?: emptyList(),
                        pendingStroke?.strokeUnitLengthCm ?: currentStrokeUnitLengthCmProvider()
                    )
                    val pendingBounds = pendingStroke?.bounds
                    val sdkBounds = renderReadyStroke.bounds
                    val resolvedBounds = pendingBounds ?: sdkBounds
                    val mergedStroke = if (resolvedBounds != renderReadyStroke.bounds) {
                        renderReadyStroke.copy(bounds = resolvedBounds)
                    } else {
                        renderReadyStroke
                    }

                    inProgressInkBrushes.remove(inkId)

                    val shouldCommit = committedInkIds.putIfAbsent(inkId, true) == null
                    if (shouldCommit) {
                        if (pendingStroke != null) {
                            if (pendingBounds == null && sdkBounds != null) {
                                Log.w(
                                    "CanvasScreen",
                                    "commitAndDrainFinishedSdkStrokes: pending bounds missing, sdkBounds=$sdkBounds strokeId=${pendingStroke.id}"
                                )
                            } else if (sdkBounds != null && pendingBounds != null) {
                                val pendingArea = pendingBounds.width().coerceAtLeast(1f) * pendingBounds.height().coerceAtLeast(1f)
                                val sdkArea = sdkBounds.width().coerceAtLeast(1f) * sdkBounds.height().coerceAtLeast(1f)
                                val areaRatio = if (pendingArea > sdkArea) pendingArea / sdkArea else sdkArea / pendingArea
                                if (areaRatio > 6f) {
                                    Log.w(
                                        "CanvasScreen",
                                        "commitAndDrainFinishedSdkStrokes: SDK/pending bounds diverge strokeId=${pendingStroke.id} areaRatio=$areaRatio pending=$pendingBounds sdk=$sdkBounds"
                                    )
                                }
                            }

                            onCommitFinishedStroke(mergedStroke)
                            committedCount += 1
                            Log.d(
                                "CanvasScreen",
                                "commitAndDrainFinishedSdkStrokes: committed inkId=$inkId strokeId=${mergedStroke.id} source=sdk-finished"
                            )
                        } else {
                            onCommitFinishedStroke(mergedStroke)
                            committedCount += 1
                            Log.w("CanvasScreen", "commitAndDrainFinishedSdkStrokes: missing pending stroke for inkId=$inkId, committed fallback")
                        }
                    }

                    inkBackend.removeFinishedInkStrokes(inkView, setOf(inkId))
                    if (pendingStroke != null) {
                        pendingStrokesByInkId.putIfAbsent(inkId, mergedStroke)
                    }
                }
                onRefreshInProgressOverlayVisibility()
                Log.d(
                    "CanvasScreen",
                    "commitAndDrainFinishedSdkStrokes: handled=${finished.size} pending=${pendingStrokesByInkId.size} committed=${committedInkIds.size} overlayVisible=${state.inProgressOverlayVisible}"
                )
            }
        } catch (t: Throwable) {
            Log.w("CanvasScreen", "commitAndDrainFinishedSdkStrokes failed", t)
        }
        return committedCount
    }
}
