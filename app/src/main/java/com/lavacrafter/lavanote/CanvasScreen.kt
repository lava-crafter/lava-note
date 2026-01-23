package com.lavacrafter.lavanote

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

/**
 * A minimal Whiteboard Surface using Jetpack Compose Canvas.
 */
@Composable
fun CanvasScreen() {
    // The path that stores all drawn points
    val path = remember { Path() }
    
    // A trigger to force recomposition of the Canvas when the path is updated
    var updateTrigger by remember { mutableStateOf(0) }
    
    // Stores the last position to calculate mid-points for smoothing
    var previousPoint by remember { mutableStateOf<Offset?>(null) }

    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White)
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { offset ->
                        path.moveTo(offset.x, offset.y)
                        previousPoint = offset
                        updateTrigger++
                    },
                    onDrag = { change, _ ->
                        val currentPoint = change.position
                        previousPoint?.let { prev ->
                            // smoothing: connect prev to current via a midpoint
                            val midPoint = Offset(
                                (prev.x + currentPoint.x) / 2f,
                                (prev.y + currentPoint.y) / 2f
                            )
                            // Use quadraticBezierTo for smoothing
                            // The previous point is the control point, and the midpoint is the end point
                            path.quadraticBezierTo(
                                prev.x,
                                prev.y,
                                midPoint.x,
                                midPoint.y
                            )
                        }
                        previousPoint = currentPoint
                        updateTrigger++
                    },
                    onDragEnd = {
                        previousPoint = null
                    },
                    onDragCancel = {
                        previousPoint = null
                    }
                )
            }
    ) {
        // Read updateTrigger to ensure we redraw whenever the path changes
        @Suppress("UNUSED_VARIABLE")
        val trigger = updateTrigger 
        
        drawPath(
            path = path,
            color = Color.Black,
            style = Stroke(
                width = 5.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )
    }
}
