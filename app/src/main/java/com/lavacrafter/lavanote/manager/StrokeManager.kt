package com.lavacrafter.lavanote.manager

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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI

class StrokeManager {
    private val nextId = AtomicInteger(1)
    private val activeStrokes = ConcurrentHashMap<Int, InProgressStrokeData>()

    private fun createInkBrush(brush: Brush): InkBrush {
        val family = when (brush.type) {
            ToolType.HIGHLIGHTER -> StockBrushes.marker(StockBrushes.MarkerVersion.LATEST)
            else -> StockBrushes.pressurePen(StockBrushes.PressurePenVersion.LATEST)
        }
        
        android.util.Log.d("StrokeManager", "Creating brush: type=${brush.type}, color=${brush.color.toString(16)}, size=${brush.size}, epsilon=${brush.epsilon}")
        
        return InkBrush.createWithColorIntArgb(
            family = family,
            colorIntArgb = brush.color,
            size = brush.size,
            epsilon = brush.epsilon
        ).also {
            android.util.Log.d("StrokeManager", "Created InkBrush successfully")
        }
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

        // 简单的去重逻辑
        val last = strokeData.lastInput
        if (last != null) {
            val distSq = (x - last.x) * (x - last.x) + (y - last.y) * (y - last.y)
            if (distSq < 0.0001f) { 
                return currentLastTimestamp
            }
        }
        
        // 确保时间递增
        val adjustedTime = if (time <= currentLastTimestamp) {
            currentLastTimestamp + 1
        } else {
            time
        }
        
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
        
        synchronized(inProgressStroke) {
            inProgressStroke.enqueueInputs(inputBatch, MutableStrokeInputBatch())
            inProgressStroke.updateShape()
        }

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
            android.util.Log.d("StrokeManager", "Adding ${inputBatch.size} input points to stroke $id")
            synchronized(strokeData.inProgressStroke) {
                strokeData.inProgressStroke.enqueueInputs(inputBatch, MutableStrokeInputBatch())
                strokeData.inProgressStroke.updateShape()
                
                // Debug: Check geometry generation after updateShape
                val coatCount = strokeData.inProgressStroke.getBrushCoatCount()
                android.util.Log.d("StrokeManager", "After updateShape: coatCount=$coatCount")
                
                for (c in 0 until coatCount) {
                    val partitionCount = strokeData.inProgressStroke.getMeshPartitionCount(c)
                    android.util.Log.d("StrokeManager", "Coat $c: partitions=$partitionCount")
                    for (p in 0 until partitionCount) {
                        val vCount = strokeData.inProgressStroke.getVertexCount(c, p)
                        android.util.Log.d("StrokeManager", "Partition $p: vertices=$vCount")
                    }
                }
            }
        }
    }

    // --- FIX: 修复了崩溃的核心方法 ---
    fun finishStroke(id: Int, event: MotionEvent, pointerIndex: Int = 0): Stroke? {
        addToStroke(id, event, pointerIndex)
        
        val inProgress = activeStrokes.remove(id) ?: return null
        
        synchronized(inProgress.inProgressStroke) {
            inProgress.isFinished = true
            inProgress.inProgressStroke.finishInput()
            inProgress.inProgressStroke.updateShape() 
        
            val geomList = mutableListOf<MeshGeom>()
            val brushCoatCount = inProgress.inProgressStroke.getBrushCoatCount()

            for (c in 0 until brushCoatCount) {
                val partitionCount = inProgress.inProgressStroke.getMeshPartitionCount(c)
                for (p in 0 until partitionCount) {
                    val vCount = inProgress.inProgressStroke.getVertexCount(c, p)
                    if (vCount > 0) {
                        // 1. 获取 SDK 原始 Buffer (DirectByteBuffer)
                        val rawV_byte = inProgress.inProgressStroke.getRawVertexBuffer(c, p).duplicate()
                        val rawI = inProgress.inProgressStroke.getRawTriangleIndexBuffer(c, p).duplicate()
                        rawV_byte.position(0)
                        rawI.position(0)
                    
                        // 2. 这里的 remaining() 是字节数
                        val vertexBytes = rawV_byte.remaining()
                        val rawIndexCount = rawI.remaining()

                        if (vertexBytes > 0 && rawIndexCount > 0 && vertexBytes % 4 == 0) {
                            // 3. 安全地计算 stride (Bytes per vertex)
                            // 假设是 Float (4 bytes)，stride = 总字节 / 顶点数
                            val stride = vertexBytes / vCount
                            if (stride < 8) {
                                continue
                            }
                            
                            // 4. 分配新的 DirectBuffer 并拷贝数据 (防止 SDK 内部 Buffer 被回收或复用)
                            val vBuf = ByteBuffer.allocateDirect(vertexBytes).order(ByteOrder.nativeOrder())
                            rawV_byte.position(0)
                            vBuf.put(rawV_byte)
                            vBuf.position(0) // Rewind for reading

                            rawI.position(0)
                            if (rawIndexCount <= 0) {
                                continue
                            }

                            val rawIndexArray = ShortArray(rawIndexCount)
                            rawI.get(rawIndexArray)

                            var minIndex = Int.MAX_VALUE
                            var maxIndex = Int.MIN_VALUE
                            var negCount = 0
                            var k = 0
                            while (k < rawIndexCount) {
                                val idx = rawIndexArray[k].toInt()
                                if (idx < 0) {
                                    negCount++
                                }
                                val unsignedIdx = idx and 0xFFFF
                                if (unsignedIdx < minIndex) minIndex = unsignedIdx
                                if (unsignedIdx > maxIndex) maxIndex = unsignedIdx
                                k++
                            }

                            android.util.Log.w(
                                "StrokeManager",
                                "FinishStroke partition c=$c p=$p vCount=$vCount vertexBytes=$vertexBytes stride=$stride rawIndexCount=$rawIndexCount minIndex=$minIndex maxIndex=$maxIndex negCount=$negCount indexDirect=${rawI.isDirect}"
                            )

                            val looksByteSwapped = maxIndex >= vCount && maxIndex % 256 == 0 && (maxIndex / 256) <= (vCount - 1)
                            val fixedIndices = ShortArray(rawIndexCount)
                            var fixedMax = Int.MIN_VALUE
                            var fixedMin = Int.MAX_VALUE
                            var i = 0
                            while (i < rawIndexCount) {
                                val u = rawIndexArray[i].toInt() and 0xFFFF
                                val fixed = if (looksByteSwapped) {
                                    ((u and 0x00FF) shl 8) or ((u and 0xFF00) ushr 8)
                                } else {
                                    u
                                }
                                if (fixed < fixedMin) fixedMin = fixed
                                if (fixed > fixedMax) fixedMax = fixed
                                fixedIndices[i] = fixed.toShort()
                                i++
                            }

                            if (looksByteSwapped) {
                                android.util.Log.w("StrokeManager", "FinishStroke: detected byte-swapped indices; fixed range=[$fixedMin,$fixedMax] vCount=$vCount")
                            }

                            if (fixedMax >= vCount || fixedMin < 0) {
                                android.util.Log.e("StrokeManager", "FinishStroke: invalid indices after fix; range=[$fixedMin,$fixedMax] vCount=$vCount, skip geom")
                                continue
                            }

                            val iBuf = ByteBuffer.allocateDirect(rawIndexCount * 2)
                                .order(ByteOrder.nativeOrder())
                                .asShortBuffer()
                            iBuf.put(fixedIndices)
                            iBuf.position(0)

                            val tCount = rawIndexCount / 3
                            if (tCount <= 0) {
                                continue
                            }

                            geomList.add(MeshGeom(vBuf.asFloatBuffer(), iBuf, tCount, stride))
                        }
                    }
                }
            }
            return Stroke(inProgress.id, inProgress.brush, inProgress.inProgressStroke.toImmutable(), geomList)
        }
    }
    
    fun getInProgressStroke(id: Int): InProgressStrokeData? = activeStrokes[id]

    fun cancelStroke(id: Int) {
        val data = activeStrokes.remove(id) ?: return
        synchronized(data.inProgressStroke) {
            data.isFinished = true
        }
    }

    // --- OpenGL 绘制逻辑 ---

    fun drawStrokeGL(positionHandle: Int, colorHandle: Int, stroke: Stroke) {
        val color = stroke.brush.color
        setGlColor(color, colorHandle)
        
        // Debug: Log stroke drawing attempt
        android.util.Log.d("StrokeManager", "Drawing stroke with ${stroke.geomData?.size ?: 0} geometry parts")

        // TEMP: Disable stencil to avoid filled triangle artifacts
        GLES20.glDisable(GLES20.GL_STENCIL_TEST)
        GLES20.glColorMask(true, true, true, true)
        stroke.geomData?.forEach { 
            android.util.Log.d("StrokeManager", "Drawing geom: vertices=${it.vertices.remaining()}, indices=${it.indices.remaining()}, triangles=${it.triangleCount}")
            drawGeom(it, positionHandle) 
        }
    }

    fun drawInProgressStrokeGL(positionHandle: Int, colorHandle: Int, id: Int) {
        val data = activeStrokes[id] ?: return
        val inProgress = data.inProgressStroke
        
        // Debug: Log in-progress stroke drawing attempt
        android.util.Log.d("StrokeManager", "Drawing in-progress stroke ID=$id")
        
        synchronized(inProgress) {
            if (data.isFinished) return
            
            // Debug: Check if there are any brush coats
            val coatCount = inProgress.getBrushCoatCount()
            android.util.Log.d("StrokeManager", "In-progress stroke coatCount=$coatCount")
            
            setGlColor(data.brush.color, colorHandle)
            
            // FIX: Temporary - disable stencil for debugging
            android.util.Log.d("StrokeManager", "Drawing stroke without stencil buffering")
            GLES20.glColorMask(true, true, true, true)
            drawInProgressGeom(inProgress, positionHandle)
            
            // TODO: Re-enable stencil once basic rendering works
            // configureStencil(true)
            // GLES20.glColorMask(false, false, false, false)
            // drawInProgressGeom(inProgress, positionHandle)
            // GLES20.glColorMask(true, true, true, true)
            // configureStencil(false)
            // drawInProgressGeom(inProgress, positionHandle)
            // GLES20.glDisable(GLES20.GL_STENCIL_TEST)
        }
    }

    private fun setGlColor(color: Int, colorHandle: Int) {
        val r = ((color shr 16) and 0xFF) / 255f
        val g = ((color shr 8) and 0xFF) / 255f
        val b = (color and 0xFF) / 255f
        val a = ((color ushr 24) and 0xFF) / 255f // Fix: Use unsigned right shift for alpha
        
        // Fix: Ensure minimum alpha for visibility
        val finalAlpha = if (a < 0.1f) 1.0f else a
        
        // Debug: Log color values
        android.util.Log.d("StrokeManager", "Color ARGB: ${Integer.toHexString(color)} -> R:$r G:$g B:$b A:$finalAlpha")
        
        GLES20.glUniform4f(colorHandle, r, g, b, finalAlpha)
    }

    private fun configureStencil(isWritingToStencil: Boolean) {
        GLES20.glEnable(GLES20.GL_STENCIL_TEST)
        if (isWritingToStencil) {
            GLES20.glStencilFunc(GLES20.GL_ALWAYS, 1, 0xFF)
            GLES20.glStencilOp(GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_REPLACE)
            GLES20.glStencilMask(0xFF)
            GLES20.glClear(GLES20.GL_STENCIL_BUFFER_BIT)
        } else {
            GLES20.glStencilFunc(GLES20.GL_EQUAL, 1, 0xFF)
            GLES20.glStencilOp(GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_KEEP) // Keep logic simple
            GLES20.glStencilMask(0x00) // Don't write to stencil in color pass
        }
    }

    private fun drawGeom(geom: MeshGeom, positionHandle: Int) {
        if (geom.triangleCount > 0) {
            // Fix byte order issue for vertex data
            if (geom.vertices is ByteBuffer) {
                (geom.vertices as ByteBuffer).order(java.nio.ByteOrder.nativeOrder())
            }
            
            geom.vertices.position(0)
            GLES20.glEnableVertexAttribArray(positionHandle)
            GLES20.glVertexAttribPointer(positionHandle, 2, GLES20.GL_FLOAT, false, geom.vertexStride, geom.vertices)
            geom.indices.position(0)
            val indexCount = geom.indices.remaining()
            val drawCount = kotlin.math.min(geom.triangleCount * 3, indexCount)
            if (drawCount >= 3) {
                android.util.Log.d("StrokeManager", "glDrawElements: drawCount=$drawCount, stride=${geom.vertexStride}")
                GLES20.glDrawElements(GLES20.GL_TRIANGLES, drawCount, GLES20.GL_UNSIGNED_SHORT, geom.indices)
            }
        }
    }

    private fun drawInProgressGeom(inProgress: InProgressStroke, positionHandle: Int) {
        val coatCount = inProgress.getBrushCoatCount()
        android.util.Log.d("StrokeManager", "drawInProgressGeom: coatCount=$coatCount")
        
        for (c in 0 until coatCount) {
            val partitionCount = inProgress.getMeshPartitionCount(c)
            android.util.Log.d("StrokeManager", "Coat $c: partitionCount=$partitionCount")
            
            for (p in 0 until partitionCount) {
                val vCount = inProgress.getVertexCount(c, p)
                android.util.Log.d("StrokeManager", "Partition $p: vCount=$vCount")
                
                if (vCount > 0) {
                    val rawV_byte = inProgress.getRawVertexBuffer(c, p).duplicate()
                    val rawI = inProgress.getRawTriangleIndexBuffer(c, p).duplicate()
                    rawV_byte.position(0)
                    rawI.position(0)
                    
                    val vertexBytes = rawV_byte.remaining()
                    val indexCount = rawI.remaining()
                    
                    android.util.Log.d("StrokeManager", "Buffer sizes: vertexBytes=$vertexBytes, indexCount=$indexCount")
                    
                    if (vertexBytes <= 0 || vertexBytes % 4 != 0) continue
                    val stride = vertexBytes / vCount
                    if (stride < 8) continue
                    val tCount = indexCount / 2 / 3

                    if (tCount > 0) {
                        rawV_byte.position(0)
                        val orderedVertexBuffer = ByteBuffer.allocateDirect(rawV_byte.remaining())
                            .order(ByteOrder.nativeOrder())
                        orderedVertexBuffer.put(rawV_byte)
                        orderedVertexBuffer.flip()
                        val vertexFloatBuffer = orderedVertexBuffer.asFloatBuffer()
                        vertexFloatBuffer.position(0)

                        android.util.Log.d("StrokeManager", "Vertex 0 after reordering: (${vertexFloatBuffer.get(0)}, ${vertexFloatBuffer.get(1)})")
                        // Debug: compute bounds to verify vertices are within screen space
                        var minX = Float.POSITIVE_INFINITY
                        var minY = Float.POSITIVE_INFINITY
                        var maxX = Float.NEGATIVE_INFINITY
                        var maxY = Float.NEGATIVE_INFINITY
                        val strideFloats = stride / 4
                        val totalVertices = vCount
                        var idx = 0
                        while (idx < totalVertices) {
                            val base = idx * strideFloats
                            val x = vertexFloatBuffer.get(base)
                            val y = vertexFloatBuffer.get(base + 1)
                            if (x < minX) minX = x
                            if (y < minY) minY = y
                            if (x > maxX) maxX = x
                            if (y > maxY) maxY = y
                            idx++
                        }
                        android.util.Log.d("StrokeManager", "Vertex bounds: min=($minX, $minY), max=($maxX, $maxY), vCount=$vCount, stride=$stride")
                        vertexFloatBuffer.position(0)

                        GLES20.glEnableVertexAttribArray(positionHandle)
                        android.util.Log.d("StrokeManager", "Using reordered vertex buffer for positions")
                        GLES20.glVertexAttribPointer(positionHandle, 2, GLES20.GL_FLOAT, false, stride, vertexFloatBuffer)
                        
                        rawI.position(0)
                        android.util.Log.d("StrokeManager", "glDrawElements: tCount=$tCount, indexCount=${tCount * 3}")
                        GLES20.glDrawElements(GLES20.GL_TRIANGLES, tCount * 3, GLES20.GL_UNSIGNED_SHORT, rawI)
                    }
                }
            }
        }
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
                // FIX: 确保颜色直接输出
                gl_FragColor = uColor;
            }
        """
    }
}

// Data classes
data class InProgressStrokeData(
    val id: Int,
    val brush: Brush,
    val inProgressStroke: InProgressStroke,
    var lastTimestamp: Long = -1L,
    var lastInput: StrokeInputKey? = null,
    @Volatile var isFinished: Boolean = false
)

data class Stroke(
    val id: Int,
    val brush: Brush,
    val inkStroke: InkStroke,
    val geomData: List<MeshGeom>? = null
)

data class MeshGeom(
    val vertices: FloatBuffer,
    val indices: ShortBuffer,
    val triangleCount: Int,
    val vertexStride: Int
)

data class StrokeInputKey(
    val x: Float,
    val y: Float,
    val elapsedTimeMillis: Long
)