package com.lavacrafter.notes.manager

import android.graphics.RectF
import android.view.InputDevice
import android.view.MotionEvent
import androidx.ink.brush.BrushBehavior
import androidx.ink.brush.Brush as InkBrush
import androidx.ink.brush.BrushFamily
import androidx.ink.brush.BrushPaint
import androidx.ink.brush.BrushTip
import androidx.ink.brush.ExperimentalInkCustomBrushApi
import androidx.ink.brush.InputToolType
import androidx.ink.brush.StockBrushes
import androidx.ink.geometry.PartitionedMesh
import androidx.ink.strokes.InProgressStroke
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke as InkStroke
import androidx.ink.strokes.StrokeInput
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.PenMode
import com.lavacrafter.notes.model.ToolType
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.round

@OptIn(ExperimentalInkCustomBrushApi::class)
class StrokeManager {
    private val nextId = AtomicInteger(1)
    private val fixedStrokeUnitLengthCm = StrokeInput.NO_STROKE_UNIT_LENGTH
    
    // 修改 1: 公开 activeStrokes 给 Renderer 使用
    val activeStrokes = ConcurrentHashMap<Int, InProgressStrokeData>()
    
    // Track start time for each stroke to calculate relative elapsedTimeMillis
    private val strokeStartTime = ConcurrentHashMap<Int, Long>()
    private val lastInputByStroke = ConcurrentHashMap<Int, InputSample>()

    fun ensureNextIdAtLeast(nextValue: Int) {
        while (true) {
            val current = nextId.get()
            if (current >= nextValue) {
                return
            }
            if (nextId.compareAndSet(current, nextValue)) {
                return
            }
        }
    }

    fun toStrokeData(stroke: Stroke): StrokeData {
        val typeCode = when (stroke.brush.type) {
            ToolType.PEN -> 0
            ToolType.HIGHLIGHTER -> 1
            ToolType.ERASER -> 2
            ToolType.LASSO -> 0
        }
        val penModeCode = stroke.brush.penMode.storageValue

        val normalizedPoints = if (stroke.points.isNotEmpty()) {
            stroke.points
        } else {
            val fallbackPoint = stroke.bounds?.let { bounds ->
                StrokePoint(
                    x = (bounds.left + bounds.right) * 0.5f,
                    y = (bounds.top + bounds.bottom) * 0.5f,
                    pressure = 1f,
                    elapsedTimeMillis = 0L
                )
            }
            if (fallbackPoint != null) listOf(fallbackPoint) else emptyList()
        }

        val points = normalizedPoints.map { point ->
            PointData(
                x = round(point.x * 100f) / 100f,
                y = round(point.y * 100f) / 100f,
                p = round(point.pressure * 100f) / 100f,
                t = point.elapsedTimeMillis
            )
        }

        return StrokeData(
            id = stroke.id,
            points = points,
            color = stroke.brush.color,
            width = stroke.brush.size,
            toolType = typeCode,
            penMode = penModeCode,
            pageIndex = stroke.pageIndex
        )
    }

    fun buildStrokeFromData(strokeData: StrokeData): Stroke? {
        return buildStrokeFromData(strokeData, strokeData.id)
    }

    fun buildStrokeFromData(
        strokeData: StrokeData,
        strokeId: Int,
        translationX: Float = 0f,
        translationY: Float = 0f
    ): Stroke? {
        val toolType = when (strokeData.toolType) {
            0 -> ToolType.PEN
            1 -> ToolType.HIGHLIGHTER
            2 -> ToolType.ERASER
            3 -> ToolType.LASSO
            else -> ToolType.PEN
        }
        val penMode = when (toolType) {
            ToolType.PEN -> PenMode.fromStorageValue(strokeData.penMode)
            ToolType.HIGHLIGHTER, ToolType.ERASER, ToolType.LASSO -> PenMode.FIXED
        }
        val points = strokeData.points.map { point ->
            StrokePoint(
                x = point.x + translationX,
                y = point.y + translationY,
                pressure = point.p,
                elapsedTimeMillis = point.t
            )
        }
        val brush = Brush(
            type = toolType,
            color = strokeData.color,
            size = strokeData.width,
            penMode = penMode
        )
        return buildStrokeFromPoints(strokeId, brush, points, strokeData.pageIndex)
    }

    fun allocateStrokeId(): Int {
        return nextId.getAndIncrement()
    }

