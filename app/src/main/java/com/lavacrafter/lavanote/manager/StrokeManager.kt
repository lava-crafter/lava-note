package com.lavacrafter.lavanote.manager

import android.graphics.Canvas
import android.view.MotionEvent
import androidx.ink.brush.Brush as InkBrush
import androidx.ink.brush.StockBrushes
import androidx.ink.strokes.InProgressStroke
import androidx.ink.strokes.Stroke as InkStroke
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.StrokeInput
import androidx.ink.brush.InputToolType
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer as StrokeRenderer
import androidx.ink.geometry.ImmutableAffineTransform
import com.lavacrafter.lavanote.model.Brush
import com.lavacrafter.lavanote.model.ToolType
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI

class StrokeManager {
    private val nextId = AtomicInteger(1)
    private val activeStrokes = mutableMapOf<Int, InProgressStrokeData>()
    private val strokeRenderer = StrokeRenderer.create()

    /**
     * 将 LavaNote 的 Brush 模型转换为 Jetpack Ink SDK 的 Brush
     */
    private fun createInkBrush(brush: Brush): InkBrush {
        val family = when (brush.type) {
            ToolType.HIGHLIGHTER -> StockBrushes.marker(StockBrushes.MarkerVersion.LATEST)
            else -> StockBrushes.pressurePen(StockBrushes.PressurePenVersion.LATEST)
        }
        
        return InkBrush.createWithColorIntArgb(
            family = family,
            colorIntArgb = brush.color,
            size = brush.size,
            epsilon = 0.1f // 细节保留程度
        )
    }

    private fun validateAndAddInput(
        batch: MutableStrokeInputBatch,
        type: InputToolType,
        x: Float,
        y: Float,
        time: Long,
        pressure: Float,
        tilt: Float,
        orientation: Float
    ) {
        if (x.isNaN() || y.isNaN()) return
        
        // 确保压感、倾斜、方位角在合法范围内，避免 Native 层崩溃
        val safePressure = if (pressure.isNaN()) 0.5f else pressure.coerceIn(0f, 2f) 
        val safeTilt = if (tilt.isNaN()) 0f else tilt.coerceIn(0f, (PI / 2).toFloat())
        val safeOrientation = if (orientation.isNaN()) 0f else orientation.coerceIn(0f, (2 * PI).toFloat())
        
        batch.add(
            type = type,
            x = x,
            y = y,
            elapsedTimeMillis = time,
            pressure = safePressure,
            tiltRadians = safeTilt,
            orientationRadians = safeOrientation
        )
    }

    fun startStroke(x: Float, y: Float, eventTime: Long, brush: Brush, pressure: Float = 0.5f, tilt: Float = 0f, toolType: InputToolType = InputToolType.UNKNOWN): Int {
        val id = nextId.getAndIncrement()
        
        val inkBrush = createInkBrush(brush)
        val inProgressStroke = InProgressStroke()
        inProgressStroke.start(inkBrush)
        
        val inputBatch = MutableStrokeInputBatch()
        validateAndAddInput(
            batch = inputBatch,
            type = toolType,
            x = x,
            y = y,
            time = eventTime,
            pressure = pressure,
            tilt = tilt,
            orientation = 0f
        )
        
        inProgressStroke.enqueueInputs(inputBatch, MutableStrokeInputBatch())
        inProgressStroke.updateShape()

        activeStrokes[id] = InProgressStrokeData(
            id = id,
            brush = brush,
            inProgressStroke = inProgressStroke
        )
        return id
    }

    fun addToStroke(id: Int, event: MotionEvent) {
        val strokeData = activeStrokes[id] ?: return
        val inputBatch = MutableStrokeInputBatch()
        
        val toolType = when (event.getToolType(0)) {
            MotionEvent.TOOL_TYPE_STYLUS -> InputToolType.STYLUS
            MotionEvent.TOOL_TYPE_MOUSE -> InputToolType.MOUSE
            MotionEvent.TOOL_TYPE_FINGER -> InputToolType.TOUCH
            else -> InputToolType.UNKNOWN
        }

        val historySize = event.historySize
        for (i in 0 until historySize) {
            validateAndAddInput(
                batch = inputBatch,
                type = toolType,
                x = event.getHistoricalX(0, i),
                y = event.getHistoricalY(0, i),
                time = event.getHistoricalEventTime(i),
                pressure = event.getHistoricalPressure(0, i),
                tilt = event.getHistoricalAxisValue(MotionEvent.AXIS_TILT, 0, i),
                orientation = event.getHistoricalAxisValue(MotionEvent.AXIS_ORIENTATION, 0, i)
            )
        }
        
        validateAndAddInput(
            batch = inputBatch,
            type = toolType,
            x = event.x,
            y = event.y,
            time = event.eventTime,
            pressure = event.pressure,
            tilt = event.getAxisValue(MotionEvent.AXIS_TILT),
            orientation = event.getAxisValue(MotionEvent.AXIS_ORIENTATION)
        )
        
        strokeData.inProgressStroke.enqueueInputs(inputBatch, MutableStrokeInputBatch())
        strokeData.inProgressStroke.updateShape()
    }

    fun finishStroke(id: Int, event: MotionEvent): Stroke? {
        addToStroke(id, event)
        val inProgress = activeStrokes.remove(id) ?: return null
        
        inProgress.inProgressStroke.finishInput()
        
        return Stroke(
            id = inProgress.id,
            brush = inProgress.brush,
            inkStroke = inProgress.inProgressStroke.toImmutable()
        )
    }
    
    fun getInProgressStroke(id: Int): InProgressStrokeData? = activeStrokes[id]
    
    fun cancelStroke(id: Int) {
        activeStrokes.remove(id)
    }

    fun drawStroke(canvas: Canvas, stroke: Stroke) {
        strokeRenderer.draw(canvas, stroke.inkStroke, ImmutableAffineTransform(1f, 0f, 0f, 0f, 1f, 0f))
    }

    fun drawStroke(canvas: Canvas, stroke: InProgressStrokeData) {
        strokeRenderer.draw(canvas, stroke.inProgressStroke, ImmutableAffineTransform(1f, 0f, 0f, 0f, 1f, 0f))
    }
}

// ---- Data Models ----

data class InProgressStrokeData(
    val id: Int,
    val brush: Brush,
    val inProgressStroke: InProgressStroke
)

data class Stroke(
    val id: Int,
    val brush: Brush,
    val inkStroke: InkStroke
)
