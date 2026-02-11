package com.lavacrafter.lavanote.manager

import android.opengl.GLES20
import android.graphics.RectF
import android.view.MotionEvent
import androidx.ink.brush.Brush as InkBrush
import androidx.ink.brush.StockBrushes
import androidx.ink.strokes.InProgressStroke
import androidx.ink.strokes.Stroke as InkStroke
import androidx.ink.strokes.StrokeInput
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.brush.InputToolType
import androidx.ink.geometry.MutableVec
import androidx.ink.geometry.PartitionedMesh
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
    private val positionOffsetCache = ConcurrentHashMap<OffsetKey, Int>()

    private data class OffsetKey(
        val coat: Int,
        val partition: Int,
        val stride: Int
    )

    private fun createInkBrush(brush: Brush): InkBrush {
        val family = when (brush.type) {
            ToolType.HIGHLIGHTER -> StockBrushes.marker(StockBrushes.MarkerVersion.LATEST)
            else -> StockBrushes.pressurePen(StockBrushes.PressurePenVersion.LATEST)
        }
        
        android.util.Log.d("StrokeManager", "Creating brush: type=${brush.type}, color=${brush.color.toString(16)}, size=${brush.size}, epsilon=${brush.epsilon}")
        
        // 推荐 epsilon 值为 0.1f (0.1 像素误差)，这对于视觉平滑度已经足够，且性能开销极低。
        // 之前 0.002f 或 0.0001f 会导致生成数百万个微小三角形，严重阻塞渲染线程和 GC，
        // 进而导致 UI 线程卡顿，无法及时处理触摸事件，最终表现为丢点和由长直线组成的“折线”。
        return InkBrush.createWithColorIntArgb(
            family = family,
            colorIntArgb = brush.color,
            size = brush.size,
            epsilon = 0.1f
        ).also {
            android.util.Log.d("StrokeManager", "Created InkBrush with epsilon=0.1f")
        }
    }

    fun buildInkBrush(brush: Brush): InkBrush = createInkBrush(brush)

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
            if (distSq < 0.000001f) {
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
            if (strokeData.positionOffsets.isEmpty() && inProgressStroke.getBrushCoatCount() > 0) {
                fillPositionOffsetsFromImmutable(inProgressStroke, strokeData.positionOffsets)
                if (!strokeData.offsetLogPrinted && strokeData.positionOffsets.isNotEmpty()) {
                    val sample = strokeData.positionOffsets.entries.first()
                    android.util.Log.d(
                        "StrokeManager",
                        "Position offsets init: count=${strokeData.positionOffsets.size} sample=${sample.key} offset=${sample.value}"
                    )
                    strokeData.offsetLogPrinted = true
                }
            }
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
            // android.util.Log.d("StrokeManager", "Adding ${inputBatch.size} input points to stroke $id")
            synchronized(strokeData.inProgressStroke) {
                strokeData.inProgressStroke.enqueueInputs(inputBatch, MutableStrokeInputBatch())
                strokeData.inProgressStroke.updateShape()
                if (strokeData.positionOffsets.isEmpty() && strokeData.inProgressStroke.getBrushCoatCount() > 0) {
                    fillPositionOffsetsFromImmutable(strokeData.inProgressStroke, strokeData.positionOffsets)
                    if (!strokeData.offsetLogPrinted && strokeData.positionOffsets.isNotEmpty()) {
                        val sample = strokeData.positionOffsets.entries.first()
                        android.util.Log.d(
                            "StrokeManager",
                            "Position offsets init: count=${strokeData.positionOffsets.size} sample=${sample.key} offset=${sample.value}"
                        )
                        strokeData.offsetLogPrinted = true
                    }
                }
            }
        }
    }

    // --- FIX: 修复了崩溃的核心方法 ---
    fun computeBounds(inkStroke: InkStroke): android.graphics.RectF {
        val inputs = inkStroke.inputs
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        
        val input = StrokeInput()
        for (i in 0 until inputs.size) {
            inputs.populate(i, input)
            val x = input.x
            val y = input.y
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
        }
        
        val padding = inkStroke.brush.size * 1.5f
        return android.graphics.RectF(minX - padding, minY - padding, maxX + padding, maxY + padding)
    }

    fun finishStroke(id: Int, event: MotionEvent, pointerIndex: Int = 0): Stroke? {
        addToStroke(id, event, pointerIndex)
        
        val inProgress = activeStrokes.remove(id) ?: return null
        
        synchronized(inProgress.inProgressStroke) {
            inProgress.isFinished = true
            inProgress.inProgressStroke.finishInput()
            inProgress.inProgressStroke.updateShape() 
            val immutableStroke = inProgress.inProgressStroke.toImmutable()
            val shape = immutableStroke.shape
        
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

                            val swappedIndices = ShortArray(rawIndexCount)
                            var swappedMin = Int.MAX_VALUE
                            var swappedMax = Int.MIN_VALUE
                            var i = 0
                            while (i < rawIndexCount) {
                                val u = rawIndexArray[i].toInt() and 0xFFFF
                                val swapped = ((u and 0x00FF) shl 8) or ((u and 0xFF00) ushr 8)
                                if (swapped < swappedMin) swappedMin = swapped
                                if (swapped > swappedMax) swappedMax = swapped
                                swappedIndices[i] = swapped.toShort()
                                i++
                            }

                            val rawValid = maxIndex < vCount && minIndex >= 0
                            val swappedValid = swappedMax < vCount && swappedMin >= 0
                            val useSwapped = !rawValid && swappedValid

                            if (useSwapped) {
                                android.util.Log.w("StrokeManager", "FinishStroke: using byte-swapped indices; range=[$swappedMin,$swappedMax] vCount=$vCount")
                            } else if (!rawValid && !swappedValid) {
                                android.util.Log.e("StrokeManager", "FinishStroke: invalid indices; raw=[$minIndex,$maxIndex], swapped=[$swappedMin,$swappedMax], vCount=$vCount, skip geom")
                                continue
                            }

                            val iBuf = ByteBuffer.allocateDirect(rawIndexCount * 2)
                                .order(ByteOrder.nativeOrder())
                                .asShortBuffer()
                            if (useSwapped) {
                                iBuf.put(swappedIndices)
                            } else {
                                iBuf.put(rawIndexArray)
                            }
                            iBuf.position(0)

                            val tCount = rawIndexCount / 3
                            if (tCount <= 0) {
                                continue
                            }

                            val positionOffsetFloats = findPositionOffsetFloats(shape, c, p, rawV_byte, stride)
                            if (positionOffsetFloats > 0) {
                                positionOffsetCache[OffsetKey(c, p, stride)] = positionOffsetFloats
                            }
                            geomList.add(MeshGeom(vBuf.asFloatBuffer(), iBuf, tCount, stride, positionOffsetFloats))
                        }
                    }
                }
            }
            return Stroke(inProgress.id, inProgress.brush, immutableStroke, geomList, computeBounds(immutableStroke))
        }
    }
    
    fun getInProgressStroke(id: Int): InProgressStrokeData? = activeStrokes[id]

    fun cancelStroke(id: Int) {
        val data = activeStrokes.remove(id) ?: return
        synchronized(data.inProgressStroke) {
            data.isFinished = true
        }
    }

    fun buildStrokeFromInkStroke(brush: Brush, inkStroke: InkStroke): Stroke {
        val id = nextId.getAndIncrement()
        val geomList = buildGeomDataFromInkStroke(inkStroke)
        return Stroke(id, brush, inkStroke, geomList, computeBounds(inkStroke))
    }

    fun buildLightStrokeFromInkStroke(brush: Brush, inkStroke: InkStroke): Stroke {
        val id = nextId.getAndIncrement()
        return Stroke(id, brush, inkStroke, null, computeBounds(inkStroke))
    }

    fun buildGeomDataFromInkStroke(inkStroke: InkStroke): List<MeshGeom> {
        val shape = inkStroke.shape
        val geomList = mutableListOf<MeshGeom>()

        for (c in 0 until 16) {
            val meshes = try {
                shape.renderGroupMeshes(c)
            } catch (e: Exception) {
                break
            }
            for (p in meshes.indices) {
                val mesh = meshes[p]
                val vCount = mesh.vertexCount
                if (vCount <= 0) continue

                val rawV = mesh.rawVertexData.duplicate()
                val rawI = mesh.rawTriangleIndexData.duplicate()
                rawV.position(0)
                rawI.position(0)

                val vertexBytes = rawV.remaining()
                val indexCount = rawI.remaining()
                if (vertexBytes <= 0 || indexCount <= 0 || vertexBytes % 4 != 0) continue

                val stride = mesh.vertexStride
                if (stride < 8) continue

                val tCount = mesh.triangleCount
                if (tCount <= 0) continue

                val vBuf = rawV.order(ByteOrder.nativeOrder()).asFloatBuffer()
                vBuf.position(0)

                rawI.position(0)
                val iBuf = rawI.duplicate()
                iBuf.position(0)

                val positionOffsetFloats = findPositionOffsetFloats(mesh, stride)
                if (positionOffsetFloats > 0) {
                    positionOffsetCache[OffsetKey(c, p, stride)] = positionOffsetFloats
                }
                geomList.add(MeshGeom(vBuf, iBuf, tCount, stride, positionOffsetFloats))
            }
        }

        return geomList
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
        
        synchronized(inProgress) {
            if (data.isFinished) return
            setGlColor(data.brush.color, colorHandle)

            // Low-latency path: draw directly without heavy immutable conversion.
            GLES20.glColorMask(true, true, true, true)
            drawInProgressGeom(inProgress, positionHandle, data.positionOffsets)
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
            
            geom.vertices.position(geom.positionOffsetFloats)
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

    private fun drawInProgressGeom(
        inProgress: InProgressStroke,
        positionHandle: Int,
        positionOffsets: Map<Pair<Int, Int>, Int>
    ) {
        val coatCount = inProgress.getBrushCoatCount()
        
        for (c in 0 until coatCount) {
            val partitionCount = inProgress.getMeshPartitionCount(c)
            
            for (p in 0 until partitionCount) {
                val vCount = inProgress.getVertexCount(c, p)
                
                if (vCount > 0) {
                    val rawV_byte = inProgress.getRawVertexBuffer(c, p).duplicate()
                    val rawI = inProgress.getRawTriangleIndexBuffer(c, p).duplicate()
                    rawV_byte.position(0)
                    rawI.position(0)
                    
                    val vertexBytes = rawV_byte.remaining()
                    val indexCount = rawI.remaining()
                    
                    if (vertexBytes <= 0 || vertexBytes % 4 != 0) continue
                    val stride = vertexBytes / vCount
                    if (stride < 8) continue
                    val tCount = indexCount / 3

                    if (tCount > 0) {
                        // 1. 设置顶点数据
                        rawV_byte.position(0)
                        val orderedVertexBuffer = rawV_byte.order(ByteOrder.nativeOrder())
                        val vertexFloatBuffer = orderedVertexBuffer.asFloatBuffer()

                        val offsetFloats = positionOffsets[Pair(c, p)]
                            ?: positionOffsetCache[OffsetKey(c, p, stride)]
                            ?: 0
                        vertexFloatBuffer.position(offsetFloats)

                        GLES20.glEnableVertexAttribArray(positionHandle)
                        GLES20.glVertexAttribPointer(positionHandle, 2, GLES20.GL_FLOAT, false, stride, vertexFloatBuffer)
                        
                        // 2. 核心修复：处理索引缓冲区的字节序问题 (解决“一端固定”和“拉扯”感)
                        rawI.position(0)
                        val firstIdx = rawI.get(0).toInt() and 0xFFFF
                        // 如果第一个索引值巨大（例如 > vCount），说明字节序反了 (Little vs Big Endian)
                        if (firstIdx >= vCount && vCount > 0) {
                            val swappedI = ByteBuffer.allocateDirect(indexCount * 2)
                                .order(ByteOrder.nativeOrder())
                                .asShortBuffer()
                            rawI.position(0)
                            for (i in 0 until indexCount) {
                                val u = rawI.get().toInt() and 0xFFFF
                                val swapped = ((u and 0x00FF) shl 8) or ((u and 0xFF00) ushr 8)
                                swappedI.put(swapped.toShort())
                            }
                            swappedI.position(0)
                            GLES20.glDrawElements(GLES20.GL_TRIANGLES, tCount * 3, GLES20.GL_UNSIGNED_SHORT, swappedI)
                        } else {
                            rawI.position(0)
                            // FIX: 大幅度增加渲染的索引数量，防止丢失三角形
                            GLES20.glDrawElements(GLES20.GL_TRIANGLES, tCount * 3, GLES20.GL_UNSIGNED_SHORT, rawI)
                        }
                    }
                }
            }
        }
    }

    private fun fillPositionOffsetsFromImmutable(
        inProgress: InProgressStroke,
        outOffsets: MutableMap<Pair<Int, Int>, Int>
    ) {
        try {
            val immutable = inProgress.toImmutableWithUnusedAttributesPruned()
            val shape = immutable.shape
            // Some versions of the geometry API don't expose a renderGroupCount property.
            // Iterate up to a reasonable upper bound and stop when no meshes are returned.
            for (c in 0 until 16) {
                val meshes = try {
                    shape.renderGroupMeshes(c)
                } catch (e: Exception) {
                    break
                }
                for (p in meshes.indices) {
                    val vCount = inProgress.getVertexCount(c, p)
                    if (vCount <= 0) continue

                    val rawV = inProgress.getRawVertexBuffer(c, p).duplicate()
                    rawV.position(0)
                    val vertexBytes = rawV.remaining()
                    if (vertexBytes <= 0 || vertexBytes % 4 != 0) continue
                    val stride = vertexBytes / vCount
                    if (stride < 8) continue

                    val offsetFloats = findPositionOffsetFloats(shape, c, p, rawV, stride)
                    if (offsetFloats >= 0) {
                        outOffsets[Pair(c, p)] = offsetFloats
                        positionOffsetCache[OffsetKey(c, p, stride)] = offsetFloats
                    }
                }
            }
        } catch (e: Exception) {
            // ignore, fallback to default offset 0
        }
    }

    private fun findPositionOffsetFloats(
        shape: PartitionedMesh,
        coatIndex: Int,
        partitionIndex: Int,
        rawVertexData: ByteBuffer,
        strideBytes: Int
    ): Int {
        return try {
            val meshes = shape.renderGroupMeshes(coatIndex)
            if (partitionIndex < 0 || partitionIndex >= meshes.size) return 0
            val mesh = meshes[partitionIndex]
            val position = MutableVec()
            val vertexCount = mesh.vertexCount
            if (vertexCount <= 0) return 0

            val indices = mutableListOf(0)
            val mid = vertexCount / 2
            if (mid != 0) indices.add(mid)
            val last = vertexCount - 1
            if (last != 0 && last != mid) indices.add(last)

            val floatBuffer = rawVertexData.duplicate().order(ByteOrder.nativeOrder()).asFloatBuffer()
            val floatsPerVertex = strideBytes / 4
            if (floatsPerVertex < 2) return 0

            val eps = 1e-2f
            for (offset in 0 until (floatsPerVertex - 1)) {
                var allMatch = true
                for (idx in indices) {
                    mesh.fillPosition(idx, position)
                    val base = idx * floatsPerVertex + offset
                    val x = floatBuffer.get(base)
                    val y = floatBuffer.get(base + 1)
                    if (kotlin.math.abs(x - position.x) > eps || kotlin.math.abs(y - position.y) > eps) {
                        allMatch = false
                        break
                    }
                }
                if (allMatch) {
                    return offset
                }
            }
            0
        } catch (e: Exception) {
            0
        }
    }

    private fun findPositionOffsetFloats(mesh: androidx.ink.geometry.Mesh, strideBytes: Int): Int {
        val position = MutableVec()
        mesh.fillPosition(0, position)
        return findPositionOffsetFloats(mesh.rawVertexData, strideBytes, position.x, position.y)
    }

    private fun findPositionOffsetFloats(
        rawVertexData: ByteBuffer,
        strideBytes: Int,
        expectedX: Float,
        expectedY: Float
    ): Int {
        val floatsPerVertex = strideBytes / 4
        if (floatsPerVertex < 2) return 0

        val floatBuffer = rawVertexData.duplicate().order(ByteOrder.nativeOrder()).asFloatBuffer()
        val eps = 1e-3f
        val baseIndex = 0
        for (offset in 0 until (floatsPerVertex - 1)) {
            val x = floatBuffer.get(baseIndex + offset)
            val y = floatBuffer.get(baseIndex + offset + 1)
            if (kotlin.math.abs(x - expectedX) < eps && kotlin.math.abs(y - expectedY) < eps) {
                return offset
            }
        }
        return 0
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
    @Volatile var isFinished: Boolean = false,
    val positionOffsets: MutableMap<Pair<Int, Int>, Int> = ConcurrentHashMap(),
    var offsetLogPrinted: Boolean = false
)

data class Stroke(
    val id: Int,
    val brush: Brush,
    val inkStroke: InkStroke,
    val geomData: List<MeshGeom>? = null,
    val bounds: android.graphics.RectF? = null
)

data class MeshGeom(
    val vertices: FloatBuffer,
    val indices: ShortBuffer,
    val triangleCount: Int,
    val vertexStride: Int,
    val positionOffsetFloats: Int = 0
)

data class StrokeInputKey(
    val x: Float,
    val y: Float,
    val elapsedTimeMillis: Long
)