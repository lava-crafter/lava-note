package com.lavacrafter.notes.ink

import android.app.ActivityManager
import android.content.Context
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.util.Log
import android.view.MotionEvent
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.authoring.ExperimentalCustomShapeWorkflowApi
import androidx.ink.authoring.InkShapeWorkflow
import androidx.ink.brush.Brush as InkBrush
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush

interface InkInputBackend {
    val name: String
    val displayName: String

    fun prepareInProgressView(view: InProgressStrokesView, handoffDebounceTimeMs: Long)
    fun createInkBrush(brush: Brush): InkBrush

    fun startStroke(
        event: MotionEvent,
        brush: Brush,
        pageIndex: Int,
        pageBounds: RectF,
        strokeUnitLengthCm: Float = androidx.ink.strokes.StrokeInput.NO_STROKE_UNIT_LENGTH
    ): Int
    fun addToStroke(id: Int, event: MotionEvent, pointerIndex: Int)
    fun finishStroke(id: Int, event: MotionEvent?): Stroke?
    fun cancelStroke(id: Int)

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

    fun buildStrokeFromPoints(strokeId: Int, brush: Brush, points: List<StrokePoint>, pageIndex: Int): Stroke?
    fun buildStrokeFromInkStroke(
        strokeId: Int,
        brush: Brush,
        inkStroke: InkStroke,
        pageIndex: Int,
        points: List<StrokePoint> = emptyList(),
        strokeUnitLengthCm: Float = androidx.ink.strokes.StrokeInput.NO_STROKE_UNIT_LENGTH
    ): Stroke

    fun buildStrokeFromInkStroke(brush: Brush, inkStroke: InkStroke, pageIndex: Int): Stroke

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

    override fun prepareInProgressView(view: InProgressStrokesView, handoffDebounceTimeMs: Long) {
        view.setBackgroundColor(Color.TRANSPARENT)
        view.handoffDebounceTimeMs = handoffDebounceTimeMs
        installForcePathWorkflow(view)
    }

    @OptIn(ExperimentalCustomShapeWorkflowApi::class)
    private fun installForcePathWorkflow(view: InProgressStrokesView) {
        val inProgressShapesView =
            runCatching {
                val field = view.javaClass.getDeclaredField("inProgressShapesView")
                field.isAccessible = true
                field.get(view)
            }.getOrElse { throwable ->
                Log.w(
                    "InkPipeline",
                    "Unable to access InProgressStrokesView internals; using the default Ink workflow",
                    throwable,
                )
                return
            } ?: return

        val safeWorkflow = InkShapeWorkflow {
            CanvasStrokeRenderer.create(forcePathRendering = true)
        }

        runCatching {
            val setter =
                inProgressShapesView.javaClass.methods.firstOrNull {
                    it.name == "setCustomShapeWorkflow" && it.parameterTypes.size == 1
                } ?: throw NoSuchMethodException("setCustomShapeWorkflow")
            setter.invoke(inProgressShapesView, safeWorkflow)
        }.onFailure { throwable ->
            Log.w(
                "InkPipeline",
                "Unable to install the force-path Ink workflow; using the default Ink workflow",
                throwable,
            )
        }
    }

    override fun createInkBrush(brush: Brush): InkBrush {
        return strokeManager.createInkBrush(brush)
    }

    override fun startStroke(
        event: MotionEvent,
        brush: Brush,
        pageIndex: Int,
        pageBounds: RectF,
        strokeUnitLengthCm: Float
    ): Int {
        return strokeManager.startStroke(event, brush, pageIndex, pageBounds, strokeUnitLengthCm)
    }

    override fun addToStroke(id: Int, event: MotionEvent, pointerIndex: Int) {
        strokeManager.addToStroke(id, event, pointerIndex)
    }

    override fun finishStroke(id: Int, event: MotionEvent?): Stroke? {
        return strokeManager.finishStroke(id, event)
    }

    override fun cancelStroke(id: Int) {
        strokeManager.cancelStroke(id)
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

    override fun buildStrokeFromPoints(strokeId: Int, brush: Brush, points: List<StrokePoint>, pageIndex: Int): Stroke? {
        return strokeManager.buildStrokeFromPoints(strokeId, brush, points, pageIndex)
    }

    override fun buildStrokeFromInkStroke(
        strokeId: Int,
        brush: Brush,
        inkStroke: InkStroke,
        pageIndex: Int,
        points: List<StrokePoint>,
        strokeUnitLengthCm: Float
    ): Stroke {
        return strokeManager.buildStrokeFromInkStroke(strokeId, brush, inkStroke, pageIndex, points, strokeUnitLengthCm)
    }

    override fun buildStrokeFromInkStroke(brush: Brush, inkStroke: InkStroke, pageIndex: Int): Stroke {
        return strokeManager.buildStrokeFromInkStroke(brush, inkStroke, pageIndex)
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
    private const val HISTORY_TILE_SIZE_PX = 512
    private const val HISTORY_CACHE_MIN_KB = 16 * 1024
    private const val HISTORY_CACHE_MAX_KB = 64 * 1024
    private const val HISTORY_CACHE_FRACTION = 8

    fun createInputBackend(strokeManager: StrokeManager): InkInputBackend {
        return AndroidxInkBackend(strokeManager)
    }

    fun createHistoryRenderer(context: Context): InkHistoryRenderer {
        val activityManager = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memoryClassKb = (activityManager?.memoryClass ?: 256) * 1024
        val cacheSizeKb = (memoryClassKb / HISTORY_CACHE_FRACTION).coerceIn(HISTORY_CACHE_MIN_KB, HISTORY_CACHE_MAX_KB)
        return TiledInkHistoryRenderer(
            delegate = AndroidxInkHistoryRenderer(),
            tileSizePx = HISTORY_TILE_SIZE_PX,
            maxCacheSizeKb = cacheSizeKb
        )
    }
}
