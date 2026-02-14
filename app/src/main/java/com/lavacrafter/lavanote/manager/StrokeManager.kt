package com.lavacrafter.lavanote.manager

import android.graphics.RectF
import android.view.MotionEvent
import androidx.ink.brush.Brush as InkBrush
import androidx.ink.brush.InputToolType
import androidx.ink.brush.StockBrushes
import androidx.ink.geometry.PartitionedMesh
import androidx.ink.strokes.InProgressStroke
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke as InkStroke
import androidx.ink.strokes.StrokeInput
import androidx.ink.geometry.MutableVec
import com.lavacrafter.lavanote.model.Brush
import com.lavacrafter.lavanote.model.ToolType
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class StrokeManager {
    private val nextId = AtomicInteger(1)
    
    // 修改 1: 公开 activeStrokes 给 Renderer 使用
    val activeStrokes = ConcurrentHashMap<Int, InProgressStrokeData>()
    
    // Track start time for each stroke to calculate relative elapsedTimeMillis
    private val strokeStartTime = ConcurrentHashMap<Int, Long>()

    fun startStroke(event: MotionEvent, brush: Brush): Int {
        val id = nextId.getAndIncrement()
        val pointerIndex = event.actionIndex
        val pointerId = event.getPointerId(pointerIndex)
        val startTime = event.eventTime
        strokeStartTime[id] = startTime

        // 创建 Ink 笔刷实例
        val inkBrush = createInkBrush(brush)
        
        // 创建 InProgressStroke
        val inProgressStroke = InProgressStroke()
        inProgressStroke.start(inkBrush)

        // 初始输入数据
        val inputBatch = MutableStrokeInputBatch()
        val toolType = getInkToolType(event.getToolType(pointerIndex))
        
        // 添加第一个点
        inputBatch.add(
            StrokeInput.create(
                event.getX(pointerIndex),
                event.getY(pointerIndex),
                0L, // Start at 0 relative time
                toolType,
                event.getPressure(pointerIndex)
            )
        )
        
        inProgressStroke.enqueueInputs(inputBatch, MutableStrokeInputBatch())

        // 存入 Map
        val data = InProgressStrokeData(
            id = id,
            brush = brush,
            inProgressStroke = inProgressStroke
        )
        activeStrokes[id] = data
        
        return id
    }

    fun addToStroke(id: Int, event: MotionEvent, pointerIndex: Int) {
        val data = activeStrokes[id] ?: return
        val startTime = strokeStartTime[id] ?: event.eventTime
        val inProgressStroke = data.inProgressStroke

        // 批量添加输入点
        val inputBatch = MutableStrokeInputBatch()
        
        val toolType = getInkToolType(event.getToolType(pointerIndex))
        
        for (i in 0 until event.historySize) {
             inputBatch.add(
                StrokeInput.create(
                    event.getHistoricalX(pointerIndex, i),
                    event.getHistoricalY(pointerIndex, i),
                    event.getHistoricalEventTime(i) - startTime,
                    toolType,
                    event.getHistoricalPressure(pointerIndex, i)
                )
            )
        }

        inputBatch.add(
            StrokeInput.create(
                event.getX(pointerIndex),
                event.getY(pointerIndex),
                event.eventTime - startTime,
                toolType,
                event.getPressure(pointerIndex)
            )
        )

        inProgressStroke.enqueueInputs(inputBatch, MutableStrokeInputBatch())
    }

    fun cancelStroke(id: Int) {
        activeStrokes.remove(id)
        strokeStartTime.remove(id)
    }

    fun buildStrokeFromInkStroke(brush: Brush, inkStroke: InkStroke): Stroke {
        val geomData = extractMeshFromInkStroke(inkStroke)
        val box = inkStroke.shape.computeBoundingBox() ?: return Stroke(nextId.getAndIncrement(), brush, inkStroke, geomData)
        val bounds = RectF(box.xMin, box.yMin, box.xMax, box.yMax)
        return Stroke(
            id = nextId.getAndIncrement(),
            brush = brush,
            inkStroke = inkStroke,
            geomData = geomData,
            bounds = bounds
        )
    }

    /**
     * 结束笔画。
     * 返回一个完整的 Stroke 对象，其中包含用于烘焙到 FBO 的几何数据 (MeshGeom)。
     */
    fun finishStroke(id: Int, event: MotionEvent?): Stroke? {
        val data = activeStrokes.remove(id) ?: return null
        strokeStartTime.remove(id)
        
        // 标记完成
        data.inProgressStroke.finishInput()
        
        // 转换为不可变的 InkStroke
        val inkStroke = data.inProgressStroke.toImmutable()
        
        // 修改 2: 提取几何数据 (用于历史层绘制)
        // 这一步解决了“折线”问题，因为我们只在结束时提取一次确定的三角形
        val geomData = extractMeshFromInkStroke(inkStroke)
        
        // 计算边界
        val box = inkStroke.shape.computeBoundingBox() ?: return Stroke(id, data.brush, inkStroke, geomData)
        val bounds = RectF(box.xMin, box.yMin, box.xMax, box.yMax)

        return Stroke(
            id = id,
            brush = data.brush,
            inkStroke = inkStroke,
            geomData = geomData,
            bounds = bounds
        )
    }

    // --- 核心修复：正确的 Mesh 提取逻辑 ---
    private fun extractMeshFromInkStroke(inkStroke: InkStroke): List<MeshGeom> {
        val shape = inkStroke.shape
        val result = ArrayList<MeshGeom>()
        val tempVec = androidx.ink.geometry.MutableVec()

        for (i in 0 until shape.getRenderGroupCount()) {
            val meshes = shape.renderGroupMeshes(i)
            for (mesh in meshes) {
                val vertexCount = mesh.vertexCount
                val triangleCount = mesh.triangleCount

                // 1. 提取顶点 (X, Y)
                val vertices = FloatArray(vertexCount * 2)
                for (vIndex in 0 until vertexCount) {
                    mesh.fillPosition(vIndex, tempVec)
                    vertices[vIndex * 2] = tempVec.x
                    vertices[vIndex * 2 + 1] = tempVec.y
                }


                // 2. 提取索引
                val rawIndices = mesh.rawTriangleIndexData.duplicate()
                rawIndices.position(0)
                val rawIndexCount = rawIndices.remaining()
                val expectedIndexCount = triangleCount * 3
                val usableIndexCount = minOf(rawIndexCount, expectedIndexCount)
                val drawIndexCount = usableIndexCount - (usableIndexCount % 3)
                val rawIndexBuffer = ShortArray(drawIndexCount)
                rawIndices.get(rawIndexBuffer, 0, drawIndexCount)

                if (rawIndexCount != drawIndexCount || expectedIndexCount != drawIndexCount) {
                    android.util.Log.w(
                        "StrokeManager",
                        "Trimming raw indices: raw=$rawIndexCount expected=$expectedIndexCount draw=$drawIndexCount triangles=${triangleCount}"
                    )
                }

                val filteredIndices = ShortArray(drawIndexCount)
                var writePos = 0
                var maxIndex = -1
                var droppedTriangles = 0
                var i = 0
                while (i + 2 < drawIndexCount) {
                    val i0 = rawIndexBuffer[i].toInt() and 0xFFFF
                    val i1 = rawIndexBuffer[i + 1].toInt() and 0xFFFF
                    val i2 = rawIndexBuffer[i + 2].toInt() and 0xFFFF
                    if (i0 < vertexCount && i1 < vertexCount && i2 < vertexCount) {
                        filteredIndices[writePos] = i0.toShort()
                        filteredIndices[writePos + 1] = i1.toShort()
                        filteredIndices[writePos + 2] = i2.toShort()
                        if (i0 > maxIndex) maxIndex = i0
                        if (i1 > maxIndex) maxIndex = i1
                        if (i2 > maxIndex) maxIndex = i2
                        writePos += 3
                    } else {
                        droppedTriangles += 1
                    }
                    i += 3
                }

                if (droppedTriangles > 0) {
                    android.util.Log.e(
                        "StrokeManager",
                        "Dropped triangles: dropped=$droppedTriangles kept=${writePos / 3} vertexCount=$vertexCount"
                    )
                }

                val indices = if (writePos == drawIndexCount) {
                    rawIndexBuffer
                } else {
                    filteredIndices.copyOf(writePos)
                }

                result.add(MeshGeom(vertices, indices))
            }
        }
        android.util.Log.d("StrokeManager", "Extracted mesh: groups=${shape.getRenderGroupCount()}, meshes=${result.size}")
        return result
    }

    fun createInkBrush(brush: Brush): InkBrush {
        val family = when (brush.type) {
            ToolType.PEN -> StockBrushes.marker()
            ToolType.HIGHLIGHTER -> StockBrushes.highlighter()
            ToolType.ERASER -> StockBrushes.marker()
            else -> StockBrushes.marker()
        }
        
        return InkBrush.createWithColorIntArgb(
            family = family,
            colorIntArgb = brush.color,
            size = brush.size,
            epsilon = 0.1f
        )
    }

    private fun getInkToolType(androidType: Int): InputToolType {
        return when (androidType) {
            MotionEvent.TOOL_TYPE_STYLUS -> InputToolType.STYLUS
            MotionEvent.TOOL_TYPE_FINGER -> InputToolType.TOUCH
            MotionEvent.TOOL_TYPE_MOUSE -> InputToolType.MOUSE
            else -> InputToolType.UNKNOWN
        }
    }
}

// --- Data Classes ---

data class InProgressStrokeData(
    val id: Int,
    val brush: Brush,
    val inProgressStroke: InProgressStroke
)

data class Stroke(
    val id: Int,
    val brush: Brush,
    val inkStroke: InkStroke,
    // 允许为空，因为烘焙到 FBO 后我们会设为 null 以释放内存
    var geomData: List<MeshGeom>? = null, 
    val bounds: RectF? = null
)

data class MeshGeom(
    val vertices: FloatArray,
    val indices: ShortArray
)
