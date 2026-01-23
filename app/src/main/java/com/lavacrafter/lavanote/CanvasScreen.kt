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
 * A segment for rendering. Front buffer holds prediction, Multi-buffer holds history.
 */
data class StrokeSegment(
    val x: Float,
    val y: Float,
    val predictedPoints: List<Pair<Float, Float>> = emptyList()
)

@Composable
fun CanvasScreen() {
    var currentPath by remember { mutableStateOf<Path?>(null) }
    
    // History cache to avoid expensive redrawing of thousands of points
    var historyBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var historyCanvas by remember { mutableStateOf<Canvas?>(null) }
    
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
            color = Color.RED // Use a different color to verify prediction is working
            alpha = 100
        }
    }

    var renderer by remember { mutableStateOf<CanvasFrontBufferedRenderer<StrokeSegment>?>(null) }
    val motionPredictor = remember { mutableStateOf<MotionEventPredictor?>(null) }

    val callback = remember {
        object : CanvasFrontBufferedRenderer.Callback<StrokeSegment> {
            override fun onDrawFrontBufferedLayer(
                canvas: Canvas,
                bufferWidth: Int,
                bufferHeight: Int,
                param: StrokeSegment
            ) {
                // Front buffer ONLY draws the prediction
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
                // Clear with history
                val bitmap = historyBitmap
                if (bitmap != null) {
                    canvas.drawBitmap(bitmap, 0f, 0f, null)
                } else {
                    canvas.drawColor(Color.WHITE)
                }
                
                // Draw current active stroke
                currentPath?.let {
                    canvas.drawPath(it, strokePaint)
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            renderer?.release(true)
            historyBitmap?.recycle()
        }
    }

    AndroidView(
        factory = { context ->
            SurfaceView(context).apply {
                motionPredictor.value = MotionEventPredictor.newInstance(this)
                renderer = CanvasFrontBufferedRenderer(this, callback)

                setOnTouchListener { _, event ->
                    val predictor = motionPredictor.value ?: return@setOnTouchListener false
                    predictor.record(event)

                    when (event.action) {
                        MotionEvent.ACTION_DOWN -> {
                            Log.d(TAG, "ACTION_DOWN")
                            if (historyBitmap == null) {
                                historyBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                                    val c = Canvas(this)
                                    c.drawColor(Color.WHITE)
                                    historyCanvas = c
                                }
                            }
                            currentPath = Path().apply { moveTo(event.x, event.y) }
                        }
                        MotionEvent.ACTION_MOVE -> {
                            currentPath?.lineTo(event.x, event.y)
                            
                            // Get prediction points
                            val predictedPoints = mutableListOf<Pair<Float, Float>>()
                            predictor.predict()?.let { predictedEvent ->
                                for (i in 0 until predictedEvent.historySize) {
                                    predictedPoints.add(Pair(predictedEvent.getHistoricalX(i), predictedEvent.getHistoricalY(i)))
                                }
                                predictedPoints.add(Pair(predictedEvent.x, predictedEvent.y))
                                predictedEvent.recycle()
                            }

                            // 1. Commit currentPath to multi-buffer (and clear front buffer)
                            renderer?.renderMultiBufferedLayer(emptyList())
                            
                            // 2. Draw prediction to front buffer
                            renderer?.renderFrontBufferedLayer(StrokeSegment(event.x, event.y, predictedPoints))
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            Log.d(TAG, "ACTION_UP")
                            currentPath?.let { path ->
                                historyCanvas?.drawPath(path, strokePaint)
                            }
                            currentPath = null
                            renderer?.renderMultiBufferedLayer(emptyList())
                        }
                    }
                    true
                }
            }
        },
        modifier = Modifier.fillMaxSize()
    )
}
