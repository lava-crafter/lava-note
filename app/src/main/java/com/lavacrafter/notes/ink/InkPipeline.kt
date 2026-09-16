package com.lavacrafter.notes.ink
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
import android.graphics.Matrix
import android.graphics.RectF
import android.view.MotionEvent
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.brush.Brush as InkBrush
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.ink.history.BaseHighInkHistoryRenderer
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace

interface InkInputBackend {
    val name: String
    val displayName: String

    fun createInkBrush(brush: Brush): InkBrush

    fun allocateStrokeId(): Int
    fun ensureNextIdAtLeast(nextValue: Int)

    fun toStrokeData(stroke: Stroke): StrokeData
    fun buildStrokeFromData(strokeData: StrokeData): Stroke?
    fun buildStrokeFromData(
        strokeData: StrokeData,
        strokeId: Int,
        translationX: Float = 0f,
        translationY: Float = 0f
    ): Stroke?

    fun buildStrokeFromPoints(
        strokeId: Int,
        brush: Brush,
        points: List<StrokePoint>,
        pageIndex: Int,
        strokeUnitLengthCm: Float = androidx.ink.strokes.StrokeInput.NO_STROKE_UNIT_LENGTH,
        coordinateSpace: StrokeCoordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
    ): Stroke?
    fun buildStrokeFromInkStroke(
        strokeId: Int,
        brush: Brush,
        inkStroke: InkStroke,
        pageIndex: Int,
        points: List<StrokePoint> = emptyList(),
        strokeUnitLengthCm: Float = androidx.ink.strokes.StrokeInput.NO_STROKE_UNIT_LENGTH,
        coordinateSpace: StrokeCoordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
    ): Stroke

    fun buildStrokeFromInkStroke(
        brush: Brush,
        inkStroke: InkStroke,
        pageIndex: Int,
        coordinateSpace: StrokeCoordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
    ): Stroke

    fun startInkStroke(
        view: InProgressStrokesView,
        event: MotionEvent,
        pointerId: Int,
        brush: InkBrush,
        motionEventToWorldMatrix: Matrix,
        strokeToWorldMatrix: Matrix
    ): InProgressStrokeId

    fun addToInkStroke(
        view: InProgressStrokesView,
        event: MotionEvent,
        pointerId: Int,
        strokeId: InProgressStrokeId,
        predictedEvent: MotionEvent? = null
    )

    fun finishInkStroke(view: InProgressStrokesView, event: MotionEvent, pointerId: Int, strokeId: InProgressStrokeId)
    fun cancelInkStroke(view: InProgressStrokesView, strokeId: InProgressStrokeId, event: MotionEvent)
    fun getFinishedInkStrokes(view: InProgressStrokesView): Map<InProgressStrokeId, InkStroke>
    fun removeFinishedInkStrokes(view: InProgressStrokesView, ids: Set<InProgressStrokeId>)
}

class AndroidxInkBackend(private val strokeManager: StrokeManager) : InkInputBackend {
    override val name: String = "androidx"
    override val displayName: String = "AndroidX Ink"

    private var cachedBrushSpec: Brush? = null
    private var cachedInkBrush: InkBrush? = null

    override fun createInkBrush(brush: Brush): InkBrush {
        if (brush == cachedBrushSpec) cachedInkBrush?.let { return it }
        return strokeManager.createInkBrush(brush).also { created ->
            cachedBrushSpec = brush
            cachedInkBrush = created
        }
    }

    override fun allocateStrokeId(): Int {
        return strokeManager.allocateStrokeId()
    }

    override fun ensureNextIdAtLeast(nextValue: Int) {
        strokeManager.ensureNextIdAtLeast(nextValue)
    }

    override fun toStrokeData(stroke: Stroke): StrokeData {
        return strokeManager.toStrokeData(stroke)
    }

    override fun buildStrokeFromData(strokeData: StrokeData): Stroke? {
        return strokeManager.buildStrokeFromData(strokeData)
    }

    override fun buildStrokeFromData(
        strokeData: StrokeData,
        strokeId: Int,
        translationX: Float,
        translationY: Float
    ): Stroke? {
        return strokeManager.buildStrokeFromData(strokeData, strokeId, translationX, translationY)
    }

    override fun buildStrokeFromPoints(
        strokeId: Int,
        brush: Brush,
        points: List<StrokePoint>,
        pageIndex: Int,
        strokeUnitLengthCm: Float,
        coordinateSpace: StrokeCoordinateSpace,
    ): Stroke? {
        return strokeManager.buildStrokeFromPoints(strokeId, brush, points, pageIndex, strokeUnitLengthCm, coordinateSpace)
    }

    override fun buildStrokeFromInkStroke(
        strokeId: Int,
        brush: Brush,
        inkStroke: InkStroke,
        pageIndex: Int,
        points: List<StrokePoint>,
        strokeUnitLengthCm: Float,
        coordinateSpace: StrokeCoordinateSpace,
    ): Stroke {
        return strokeManager.buildStrokeFromInkStroke(strokeId, brush, inkStroke, pageIndex, points, strokeUnitLengthCm, coordinateSpace)
    }

    override fun buildStrokeFromInkStroke(
        brush: Brush,
        inkStroke: InkStroke,
        pageIndex: Int,
        coordinateSpace: StrokeCoordinateSpace,
    ): Stroke {
        return strokeManager.buildStrokeFromInkStroke(brush, inkStroke, pageIndex, coordinateSpace)
    }

    override fun startInkStroke(
        view: InProgressStrokesView,
        event: MotionEvent,
        pointerId: Int,
        brush: InkBrush,
        motionEventToWorldMatrix: Matrix,
        strokeToWorldMatrix: Matrix
    ): InProgressStrokeId {
        return view.startStroke(event, pointerId, brush, motionEventToWorldMatrix, strokeToWorldMatrix)
    }

    override fun addToInkStroke(
        view: InProgressStrokesView,
        event: MotionEvent,
        pointerId: Int,
        strokeId: InProgressStrokeId,
        predictedEvent: MotionEvent?
    ) {
        if (predictedEvent != null) {
            view.addToStroke(event, pointerId, strokeId, predictedEvent)
        } else {
            view.addToStroke(event, pointerId, strokeId)
        }
    }

    override fun finishInkStroke(view: InProgressStrokesView, event: MotionEvent, pointerId: Int, strokeId: InProgressStrokeId) {
        view.finishStroke(event, pointerId, strokeId)
    }

    override fun cancelInkStroke(view: InProgressStrokesView, strokeId: InProgressStrokeId, event: MotionEvent) {
        view.cancelStroke(strokeId, event)
    }

    override fun getFinishedInkStrokes(view: InProgressStrokesView): Map<InProgressStrokeId, InkStroke> {
        return view.getFinishedStrokes()
    }

    override fun removeFinishedInkStrokes(view: InProgressStrokesView, ids: Set<InProgressStrokeId>) {
        view.removeFinishedStrokes(ids)
    }
}

object InkBackendFactory {
    fun createInputBackend(strokeManager: StrokeManager): InkInputBackend {
        return AndroidxInkBackend(strokeManager)
    }

    fun createHistoryRenderer(context: Context): InkHistoryRenderer {
        return RenderMemoryCoordinator.registerHistoryRenderer(BaseHighInkHistoryRenderer.create(context))
    }

    fun createBackgroundOnlyHistoryRenderer(): InkHistoryRenderer = BackgroundOnlyHistoryRenderer()
}
