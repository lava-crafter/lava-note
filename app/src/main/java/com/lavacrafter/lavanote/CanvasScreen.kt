package com.lavacrafter.lavanote

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.os.Build
import android.util.Log
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceView
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer
import androidx.input.motionprediction.MotionEventPredictor

private const val TAG = "LavaCanvas"

/**
 * Represent a single vector stroke.
 */
class Stroke(
    val points: List<DrawingData.DrawingPoint>
)

/**
 * Data holder for vector drawing state.
 */
class DrawingData {
    val lock = Any()
    
    // History management
    val undoStack = mutableListOf<Stroke>()
    val redoStack = mutableListOf<Stroke>()
    
    // GPU Cache for historical strokes
    var historyRenderNode: RenderNode? = null
    
    // Cache for the part of the current stroke already rendered to multi-buffer
    var activeStrokeBitmap: Bitmap? = null
    var activeStrokeCanvas: Canvas? = null
    
    class DrawingPoint(val x: Float, val y: Float, val pressure: Float)
    val currentStrokePoints = mutableListOf<DrawingPoint>()
    val allPointsOfCurrentStroke = mutableListOf<DrawingPoint>()
    
    var viewWidth: Int = 0
    var viewHeight: Int = 0

    fun initResources(width: Int, height: Int) {
        synchronized(lock) {
            if (width > 0 && height > 0 && (viewWidth != width || viewHeight != height)) {
                viewWidth = width
                viewHeight = height
                
                // Clear active cache
                activeStrokeBitmap?.recycle()
                activeStrokeBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                activeStrokeCanvas = Canvas(activeStrokeBitmap!!)
                
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    historyRenderNode = RenderNode("VectorHistory").apply {
                        setPosition(0, 0, width, height)
                    }
                }
            }
        }
    }

    /**
     * Clear the bitmap cache for the current active stroke.
     */
    fun clearActiveStrokeCache() {
        synchronized(lock) {
            activeStrokeBitmap?.eraseColor(Color.TRANSPARENT)
            currentStrokePoints.clear()
            allPointsOfCurrentStroke.clear()
        }
    }

    fun recycleHistoryBitmap() {
        synchronized(lock) {
            historyBitmap?.recycle()
            historyBitmap = null
            historyCanvas = null
        }
    }

    /**
     * Re-records all strokes in the undoStack into the GPU RenderNode.
     * This is called after Undo/Redo or when a stroke is finished.
     */
    private var historyBitmap: Bitmap? = null
    private var historyCanvas: Canvas? = null

    private fun ensureHistoryBitmap() {
        if (historyBitmap == null || historyBitmap!!.width != viewWidth || historyBitmap!!.height != viewHeight) {
            historyBitmap?.recycle()
            historyBitmap = Bitmap.createBitmap(viewWidth, viewHeight, Bitmap.Config.ARGB_8888)
            historyCanvas = Canvas(historyBitmap!!)
            historyCanvas!!.drawColor(Color.WHITE)
        }
    }

    private fun flattenStrokeToBitmap(stroke: Stroke, strokePaint: Paint) {
        val canvas = historyCanvas ?: return
        val pts = stroke.points
        for (i in 1 until pts.size) {
            strokePaint.strokeWidth = 8f * pts[i].pressure
            canvas.drawLine(pts[i - 1].x, pts[i - 1].y, pts[i].x, pts[i].y, strokePaint)
        }
    }

    fun updateHistoryCache(strokePaint: Paint) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        
        synchronized(lock) {
            val node = historyRenderNode ?: return
            
            // Optimization 1: Increased undo capacity to 30.
            // Incremental flattening of the oldest stroke only when exceeding the limit.
            if (undoStack.size > 30) {
                ensureHistoryBitmap()
                flattenStrokeToBitmap(undoStack.removeAt(0), strokePaint)
            }

            // Optimization 2: Immediately flatten exceptionally long strokes.
            // Using 1500 points as a balance between undo-ability and GPU safety.
            val iterator = undoStack.iterator()
            while (iterator.hasNext()) {
                val stroke = iterator.next()
                if (stroke.points.size > 1500) {
                    ensureHistoryBitmap()
                    flattenStrokeToBitmap(stroke, strokePaint)
                    iterator.remove() 
                }
            }

            val canvas = node.beginRecording()
            if (historyBitmap == null) {
                canvas.drawColor(Color.WHITE)
            }
            
            // 1. Draw the flattened bitmap background if it exists
            historyBitmap?.let { canvas.drawBitmap(it, 0f, 0f, null) }
            
            // 2. Draw remaining vector strokes
            undoStack.forEach { stroke ->
                val pts = stroke.points
                if (pts.size >= 2) {
                    for (i in 1 until pts.size) {
                        val p1 = pts[i - 1]
                        val p2 = pts[i]
                        strokePaint.strokeWidth = 8f * p2.pressure
                        canvas.drawLine(p1.x, p1.y, p2.x, p2.y, strokePaint)
                    }
                }
            }
            node.endRecording()
        }
    }
}

/**
 * A segment for rendering. Front buffer holds prediction, Multi-buffer holds history.
 */