    fun startStroke(event: MotionEvent, brush: Brush, pageIndex: Int, pageBounds: RectF): Int {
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
        val toolType = getInkToolType(
            androidType = event.getToolType(pointerIndex),
            isStylusLike = isSamsungSpenLike(event) || event.isFromSource(InputDevice.SOURCE_STYLUS)
        )
        
        // 添加第一个点
        inputBatch.add(
            StrokeInput.create(
                x = event.getX(pointerIndex),
                y = event.getY(pointerIndex),
                elapsedTimeMillis = 0L, // Start at 0 relative time
                toolType = toolType,
                strokeUnitLengthCm = fixedStrokeUnitLengthCm,
                pressure = event.getPressure(pointerIndex)
            )
        )
        lastInputByStroke[id] = InputSample(
            x = event.getX(pointerIndex),
            y = event.getY(pointerIndex),
            elapsedTimeMillis = 0L
        )
        
        inProgressStroke.enqueueInputs(inputBatch, MutableStrokeInputBatch())

        // 存入 Map
        val data = InProgressStrokeData(
            id = id,
            brush = brush,
            pageIndex = pageIndex,
            pageBounds = pageBounds,
            inProgressStroke = inProgressStroke,
            points = mutableListOf(
                StrokePoint(
                    x = event.getX(pointerIndex),
                    y = event.getY(pointerIndex),
                    pressure = event.getPressure(pointerIndex),
                    elapsedTimeMillis = 0L
                )
            )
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
        var addedCount = 0
        var lastSample = lastInputByStroke[id]
        
        val toolType = getInkToolType(
            androidType = event.getToolType(pointerIndex),
            isStylusLike = isSamsungSpenLike(event) || event.isFromSource(InputDevice.SOURCE_STYLUS)
        )
        
        for (i in 0 until event.historySize) {
            val x = event.getHistoricalX(pointerIndex, i)
            val y = event.getHistoricalY(pointerIndex, i)
            if (y < data.pageBounds.top || y >= data.pageBounds.bottom) {
                continue
            }
            val elapsedTimeMillis = event.getHistoricalEventTime(i) - startTime
            if (lastSample != null && lastSample.x == x && lastSample.y == y && lastSample.elapsedTimeMillis == elapsedTimeMillis) {
                continue
            }
             inputBatch.add(
                StrokeInput.create(
                    x = x,
                    y = y,
                    elapsedTimeMillis = elapsedTimeMillis,
                    toolType = toolType,
                    strokeUnitLengthCm = fixedStrokeUnitLengthCm,
                    pressure = event.getHistoricalPressure(pointerIndex, i)
                )
            )
            addedCount++
            data.points.add(
                StrokePoint(
                    x = x,
                    y = y,
                    pressure = event.getHistoricalPressure(pointerIndex, i),
                    elapsedTimeMillis = elapsedTimeMillis
                )
            )
            lastSample = InputSample(x = x, y = y, elapsedTimeMillis = elapsedTimeMillis)
        }

        val currentX = event.getX(pointerIndex)
        val currentY = event.getY(pointerIndex)
        if (currentY < data.pageBounds.top || currentY >= data.pageBounds.bottom) {
            if (addedCount > 0) {
                inProgressStroke.enqueueInputs(inputBatch, MutableStrokeInputBatch())
                if (lastSample != null) {
                    lastInputByStroke[id] = lastSample
                }
            }
            return
        }
        val currentElapsedTimeMillis = event.eventTime - startTime
        if (lastSample == null || lastSample.x != currentX || lastSample.y != currentY || lastSample.elapsedTimeMillis != currentElapsedTimeMillis) {
        inputBatch.add(
            StrokeInput.create(
                x = currentX,
                y = currentY,
                elapsedTimeMillis = currentElapsedTimeMillis,
                toolType = toolType,
                strokeUnitLengthCm = fixedStrokeUnitLengthCm,
                pressure = event.getPressure(pointerIndex)
            )
        )
            addedCount++
            data.points.add(
                StrokePoint(
                    x = currentX,
                    y = currentY,
                    pressure = event.getPressure(pointerIndex),
                    elapsedTimeMillis = currentElapsedTimeMillis
                )
            )
            lastSample = InputSample(
                x = currentX,
                y = currentY,
                elapsedTimeMillis = currentElapsedTimeMillis
            )
        }

        if (addedCount > 0) {
            inProgressStroke.enqueueInputs(inputBatch, MutableStrokeInputBatch())
            lastInputByStroke[id] = lastSample
        }
    }

    fun cancelStroke(id: Int) {
        activeStrokes.remove(id)
        strokeStartTime.remove(id)
        lastInputByStroke.remove(id)
    }

    fun buildStrokeFromInkStroke(
        strokeId: Int,
        brush: Brush,
        inkStroke: InkStroke,
        pageIndex: Int,
        points: List<StrokePoint> = emptyList()
    ): Stroke {
        android.util.Log.d("StrokeManager", "buildStrokeFromInkStroke: START strokeId=$strokeId")
        val geomData = extractMeshFromInkStroke(inkStroke)
        android.util.Log.d("StrokeManager", "buildStrokeFromInkStroke: geomData.size=${geomData.size}")
        val box = inkStroke.shape.computeBoundingBox()
        val bounds = box?.let { RectF(it.xMin, it.yMin, it.xMax, it.yMax) }
        ensureNextIdAtLeast(strokeId + 1)
        return Stroke(
            id = strokeId,
            brush = brush,
            inkStroke = inkStroke,
            geomData = geomData,
            bounds = bounds,
            points = points,
            pageIndex = pageIndex
        )
    }

    fun buildStrokeFromInkStroke(brush: Brush, inkStroke: InkStroke, pageIndex: Int): Stroke {
        return buildStrokeFromInkStroke(allocateStrokeId(), brush, inkStroke, pageIndex)
    }

    fun buildStrokeFromPoints(strokeId: Int, brush: Brush, points: List<StrokePoint>, pageIndex: Int): Stroke? {
        if (points.isEmpty()) {
            return null
        }
        val inProgressStroke = InProgressStroke()
        inProgressStroke.start(createInkBrush(brush))

        val inputBatch = MutableStrokeInputBatch()
        val toolType = when (brush.type) {
            ToolType.PEN -> androidx.ink.brush.InputToolType.STYLUS
            ToolType.HIGHLIGHTER -> androidx.ink.brush.InputToolType.STYLUS
            ToolType.ERASER -> androidx.ink.brush.InputToolType.TOUCH
            ToolType.LASSO -> androidx.ink.brush.InputToolType.STYLUS
        }

        var lastX = Float.NaN
        var lastY = Float.NaN
        var lastTime = -1L

        points.forEach { point ->
            if (point.x == lastX && point.y == lastY && point.elapsedTimeMillis == lastTime) {
                return@forEach
            }

            inputBatch.add(
                StrokeInput.create(
                    x = point.x,
                    y = point.y,
                    elapsedTimeMillis = point.elapsedTimeMillis,
                    toolType = toolType,
                    strokeUnitLengthCm = fixedStrokeUnitLengthCm,
                    pressure = point.pressure
                )
            )
            
            lastX = point.x
            lastY = point.y
            lastTime = point.elapsedTimeMillis
        }

        inProgressStroke.enqueueInputs(inputBatch, MutableStrokeInputBatch())
        inProgressStroke.finishInput()
        val inkStroke = inProgressStroke.toImmutable()
        val geomData = extractMeshFromInkStroke(inkStroke)
        val box = inkStroke.shape.computeBoundingBox()
        val bounds = if (box != null) RectF(box.xMin, box.yMin, box.xMax, box.yMax) else null

        ensureNextIdAtLeast(strokeId + 1)
        return Stroke(
            id = strokeId,
            brush = brush,
            inkStroke = inkStroke,
            geomData = geomData,
            bounds = bounds,
            points = points,
            pageIndex = pageIndex
        )
    }

    /**
     * 结束笔画。
     * 返回一个完整的 Stroke 对象，其中包含用于烘焙到 FBO 的几何数据 (MeshGeom)。
     */
    fun finishStroke(id: Int, event: MotionEvent?): Stroke? {
        val data = activeStrokes.remove(id) ?: return null
        strokeStartTime.remove(id)
        lastInputByStroke.remove(id)
        
        // 标记完成
        data.inProgressStroke.finishInput()
        
        // 转换为不可变的 InkStroke
        val inkStroke = data.inProgressStroke.toImmutable()
        
        // 修改 2: 提取几何数据 (用于历史层绘制)
        // 这一步解决了“折线”问题，因为我们只在结束时提取一次确定的三角形
        val geomData = extractMeshFromInkStroke(inkStroke)
        android.util.Log.d("StrokeManager", "finishStroke: id=$id geomData.size=${geomData.size}")
        
        // 计算边界
        val box = inkStroke.shape.computeBoundingBox() ?: return Stroke(
            id = id,
            brush = data.brush,
            inkStroke = inkStroke,
            geomData = geomData,
            bounds = null,
            points = data.points.toList(),
            pageIndex = data.pageIndex
        )
        val bounds = RectF(box.xMin, box.yMin, box.xMax, box.yMax)

        return Stroke(
            id = id,
            brush = data.brush,
            inkStroke = inkStroke,
            geomData = geomData,
            bounds = bounds,
            points = data.points.toList(),
            pageIndex = data.pageIndex
        )
    }

    // --- 核心修复：简化的 mesh 提取逻辑 ---
    private fun extractMeshFromInkStroke(inkStroke: InkStroke): List<MeshGeom> {
        val shape = inkStroke.shape
        val result = ArrayList<MeshGeom>()
        val tempVec = androidx.ink.geometry.MutableVec()

        val groupCount = shape.getRenderGroupCount()
        android.util.Log.d("StrokeManager", "extractMesh: groupCount=$groupCount")

        for (i in 0 until groupCount) {
            val meshes = shape.renderGroupMeshes(i)
            android.util.Log.d("StrokeManager", "Group $i: ${meshes.size} meshes")
            
            for (meshIdx in meshes.indices) {
                val mesh = meshes[meshIdx]
                val vertexCount = mesh.vertexCount
                val triangleCount = mesh.triangleCount

                android.util.Log.d("StrokeManager", "Processing mesh $meshIdx: verts=$vertexCount triangles=$triangleCount")

                // 1. 提取顶点 (X, Y)
                val vertices = FloatArray(vertexCount * 2)
                for (vIndex in 0 until vertexCount) {
                    mesh.fillPosition(vIndex, tempVec)
                    vertices[vIndex * 2] = tempVec.x
                    vertices[vIndex * 2 + 1] = tempVec.y
                }

                // 2. 提取索引 - 直接读取生的缓冲区数据
                val indexArray = try {
                    val rawData = mesh.rawTriangleIndexData
                    val expectedIndexCount = triangleCount * 3
                    val indices = ShortArray(expectedIndexCount)
                    
                    val remaining = rawData.remaining()
                    val bytesPerIndex = if (expectedIndexCount > 0 && remaining % expectedIndexCount == 0) {
                        remaining / expectedIndexCount
                    } else {
                        -1
                    }
                    android.util.Log.d(
                        "StrokeManager",
                        "Index buffer: expectedCount=$expectedIndexCount remaining=$remaining bytesPerIndex=$bytesPerIndex"
                    )

                    if (expectedIndexCount <= 0 || remaining < expectedIndexCount) {
                        android.util.Log.w(
                            "StrokeManager",
                            "Insufficient index data: expectedCount=$expectedIndexCount but gotBytes=$remaining"
                        )
                        ShortArray(0)
                    } else {
                        rawData.position(0)
                        var parseFailed = false
                        for (j in 0 until expectedIndexCount) {
                            val indexValue = when (bytesPerIndex) {
                                1 -> {
                                    rawData.get().toInt() and 0xFF
                                }
                                2 -> {
                                    val b1 = rawData.get().toInt() and 0xFF
                                    val b2 = rawData.get().toInt() and 0xFF
                                    (b2 shl 8) or b1
                                }
                                4 -> {
                                    val b1 = rawData.get().toInt() and 0xFF
                                    val b2 = rawData.get().toInt() and 0xFF
                                    val b3 = rawData.get().toInt() and 0xFF
                                    val b4 = rawData.get().toInt() and 0xFF
                                    (b4 shl 24) or (b3 shl 16) or (b2 shl 8) or b1
                                }
                                else -> {
                                    android.util.Log.w(
                                        "StrokeManager",
                                        "Unsupported index width: bytesPerIndex=$bytesPerIndex remaining=$remaining expectedCount=$expectedIndexCount"
                                    )
                                    parseFailed = true
                                    0
                                }
                            }
                            if (parseFailed) break
                            if (indexValue < 0 || indexValue > 0xFFFF) {
                                android.util.Log.w("StrokeManager", "Index value out of range for short: $indexValue")
                                parseFailed = true
                                break
                            }
                            indices[j] = indexValue.toShort()
                        }
                        if (parseFailed) {
                            ShortArray(0)
                        } else {
                            android.util.Log.d("StrokeManager", "Read ${indices.size} indices successfully")
                            indices
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("StrokeManager", "Error reading indices: ${e.message}", e)
                    ShortArray(0)
                }
                
                if (indexArray.isNotEmpty()) {
                    result.add(MeshGeom(vertices, indexArray))
                    android.util.Log.d("StrokeManager", "Mesh added to result: total=${result.size}")
                } else {
                    android.util.Log.w("StrokeManager", "Empty index array for mesh $meshIdx")
                }
            }
        }
        android.util.Log.d("StrokeManager", "extractMesh complete: returned ${result.size} meshes")
        return result
    }

    private fun createRoundPressurePenFamily(
        clientBrushFamilyId: String,
        minPressureMultiplier: Float,
        maxPressureMultiplier: Float,
    ): BrushFamily {
        val pressureBehavior =
            BrushBehavior(
                listOf(
                    BrushBehavior.TargetNode(
                        target = BrushBehavior.Target.SIZE_MULTIPLIER,
                        targetModifierRangeStart = minPressureMultiplier,
                        targetModifierRangeEnd = maxPressureMultiplier,
                        input =
                            BrushBehavior.ToolTypeFilterNode(
                                enabledToolTypes = setOf(InputToolType.STYLUS),
                                input =
                                    BrushBehavior.SourceNode(
                                        source = BrushBehavior.Source.NORMALIZED_PRESSURE,
                                        sourceValueRangeStart = 0f,
                                        sourceValueRangeEnd = 1f,
                                    ),
                            ),
                    )
                )
            )

        return BrushFamily(
            tip = BrushTip(behaviors = listOf(pressureBehavior)),
            paint = BrushPaint(),
            clientBrushFamilyId = clientBrushFamilyId,
        )
    }

    private val fountainPenFamily: BrushFamily by lazy {
        createRoundPressurePenFamily(
            clientBrushFamilyId = "lavanote-round-fountain-pen",
            minPressureMultiplier = 1.0f,
            maxPressureMultiplier = 1.75f,
        )
    }

    private val ballpointPenFamily: BrushFamily by lazy {
        createRoundPressurePenFamily(
            clientBrushFamilyId = "lavanote-round-ballpoint-pen",
            minPressureMultiplier = 1.0f,
            maxPressureMultiplier = 1.75f,
        )
    }

    fun createInkBrush(brush: Brush): InkBrush {
        val family = when (brush.type) {
            ToolType.PEN -> when (brush.penMode) {
                PenMode.FOUNTAIN_PEN -> fountainPenFamily
                PenMode.BALLPOINT_PEN -> ballpointPenFamily
                PenMode.PENCIL -> StockBrushes.pencilUnstable
                PenMode.FIXED -> ballpointPenFamily
            }
            ToolType.HIGHLIGHTER -> StockBrushes.highlighter()
            ToolType.ERASER -> StockBrushes.marker()
            ToolType.LASSO -> StockBrushes.marker()
        }
        
        return InkBrush.createWithColorIntArgb(
            family = family,
            colorIntArgb = brush.color,
            size = brush.size,
            epsilon = 0.1f
        )
    }

    private fun getInkToolType(androidType: Int, isStylusLike: Boolean = false): InputToolType {
        return when {
            isStylusLike -> InputToolType.STYLUS
            androidType == MotionEvent.TOOL_TYPE_STYLUS -> InputToolType.STYLUS
            androidType == MotionEvent.TOOL_TYPE_FINGER -> InputToolType.TOUCH
            androidType == MotionEvent.TOOL_TYPE_MOUSE -> InputToolType.MOUSE
            else -> InputToolType.UNKNOWN
        }
    }
}

// --- Data Classes ---

data class InProgressStrokeData(
    val id: Int,
    val brush: Brush,
    val pageIndex: Int,
    val pageBounds: RectF,
    val inProgressStroke: InProgressStroke,
    val points: MutableList<StrokePoint>
)

data class InputSample(
    val x: Float,
    val y: Float,
    val elapsedTimeMillis: Long
)

data class Stroke(
    val id: Int,
    val brush: Brush,
    val inkStroke: InkStroke,
    // 允许为空，因为烘焙到 FBO 后我们会设为 null 以释放内存
    var geomData: List<MeshGeom>? = null, 
    val bounds: RectF? = null,
    val points: List<StrokePoint> = emptyList(),
    val pageIndex: Int
)

data class StrokePoint(
    val x: Float,
    val y: Float,
    val pressure: Float,
    val elapsedTimeMillis: Long
)

data class MeshGeom(
    val vertices: FloatArray,
    val indices: ShortArray
)
