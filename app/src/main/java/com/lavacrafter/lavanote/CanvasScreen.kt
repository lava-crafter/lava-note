package com.lavacrafter.lavanote

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.os.Build
import android.util.Log
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer
import androidx.input.motionprediction.MotionEventPredictor

private const val TAG = "LavaCanvas"

/**
 * Data holder for drawing state to avoid thread-safety and recomposition issues.
 */
class DrawingData {
    val lock = Any()
    var historyBitmap: Bitmap? = null
    var historyCanvas: Canvas? = null
    var renderNode: RenderNode? = null
    
    // Use points instead of Path to support variable width per segment
    class DrawingPoint(val x: Float, val y: Float, val pressure: Float)
    val currentStrokePoints = mutableListOf<DrawingPoint>()
    
    var viewWidth: Int = 0
    var viewHeight: Int = 0

    fun createBitmapIfNeeded(width: Int, height: Int) {
        synchronized(lock) {
            if (width > 0 && height > 0 && (historyBitmap == null || viewWidth != width || viewHeight != height)) {
                val oldBitmap = historyBitmap
                val newBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(newBitmap)
                canvas.drawColor(Color.WHITE)
                
                oldBitmap?.let {
                    canvas.drawBitmap(it, 0f, 0f, null)
                    it.recycle()
                }
                
                historyBitmap = newBitmap
                historyCanvas = canvas
                viewWidth = width
                viewHeight = height

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    renderNode = RenderNode("DrawingHistory").apply {
                        setPosition(0, 0, width, height)
                        val recordingCanvas = beginRecording()
                        recordingCanvas.drawBitmap(newBitmap, 0f, 0f, null)
                        endRecording()
                    }
                }
            }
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

    // Use a Ref or just a plain variable since we don't need recomposition when renderer is set
    val rendererRef = remember { mutableStateOf<CanvasFrontBufferedRenderer<StrokeSegment>?>(null) }
    val motionPredictor = remember { mutableStateOf<MotionEventPredictor?>(null) }

    val callback = remember {
        object : CanvasFrontBufferedRenderer.Callback<StrokeSegment> {
            private fun drawStrokeSegments(canvas: Canvas, points: List<DrawingData.DrawingPoint>, paint: Paint) {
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
                    drawStrokeSegments(canvas, drawingData.currentStrokePoints, strokePaint)
                }
                
                // Draw prediction with pressure-aware strokes (Optimized for S-Pen)
                if (param.predictedPoints.isNotEmpty()) {
                    var prevX = param.x
                    var prevY = param.y
                    
                    for (point in param.predictedPoints) {
                        val currX = point.first
                        val currY = point.second
                        val currPressure = point.third
                        
                        predictionPaint.strokeWidth = 6f * currPressure
                        canvas.drawLine(prevX, prevY, currX, currY, predictionPaint)
                        
                        prevX = currX
                        prevY = currY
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
                    canvas.drawColor(Color.WHITE) // Always ensure a base white color
                    
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        drawingData.renderNode?.let { node ->
                            if (canvas.isHardwareAccelerated) {
                                canvas.drawRenderNode(node)
                            } else {
                                drawingData.historyBitmap?.let { canvas.drawBitmap(it, 0f, 0f, null) }
                            }
                        }
                    } else {
                        val bitmap = drawingData.historyBitmap
                        if (bitmap != null) {
                            canvas.drawBitmap(bitmap, 0f, 0f, null)
                        } else {
                            canvas.drawColor(Color.WHITE)
                        }
                    }
                    
                    // Draw the currently active stroke segments on top of the history
                    drawStrokeSegments(canvas, drawingData.currentStrokePoints, strokePaint)
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            rendererRef.value?.release(true)
            synchronized(drawingData.lock) {
                drawingData.historyBitmap?.recycle()
                drawingData.historyBitmap = null
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    drawingData.renderNode?.discardDisplayList()
                }
            }
        }
    }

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
                            // Request frame rate on the holder's surface
                            holder.surface.setFrameRate(frameRate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to set frame rate", e)
                        }
                    }
                }

                // Fix startup glitch: Initialize view when surface is ready
                post {
                    if (width > 0 && height > 0) {
                        drawingData.createBitmapIfNeeded(width, height)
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
                            drawingData.createBitmapIfNeeded(width, height)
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
                                
                                // Optimization: Bake into bitmap if single stroke has too many points
                                if (points.size > 100) {
                                    val canvas = drawingData.historyCanvas
                                    if (canvas != null) {
                                        for (i in 1 until 80) {
                                            val p1 = points[i - 1]
                                            val p2 = points[i]
                                            strokePaint.strokeWidth = 8f * p2.pressure
                                            canvas.drawLine(p1.x, p1.y, p2.x, p2.y, strokePaint)
                                        }
                                        
                                        // Update GPU RenderNode
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                            drawingData.renderNode?.let { node ->
                                                val recordingCanvas = node.beginRecording()
                                                drawingData.historyBitmap?.let { recordingCanvas.drawBitmap(it, 0f, 0f, null) }
                                                node.endRecording()
                                            }
                                        }
                                        
                                        // Remove baked points
                                        repeat(79) { points.removeAt(0) }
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

                            if (moveCount++ % 2 == 0) {
                                r.renderMultiBufferedLayer(emptyList())
                            }
                            r.renderFrontBufferedLayer(StrokeSegment(event.x, event.y, pressure, predictedPoints))
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            setHighRefreshRate(false)
                            synchronized(drawingData.lock) {
                                val canvas = drawingData.historyCanvas
                                val points = drawingData.currentStrokePoints
                                if (canvas != null && points.size >= 2) {
                                    for (i in 1 until points.size) {
                                        val p1 = points[i - 1]
                                        val p2 = points[i]
                                        strokePaint.strokeWidth = 8f * p2.pressure
                                        canvas.drawLine(p1.x, p1.y, p2.x, p2.y, strokePaint)
                                    }
                                    
                                    // Update GPU RenderNode for persistent history
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                        drawingData.renderNode?.let { node ->
                                            val recordingCanvas = node.beginRecording()
                                            drawingData.historyBitmap?.let { recordingCanvas.drawBitmap(it, 0f, 0f, null) }
                                            node.endRecording()
                                        }
                                    }
                                }
                                points.clear()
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
}