data class StrokeSegment(
    val x: Float,
    val y: Float,
    val pressure: Float = 1f,
    val predictedPoints: List<Triple<Float, Float, Float>> = emptyList() // x, y, pressure
)

@Composable
fun CanvasScreen() {
    val drawingData = remember { DrawingData() }
    
    val strokePaint = remember {
        Paint().apply {
            color = Color.BLACK
            strokeWidth = 8f
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            isAntiAlias = true
        }
    }

    val predictionPaint = remember {
        Paint(strokePaint).apply {
            color = Color.BLUE
            alpha = 80
            strokeWidth = 6f
        }
    }

    val rendererRef = remember { mutableStateOf<CanvasFrontBufferedRenderer<StrokeSegment>?>(null) }
    val motionPredictor = remember { mutableStateOf<MotionEventPredictor?>(null) }

    val callback = remember {
        object : CanvasFrontBufferedRenderer.Callback<StrokeSegment> {
            private fun drawPoints(canvas: Canvas, points: List<DrawingData.DrawingPoint>, paint: Paint) {
                if (points.size < 2) return
                for (i in 1 until points.size) {
                    val p1 = points[i - 1]
                    val p2 = points[i]
                    paint.strokeWidth = 8f * p2.pressure
                    canvas.drawLine(p1.x, p1.y, p2.x, p2.y, paint)
                }
            }

            override fun onDrawFrontBufferedLayer(
                canvas: Canvas,
                bufferWidth: Int,
                bufferHeight: Int,
                param: StrokeSegment
            ) {
                synchronized(drawingData.lock) {
                    // Critical: Draw history in the front buffer layer as well.
                    // This prevents the background from "disappearing" when drawing.
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        drawingData.historyRenderNode?.let { canvas.drawRenderNode(it) }
                    } else {
                        canvas.drawColor(Color.WHITE)
                        drawingData.undoStack.forEach { drawPoints(canvas, it.points, strokePaint) }
                    }

                    drawingData.activeStrokeBitmap?.let { canvas.drawBitmap(it, 0f, 0f, null) }
                    drawPoints(canvas, drawingData.currentStrokePoints, strokePaint)
                }
                
                if (param.predictedPoints.isNotEmpty()) {
                    var prevX = param.x
                    var prevY = param.y
                    for (point in param.predictedPoints) {
                        predictionPaint.strokeWidth = 6f * point.third
                        canvas.drawLine(prevX, prevY, point.first, point.second, predictionPaint)
                        prevX = point.first
                        prevY = point.second
                    }
                }
            }

            override fun onDrawMultiBufferedLayer(
                canvas: Canvas,
                bufferWidth: Int,
                bufferHeight: Int,
                params: Collection<StrokeSegment>
            ) {
                synchronized(drawingData.lock) {
                    canvas.drawColor(Color.WHITE)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        drawingData.historyRenderNode?.let { node ->
                            if (canvas.isHardwareAccelerated) {
                                canvas.drawRenderNode(node)
                            } else {
                                drawingData.undoStack.forEach { drawPoints(canvas, it.points, strokePaint) }
                            }
                        }
                    } else {
                        drawingData.undoStack.forEach { drawPoints(canvas, it.points, strokePaint) }
                    }
                    drawingData.activeStrokeBitmap?.let { canvas.drawBitmap(it, 0f, 0f, null) }
                    drawPoints(canvas, drawingData.currentStrokePoints, strokePaint)
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            rendererRef.value?.release(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                drawingData.historyRenderNode?.discardDisplayList()
            }
            drawingData.activeStrokeBitmap?.recycle()
            drawingData.recycleHistoryBitmap()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            factory = { context ->
                SurfaceView(context).apply {
                    holder.setFormat(PixelFormat.RGBA_8888)
                    
                    var moveCount = 0
                    motionPredictor.value = MotionEventPredictor.newInstance(this)
                    val r = CanvasFrontBufferedRenderer(this, callback)
                    rendererRef.value = r

                    fun setHighRefreshRate(enabled: Boolean) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            try {
                                val frameRate = if (enabled) 120f else 0f
                                holder.surface.setFrameRate(frameRate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
                            } catch (e: Exception) {
                                Log.e(TAG, "Failed to set frame rate", e)
                            }
                        }
                    }

                    // Handle screen rotation and size changes
                    addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
                        val w = right - left
                        val h = bottom - top
                        if (w > 0 && h > 0) {
                            drawingData.initResources(w, h)
                            drawingData.updateHistoryCache(strokePaint)
                            r.renderMultiBufferedLayer(emptyList())
                        }
                    }

                    post {
                        if (width > 0 && height > 0) {
                            drawingData.initResources(width, height)
                            drawingData.updateHistoryCache(strokePaint)
                            r.renderMultiBufferedLayer(emptyList())
                        }
                    }

                    setOnTouchListener { _, event ->
                        val predictor = motionPredictor.value ?: return@setOnTouchListener false
                        predictor.record(event)
                        val pressure = event.getPressure(0).coerceIn(0.1f, 1.0f)

                        when (event.action) {
                            MotionEvent.ACTION_DOWN -> {
                                setHighRefreshRate(true)
                                drawingData.initResources(width, height)
                                drawingData.clearActiveStrokeCache()
                                synchronized(drawingData.lock) {
                                    val firstPoint = DrawingData.DrawingPoint(event.x, event.y, pressure)
                                    drawingData.currentStrokePoints.add(firstPoint)
                                    drawingData.allPointsOfCurrentStroke.add(firstPoint)
                                }
                                moveCount = 0
                                r.renderMultiBufferedLayer(emptyList())
                            }
                            MotionEvent.ACTION_MOVE -> {
                                synchronized(drawingData.lock) {
                                    val points = drawingData.currentStrokePoints
                                    val allPoints = drawingData.allPointsOfCurrentStroke
                                    
                                    for (i in 0 until event.historySize) {
                                        val p = DrawingData.DrawingPoint(
                                            event.getHistoricalX(i),
                                            event.getHistoricalY(i),
                                            event.getHistoricalPressure(i).coerceIn(0.1f, 1.0f)
                                        )
                                        points.add(p)
                                        allPoints.add(p)
                                    }
                                    val currentPoint = DrawingData.DrawingPoint(event.x, event.y, pressure)
                                    points.add(currentPoint)
                                    allPoints.add(currentPoint)
                                    
                                    // Robustness Optimization: Auto-commit segment if stroke is too long (over 1200 points)
                                    // This prevents OOM and GPU command list overflow during continuous drawing.
                                    if (allPoints.size > 1200) {
                                        drawingData.undoStack.add(Stroke(ArrayList(allPoints)))
                                        drawingData.updateHistoryCache(strokePaint)
                                        
                                        // Continuous the stroke by starting a new segment from the current point
                                        allPoints.clear()
                                        allPoints.add(currentPoint)
                                        drawingData.clearActiveStrokeCache()
                                        // Force multi-buffer refresh to show the committed segment
                                        moveCount = 0 
                                    }

                                    // Optimization: Bake old segments of current stroke into a bitmap cache
                                    // to keep the "live" drawing list short and avoid O(N^2) redraws.
                                    if (points.size > 60) {
                                        val canvas = drawingData.activeStrokeCanvas
                                        if (canvas != null) {
                                            // Bake everything except the last 20 points
                                            val bakeCount = points.size - 20
                                            for (i in 1 until bakeCount) {
                                                val p1 = points[i - 1]
                                                val p2 = points[i]
                                                strokePaint.strokeWidth = 8f * p2.pressure
                                                canvas.drawLine(p1.x, p1.y, p2.x, p2.y, strokePaint)
                                            }
                                            // Remove baked points from the live list
                                            repeat(bakeCount - 1) { points.removeAt(0) }
                                        }
                                    }
                                }
                                
                                val predictedPoints = mutableListOf<Triple<Float, Float, Float>>()
                                val pEvent = predictor.predict()
                                if (pEvent != null) {
                                    for (i in 0 until pEvent.historySize) {
                                        predictedPoints.add(Triple(pEvent.getHistoricalX(i), pEvent.getHistoricalY(i), pEvent.getHistoricalPressure(i)))
                                    }
                                    predictedPoints.add(Triple(pEvent.x, pEvent.y, pEvent.pressure))
                                    pEvent.recycle()
                                }

                                if (moveCount++ % 5 == 0) {
                                    r.renderMultiBufferedLayer(emptyList())
                                }
                                r.renderFrontBufferedLayer(StrokeSegment(event.x, event.y, pressure, predictedPoints))
                            }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                setHighRefreshRate(false)
                                synchronized(drawingData.lock) {
                                    if (drawingData.allPointsOfCurrentStroke.size >= 2) {
                                        drawingData.undoStack.add(Stroke(ArrayList(drawingData.allPointsOfCurrentStroke)))
                                        drawingData.redoStack.clear()
                                        drawingData.updateHistoryCache(strokePaint)
                                    }
                                    drawingData.clearActiveStrokeCache()
                                }
                                r.renderMultiBufferedLayer(emptyList())
                            }
                        }
                        true
                    }
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // Floating Undo/Redo Buttons
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 32.dp)
                .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.05f), RoundedCornerShape(24.dp))
                .padding(4.dp)
        ) {
            IconButton(onClick = {
                synchronized(drawingData.lock) {
                    if (drawingData.undoStack.isNotEmpty()) {
                        drawingData.redoStack.add(drawingData.undoStack.removeAt(drawingData.undoStack.size - 1))
                        drawingData.updateHistoryCache(strokePaint)
                    }
                }
                rendererRef.value?.renderMultiBufferedLayer(emptyList())
            }) {
                Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo")
            }
            IconButton(onClick = {
                synchronized(drawingData.lock) {
                    if (drawingData.redoStack.isNotEmpty()) {
                        drawingData.undoStack.add(drawingData.redoStack.removeAt(drawingData.redoStack.size - 1))
                        drawingData.updateHistoryCache(strokePaint)
                    }
                }
                rendererRef.value?.renderMultiBufferedLayer(emptyList())
            }) {
                Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo")
            }
        }
    }
}
