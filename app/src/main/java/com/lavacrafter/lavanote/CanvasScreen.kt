package com.lavacrafter.lavanote

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.SurfaceView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer
import androidx.input.motionprediction.MotionEventPredictor

/**
 * A segment of a stroke used for low-latency rendering.
 * Now includes optional predicted points.
 */
data class StrokeSegment(
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val isFirst: Boolean = false,
    val predictedPoints: List<Pair<Float, Float>> = emptyList()
)

/**
 * Extreme low-latency Whiteboard Surface using CanvasFrontBufferedRenderer.
 */
@Composable
fun CanvasScreen() {
    val allPaths = remember { mutableStateListOf<Path>() }
    var currentPath by remember { mutableStateOf<Path?>(null) }
    var lastX by remember { mutableStateOf(0f) }
    var lastY by remember { mutableStateOf(0f) }
    
    val strokePaint = remember {
        Paint().apply {
            color = Color.BLACK
            strokeWidth = 10f
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            isAntiAlias = true
        }
    }

    val predictionPaint = remember {
        Paint(strokePaint).apply {
            alpha = 100 // Lighter for prediction
        }
    }

    var renderer by remember { mutableStateOf<CanvasFrontBufferedRenderer<StrokeSegment>?>(null) }
    val motionPredictor = remember { mutableStateOf<MotionEventPredictor?>(null) }

    val callback = remember {
        object : CanvasFrontBufferedRenderer.Callback<StrokeSegment> {
            override fun onDrawFrontBufferedLayer(
                canvas: android.graphics.Canvas,
                bufferWidth: Int,
                bufferHeight: Int,
                param: StrokeSegment
            ) {
                // Draw real segment
                canvas.drawLine(param.startX, param.startY, param.endX, param.endY, strokePaint)
                
                // Draw predicted points
                if (param.predictedPoints.isNotEmpty()) {
                    var prevX = param.endX
                    var prevY = param.endY
                    for (point in param.predictedPoints) {
                        canvas.drawLine(prevX, prevY, point.first, point.second, predictionPaint)
                        prevX = point.first
                        prevY = point.second
                    }
                }
            }

            override fun onDrawMultiBufferedLayer(
                canvas: android.graphics.Canvas,
                bufferWidth: Int,
                bufferHeight: Int,
                params: Collection<StrokeSegment>
            ) {
                canvas.drawColor(Color.WHITE)
                allPaths.forEach { canvas.drawPath(it, strokePaint) }
                currentPath?.let { canvas.drawPath(it, strokePaint) }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            renderer?.release(true)
        }
    }

    AndroidView(
        factory = { context ->
            SurfaceView(context).apply {
                motionPredictor.value = MotionEventPredictor.newInstance(this)
                renderer = CanvasFrontBufferedRenderer(this, callback).apply {
                    renderMultiBufferedLayer(emptyList())
                }

                setOnTouchListener { v, event ->
                    val predictor = motionPredictor.value ?: return@setOnTouchListener false
                    predictor.record(event)

                    when (event.action) {
                        MotionEvent.ACTION_DOWN -> {
                            val path = Path().apply { moveTo(event.x, event.y) }
                            currentPath = path
                            lastX = event.x
                            lastY = event.y
                            renderer?.renderFrontBufferedLayer(
                                StrokeSegment(event.x, event.y, event.x, event.y, true)
                            )
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val x = event.x
                            val y = event.y
                            currentPath?.lineTo(x, y)

                            // 1. Commit the confirmed segment to multi-buffer layer.
                            // This clears the front buffer (where the previous prediction was).
                            renderer?.renderMultiBufferedLayer(emptyList())

                            // 2. Get new prediction
                            val predictedPoints = mutableListOf<Pair<Float, Float>>()
                            val predictedEvent = predictor.predict()
                            if (predictedEvent != null) {
                                for (i in 0 until predictedEvent.historySize) {
                                    predictedPoints.add(Pair(predictedEvent.getHistoricalX(i), predictedEvent.getHistoricalY(i)))
                                }
                                predictedPoints.add(Pair(predictedEvent.x, predictedEvent.y))
                                // Note: MotionEventPredictor.predict might return a reused event or one we need to recycle if it's a real MotionEvent.
                                // In current implementation it returns a MotionEvent that SHOULD be recycled if it's not null.
                                predictedEvent.recycle()
                            }

                            // 3. Draw the new prediction into the front buffer.
                            renderer?.renderFrontBufferedLayer(
                                StrokeSegment(x, y, x, y, false, predictedPoints)
                            )

                            lastX = x
                            lastY = y
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            currentPath?.let { allPaths.add(it) }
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
