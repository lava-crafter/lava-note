package com.lavacrafter.notes.canvas.input

import androidx.compose.runtime.Stable
import androidx.ink.authoring.InProgressStrokeId
import com.lavacrafter.notes.canvas.stroke.CanvasStrokeController
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.Brush
import java.util.concurrent.atomic.AtomicReference

@Stable
internal data class CanvasStrokeSession(
    val strokeControllerRef: AtomicReference<CanvasStrokeController?>,
    val strokeInputState: StrokeInputState,
    val inProgressInkBrushes: MutableMap<InProgressStrokeId, Brush>,
    val committedInkIds: MutableMap<InProgressStrokeId, Boolean>,
    val pendingStrokesByInkId: MutableMap<InProgressStrokeId, Stroke>,
    val pendingFinishedInkIds: MutableMap<InProgressStrokeId, Boolean>,
    val pendingShapeStrokes: MutableList<Stroke>,
    val shapeRecognitionScope: kotlinx.coroutines.CoroutineScope,
    val flushPendingShapeStrokesRef: AtomicReference<(String) -> Unit>,
    val touchNavigationController: TouchNavigationController,
)
