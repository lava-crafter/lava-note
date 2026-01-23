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
    
    class DrawingPoint(val x: Float, val y: Float, val pressure: Float)
    val currentStrokePoints = mutableListOf<DrawingPoint>()
    
    var viewWidth: Int = 0
    var viewHeight: Int = 0

    fun initResources(width: Int, height: Int) {
        synchronized(lock) {
            if (width > 0 && height > 0 && (viewWidth != width || viewHeight != height)) {
                viewWidth = width
                viewHeight = height
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    historyRenderNode = RenderNode("VectorHistory").apply {
                        setPosition(0, 0, width, height)
                    }
                }
            }
        }
    }

    /**
     * Re-records all strokes in the undoStack into the GPU RenderNode.
     * This is called after Undo/Redo or when a stroke is finished.
     */
    fun updateHistoryCache(strokePaint: Paint) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        
        synchronized(lock) {
            val node = historyRenderNode ?: return
            val canvas = node.beginRecording()
            
            // Clear background
            canvas.drawColor(Color.WHITE)
            
            // Draw all strokes in history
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
                                synchronized(drawingData.lock) {
                                    drawingData.currentStrokePoints.clear()
                                    drawingData.currentStrokePoints.add(DrawingData.DrawingPoint(event.x, event.y, pressure))
                                }
                                moveCount = 0
                                r.renderMultiBufferedLayer(emptyList())
                            }
                            MotionEvent.ACTION_MOVE -> {
                                synchronized(drawingData.lock) {
                                    val points = drawingData.currentStrokePoints
                                    for (i in 0 until event.historySize) {
                                        points.add(DrawingData.DrawingPoint(
                                            event.getHistoricalX(i),
                                            event.getHistoricalY(i),
                                            event.getHistoricalPressure(i).coerceIn(0.1f, 1.0f)
                                        ))
                                    }
                                    points.add(DrawingData.DrawingPoint(event.x, event.y, pressure))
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

                                if (moveCount++ % 2 == 0) {
                                    r.renderMultiBufferedLayer(emptyList())
                                }
                                r.renderFrontBufferedLayer(StrokeSegment(event.x, event.y, pressure, predictedPoints))
                            }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                setHighRefreshRate(false)
                                synchronized(drawingData.lock) {
                                    if (drawingData.currentStrokePoints.size >= 2) {
                                        drawingData.undoStack.add(Stroke(ArrayList(drawingData.currentStrokePoints)))
                                        drawingData.redoStack.clear()
                                        drawingData.updateHistoryCache(strokePaint)
                                    }
                                    drawingData.currentStrokePoints.clear()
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
