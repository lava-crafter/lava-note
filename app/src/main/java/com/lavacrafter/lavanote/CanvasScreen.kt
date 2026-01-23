package com.lavacrafter.lavanote

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.Log
import android.view.MotionEvent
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
    var currentPath: Path? = null
    var pointsInPath: Int = 0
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
    val predictedPoints: List<Pair<Float, Float>> = emptyList()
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
            override fun onDrawFrontBufferedLayer(
                canvas: Canvas,
                bufferWidth: Int,
                bufferHeight: Int,
                param: StrokeSegment
            ) {
                synchronized(drawingData.lock) {
                    // Draw the current stroke in real-time
                    drawingData.currentPath?.let {
                        canvas.drawPath(it, strokePaint)
                    }
                }
                
                // Draw prediction
                if (param.predictedPoints.isNotEmpty()) {
                    var prevX = param.x
                    var prevY = param.y
                    for (point in param.predictedPoints) {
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
                    val bitmap = drawingData.historyBitmap
                    if (bitmap != null) {
                        canvas.drawBitmap(bitmap, 0f, 0f, null)
                    } else {
                        canvas.drawColor(Color.WHITE)
                    }
                    
                    drawingData.currentPath?.let {
                        canvas.drawPath(it, strokePaint)
                    }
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
            }
        }
    }

    AndroidView(
        factory = { context ->
            SurfaceView(context).apply {
                var moveCount = 0
                motionPredictor.value = MotionEventPredictor.newInstance(this)
                val r = CanvasFrontBufferedRenderer(this, callback)
                rendererRef.value = r

                setOnTouchListener { _, event ->
                    val predictor = motionPredictor.value ?: return@setOnTouchListener false
                    predictor.record(event)

                    when (event.action) {
                        MotionEvent.ACTION_DOWN -> {
                            drawingData.createBitmapIfNeeded(width, height)
                            synchronized(drawingData.lock) {
                                drawingData.currentPath = Path().apply { moveTo(event.x, event.y) }
                                drawingData.pointsInPath = 0
                            }
                            moveCount = 0
                            r.renderMultiBufferedLayer(emptyList())
                        }
                        MotionEvent.ACTION_MOVE -> {
                            synchronized(drawingData.lock) {
                                val path = drawingData.currentPath
                                if (path != null) {
                                    val newPoints = event.historySize + 1
                                    drawingData.pointsInPath += newPoints
                                    
                                    for (i in 0 until event.historySize) {
                                        path.lineTo(event.getHistoricalX(i), event.getHistoricalY(i))
                                    }
                                    path.lineTo(event.x, event.y)
                                    
                                    // Optimization: Bake very long paths into the bitmap incrementally
                                    // to keep rendering performance O(1).
                                    if (drawingData.pointsInPath > 150) {
                                        drawingData.historyCanvas?.drawPath(path, strokePaint)
                                        drawingData.currentPath = Path().apply { moveTo(event.x, event.y) }
                                        drawingData.pointsInPath = 0
                                    }
                                }
                            }
                            
                            val predictedPoints = mutableListOf<Pair<Float, Float>>()
                            val pEvent = predictor.predict()
                            if (pEvent != null) {
                                for (i in 0 until pEvent.historySize) {
                                    predictedPoints.add(Pair(pEvent.getHistoricalX(i), pEvent.getHistoricalY(i)))
                                }
                                predictedPoints.add(Pair(pEvent.x, pEvent.y))
                                pEvent.recycle()
                            }

                            // Only update multi-buffer occasionally to avoid queue congestion.
                            // The front buffer callback will handle the real-time feedback.
                            if (moveCount++ % 2 == 0) {
                                r.renderMultiBufferedLayer(emptyList())
                            }
                            r.renderFrontBufferedLayer(StrokeSegment(event.x, event.y, predictedPoints))
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            synchronized(drawingData.lock) {
                                drawingData.currentPath?.let { path ->
                                    drawingData.historyCanvas?.drawPath(path, strokePaint)
                                }
                                drawingData.currentPath = null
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
