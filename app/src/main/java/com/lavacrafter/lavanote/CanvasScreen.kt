package com.lavacrafter.lavanote

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer

/**
 * A segment of a stroke used for low-latency rendering.
 */
data class StrokeSegment(
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val isFirst: Boolean = false
)

/**
 * Extreme low-latency Whiteboard Surface using CanvasFrontBufferedRenderer.
 */
@Composable
fun CanvasScreen() {
    val allPaths = remember { mutableStateListOf<Path>() }
    var currentPath by remember { mutableStateOf<Path?>(null) }
    var previousPoint by remember { mutableStateOf<Offset?>(null) }
    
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

    var renderer by remember { mutableStateOf<CanvasFrontBufferedRenderer<StrokeSegment>?>(null) }

    val callback = remember {
        object : CanvasFrontBufferedRenderer.Callback<StrokeSegment> {
            override fun onDrawFrontBufferedLayer(
                canvas: android.graphics.Canvas,
                bufferWidth: Int,
                bufferHeight: Int,
                param: StrokeSegment
            ) {
                // Draw only the new segment for instant feedback
                canvas.drawLine(param.startX, param.startY, param.endX, param.endY, strokePaint)
            }

            override fun onDrawMultiBufferedLayer(
                canvas: android.graphics.Canvas,
                bufferWidth: Int,
                bufferHeight: Int,
                params: Collection<StrokeSegment>
            ) {
                // Clear and redraw everything to the stable layer
                canvas.drawColor(Color.WHITE)
                
                // Draw all finished paths
                allPaths.forEach { path ->
                    canvas.drawPath(path, strokePaint)
                }
                
                // Draw the current active path if it exists
                currentPath?.let {
                    canvas.drawPath(it, strokePaint)
                }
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
                // Background must be white
                renderer = CanvasFrontBufferedRenderer(this, callback).apply {
                    // Initial clear
                    renderMultiBufferedLayer(emptyList())
                }
            }
        },
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { offset ->
                        val path = Path().apply {
                            moveTo(offset.x, offset.y)
                        }
                        currentPath = path
                        previousPoint = offset
                        // Start the low-latency render sequence
                        renderer?.renderFrontBufferedLayer(StrokeSegment(offset.x, offset.y, offset.x, offset.y, true))
                    },
                    onDrag = { change, _ ->
                        val currentPoint = change.position
                        val prev = previousPoint
                        
                        if (prev != null && currentPath != null) {
                            // Smoothing: simple line for front-buffer, can use quad for multi-buffer
                            currentPath?.lineTo(currentPoint.x, currentPoint.y)
                            
                            val segment = StrokeSegment(prev.x, prev.y, currentPoint.x, currentPoint.y)
                            renderer?.renderFrontBufferedLayer(segment)
                            
                            previousPoint = currentPoint
                        }
                    },
                    onDragEnd = {
                        currentPath?.let {
                            allPaths.add(it)
                        }
                        currentPath = null
                        previousPoint = null
                        // Commit the entire stroke to the multi-buffered layer
                        renderer?.renderMultiBufferedLayer(emptyList()) 
                    },
                    onDragCancel = {
                        currentPath = null
                        previousPoint = null
                        renderer?.renderMultiBufferedLayer(emptyList())
                    }
                )
            }
    )
}
