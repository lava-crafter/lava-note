package com.lavacrafter.lavanote.manager

import android.graphics.Canvas
import android.opengl.GLES20
import android.view.MotionEvent
import androidx.ink.brush.Brush as InkBrush
import androidx.ink.brush.StockBrushes
import androidx.ink.strokes.InProgressStroke
import androidx.ink.strokes.Stroke as InkStroke
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.brush.InputToolType
import com.lavacrafter.lavanote.model.Brush
import com.lavacrafter.lavanote.model.ToolType
import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs

class StrokeManager {
    private val nextId = AtomicInteger(1)
    private val activeStrokes = mutableMapOf<Int, InProgressStrokeData>()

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
            epsilon = 0.5f
        )
    }

    private fun validateAndAddInput(
        batch: MutableStrokeInputBatch,
        strokeData: InProgressStrokeData,
        currentLastTimestamp: Long,
        type: InputToolType,
        x: Float,
        y: Float,
        time: Long,
        pressure: Float,
        tilt: Float,
        orientation: Float
    ): Long {
        if (x.isNaN() || y.isNaN()) return currentLastTimestamp

        // 1. Spatial Deduplication: Skip if too close to last point, regardless of time
        val last = strokeData.lastInput
        if (last != null) {
            val distSq = (x - last.x) * (x - last.x) + (y - last.y) * (y - last.y)
            if (distSq < 0.0001f) { // Approximately 0.01 pixel difference
                return currentLastTimestamp
            }
        }
        
        // 2. Strict Time Progression: Ensured by incrementing if necessary
        val adjustedTime = if (time <= currentLastTimestamp) {
            currentLastTimestamp + 1
        } else {
            time
        }
        
        // 3. Coordinate validation (Ink SDK requires finite coordinates)
        if (!x.isFinite() || !y.isFinite()) return currentLastTimestamp

        val safePressure = if (pressure.isNaN()) 0.5f else pressure.coerceIn(0.01f, 1f) 
        val safeTilt = if (tilt.isNaN()) 0f else tilt.coerceIn(0f, (PI / 2).toFloat())
        val safeOrientation = if (orientation.isNaN()) 0f else orientation.coerceIn(0f, (2 * PI).toFloat())
        
        try {
            batch.add(
                type = type,
                x = x,
                y = y,
                elapsedTimeMillis = adjustedTime,
                pressure = safePressure,
                tiltRadians = safeTilt,
                orientationRadians = safeOrientation
            )
            strokeData.lastInput = StrokeInputKey(x, y, adjustedTime)
            return adjustedTime
        } catch (e: Exception) {
            // Log or handle batch add failure gracefully if possible
            return currentLastTimestamp
        }
    }

    fun startStroke(x: Float, y: Float, eventTime: Long, brush: Brush, pressure: Float = 0.5f, tilt: Float = 0f, toolType: InputToolType = InputToolType.UNKNOWN): Int {
        val id = nextId.getAndIncrement()
        val inkBrush = createInkBrush(brush)
        val inProgressStroke = InProgressStroke()
        inProgressStroke.start(inkBrush)
        
        val inputBatch = MutableStrokeInputBatch()
        val strokeData = InProgressStrokeData(id, brush, inProgressStroke)

        val lastTime = validateAndAddInput(
            batch = inputBatch,
            strokeData = strokeData,
            currentLastTimestamp = -1L,
            type = toolType,
            x = x, y = y,
            time = eventTime,
            pressure = pressure, tilt = tilt, orientation = 0f
        )
        
        inProgressStroke.enqueueInputs(inputBatch, MutableStrokeInputBatch())
        inProgressStroke.updateShape()

        strokeData.lastTimestamp = lastTime
        activeStrokes[id] = strokeData
        return id
    }

    fun addToStroke(id: Int, event: MotionEvent, pointerIndex: Int = 0) {
        val strokeData = activeStrokes[id] ?: return
        val inputBatch = MutableStrokeInputBatch()
        
        val toolType = when (event.getToolType(pointerIndex)) {
            MotionEvent.TOOL_TYPE_STYLUS -> InputToolType.STYLUS
            MotionEvent.TOOL_TYPE_MOUSE -> InputToolType.MOUSE
            MotionEvent.TOOL_TYPE_FINGER -> InputToolType.TOUCH
            else -> InputToolType.UNKNOWN
        }

        var currentLastTime = strokeData.lastTimestamp
        for (i in 0 until event.historySize) {
            currentLastTime = validateAndAddInput(
                batch = inputBatch,
                strokeData = strokeData,
                currentLastTimestamp = currentLastTime,
                type = toolType,
                x = event.getHistoricalX(pointerIndex, i),
                y = event.getHistoricalY(pointerIndex, i),
                time = event.getHistoricalEventTime(i),
                pressure = event.getHistoricalPressure(pointerIndex, i),
                tilt = event.getHistoricalAxisValue(MotionEvent.AXIS_TILT, pointerIndex, i),
                orientation = event.getHistoricalAxisValue(MotionEvent.AXIS_ORIENTATION, pointerIndex, i)
            )
        }
        
        currentLastTime = validateAndAddInput(
            batch = inputBatch,
            strokeData = strokeData,
            currentLastTimestamp = currentLastTime,
            type = toolType,
            x = event.getX(pointerIndex), y = event.getY(pointerIndex),
            time = event.eventTime,
            pressure = event.getPressure(pointerIndex),
            tilt = event.getAxisValue(MotionEvent.AXIS_TILT, pointerIndex),
            orientation = event.getAxisValue(MotionEvent.AXIS_ORIENTATION, pointerIndex)
        )
        
        strokeData.lastTimestamp = currentLastTime
        if (!inputBatch.isEmpty()) {
            strokeData.inProgressStroke.enqueueInputs(inputBatch, MutableStrokeInputBatch())
            strokeData.inProgressStroke.updateShape()
        }
    }

    fun finishStroke(id: Int, event: MotionEvent, pointerIndex: Int = 0): Stroke? {
        addToStroke(id, event, pointerIndex)
        val inProgress = activeStrokes.remove(id) ?: return null
        inProgress.inProgressStroke.finishInput()
        
        val geomList = mutableListOf<MeshGeom>()
        for (c in 0 until inProgress.inProgressStroke.getBrushCoatCount()) {
            for (p in 0 until inProgress.inProgressStroke.getMeshPartitionCount(c)) {
                val vCount = inProgress.inProgressStroke.getVertexCount(c, p)
                if (vCount > 0) {
                    val rawV = inProgress.inProgressStroke.getRawVertexBuffer(c, p)
                    val rawI = inProgress.inProgressStroke.getRawTriangleIndexBuffer(c, p)
                    val tCount = rawI.capacity() / 3
                    
                    if (tCount > 0) {
                        val vBuf = ByteBuffer.allocateDirect(rawV.capacity() * 4).order(ByteOrder.nativeOrder())
                        val vFloatBuf = vBuf.asFloatBuffer()
                        val currentV = rawV as FloatBuffer
                        val oldPos = currentV.position()
                        currentV.position(0)
                        vFloatBuf.put(currentV)
                        currentV.position(oldPos)
                        (vBuf as Buffer).position(0)
                        
                        val iBuf = ByteBuffer.allocateDirect(rawI.capacity() * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
                        val currentI = rawI as ShortBuffer
                        val oldIPos = currentI.position()
                        currentI.position(0)
                        iBuf.put(currentI)
                        currentI.position(oldIPos)
                        iBuf.position(0)
                        
                        // Calculate stride dynamicly: total floats / number of vertices * 4 bytes
                        val stride = if (vCount > 0) (rawV.capacity() / vCount) * 4 else 12
                        geomList.add(MeshGeom(vBuf, iBuf, tCount, stride)) 
                    }
                }
            }
        }
        
        return Stroke(inProgress.id, inProgress.brush, inProgress.inProgressStroke.toImmutable(), geomList)
    }
    
    fun getInProgressStroke(id: Int): InProgressStrokeData? = activeStrokes[id]
    fun cancelStroke(id: Int) = activeStrokes.remove(id)

    fun drawStrokeGL(positionHandle: Int, colorHandle: Int, stroke: Stroke) {
        val color = stroke.brush.color
        val r = ((color shr 16) and 0xFF) / 255f
        val g = ((color shr 8) and 0xFF) / 255f
        val b = (color and 0xFF) / 255f
        val a = ((color shr 24) and 0xFF) / 255f

        // Pass 1: Mask - Draw to Stencil only
        GLES20.glEnable(GLES20.GL_STENCIL_TEST)
        GLES20.glStencilFunc(GLES20.GL_ALWAYS, 1, 0xFF)
        GLES20.glStencilOp(GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_REPLACE)
        GLES20.glStencilMask(0xFF)
        GLES20.glClear(GLES20.GL_STENCIL_BUFFER_BIT)

        GLES20.glColorMask(false, false, false, false)

        stroke.geomData?.forEach { geom ->
            GLES20.glEnableVertexAttribArray(positionHandle)
            (geom.vertices as Buffer).position(0)
            GLES20.glVertexAttribPointer(positionHandle, 2, GLES20.GL_FLOAT, false, geom.vertexStride, geom.vertices as Buffer)
            (geom.indices as Buffer).position(0)
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, geom.triangleCount * 3, GLES20.GL_UNSIGNED_SHORT, geom.indices as Buffer)
        }

        // Pass 2: Fill - Draw Color only where Stencil == 1
        GLES20.glColorMask(true, true, true, true)
        GLES20.glStencilFunc(GLES20.GL_EQUAL, 1, 0xFF)
        GLES20.glStencilOp(GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_ZERO) // Clear stencil as we draw to avoid global clear
        
        GLES20.glUniform4f(colorHandle, r, g, b, a)

        stroke.geomData?.forEach { geom ->
            GLES20.glEnableVertexAttribArray(positionHandle)
            (geom.vertices as Buffer).position(0)
            GLES20.glVertexAttribPointer(positionHandle, 2, GLES20.GL_FLOAT, false, geom.vertexStride, geom.vertices as Buffer)
            (geom.indices as Buffer).position(0)
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, geom.triangleCount * 3, GLES20.GL_UNSIGNED_SHORT, geom.indices as Buffer)
        }

        GLES20.glDisable(GLES20.GL_STENCIL_TEST)
    }

    fun drawInProgressStrokeGL(positionHandle: Int, colorHandle: Int, id: Int) {
        val data = activeStrokes[id] ?: return
        val inProgress = data.inProgressStroke
        val color = data.brush.color
        val r = ((color shr 16) and 0xFF) / 255f
        val g = ((color shr 8) and 0xFF) / 255f
        val b = (color and 0xFF) / 255f
        val a = ((color shr 24) and 0xFF) / 255f

        GLES20.glEnable(GLES20.GL_STENCIL_TEST)
        GLES20.glStencilFunc(GLES20.GL_ALWAYS, 1, 0xFF)
        GLES20.glStencilOp(GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_REPLACE)
        GLES20.glStencilMask(0xFF)
        GLES20.glClear(GLES20.GL_STENCIL_BUFFER_BIT)

        GLES20.glColorMask(false, false, false, false)

        for (c in 0 until inProgress.getBrushCoatCount()) {
            for (p in 0 until inProgress.getMeshPartitionCount(c)) {
                val vCount = inProgress.getVertexCount(c, p)
                if (vCount > 0) {
                    val rawV = inProgress.getRawVertexBuffer(c, p)
                    val rawI = inProgress.getRawTriangleIndexBuffer(c, p)
                    val tCount = rawI.capacity() / 3
                    if (tCount > 0) {
                        val stride = (rawV.capacity() / vCount) * 4
                        GLES20.glEnableVertexAttribArray(positionHandle)
                        (rawV as Buffer).position(0)
                        GLES20.glVertexAttribPointer(positionHandle, 2, GLES20.GL_FLOAT, false, stride, rawV as Buffer)
                        (rawI as Buffer).position(0)
                        GLES20.glDrawElements(GLES20.GL_TRIANGLES, tCount * 3, GLES20.GL_UNSIGNED_SHORT, rawI as Buffer)
                    }
                }
            }
        }

        GLES20.glColorMask(true, true, true, true)
        GLES20.glStencilFunc(GLES20.GL_EQUAL, 1, 0xFF)
        GLES20.glStencilOp(GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_ZERO)
        GLES20.glUniform4f(colorHandle, r, g, b, a)

        for (c in 0 until inProgress.getBrushCoatCount()) {
            for (p in 0 until inProgress.getMeshPartitionCount(c)) {
                val vCount = inProgress.getVertexCount(c, p)
                if (vCount > 0) {
                    val rawV = inProgress.getRawVertexBuffer(c, p)
                    val rawI = inProgress.getRawTriangleIndexBuffer(c, p)
                    val tCount = rawI.capacity() / 3
                    if (tCount > 0) {
                        val stride = (rawV.capacity() / vCount) * 4
                        GLES20.glEnableVertexAttribArray(positionHandle)
                        (rawV as Buffer).position(0)
                        GLES20.glVertexAttribPointer(positionHandle, 2, GLES20.GL_FLOAT, false, stride, rawV as Buffer)
                        (rawI as Buffer).position(0)
                        GLES20.glDrawElements(GLES20.GL_TRIANGLES, tCount * 3, GLES20.GL_UNSIGNED_SHORT, rawI as Buffer)
                    }
                }
            }
        }
        GLES20.glDisable(GLES20.GL_STENCIL_TEST)
    }

    companion object {
        const val STROKE_VERTEX_SHADER = """
            attribute vec4 aPosition;
            uniform mat4 uMatrix;
            void main() {
                gl_Position = uMatrix * aPosition;
            }
        """

        const val STROKE_FRAGMENT_SHADER = """
            precision mediump float;
            uniform vec4 uColor;
            void main() {
                gl_FragColor = uColor;
            }
        """
    }
}

data class InProgressStrokeData(
    val id: Int,
    val brush: Brush,
    val inProgressStroke: InProgressStroke,
    var lastTimestamp: Long = -1L,
    var lastInput: StrokeInputKey? = null
)

data class Stroke(
    val id: Int,
    val brush: Brush,
    val inkStroke: InkStroke,
    val geomData: List<MeshGeom>? = null
)

data class MeshGeom(
    val vertices: ByteBuffer,
    val indices: ShortBuffer,
    val triangleCount: Int,
    val vertexStride: Int
)

data class StrokeInputKey(
    val x: Float,
    val y: Float,
    val elapsedTimeMillis: Long
) {
    fun isSameInput(other: StrokeInputKey): Boolean {
        return elapsedTimeMillis == other.elapsedTimeMillis &&
            abs(x - other.x) < 0.01f &&
            abs(y - other.y) < 0.01f
    }
}
