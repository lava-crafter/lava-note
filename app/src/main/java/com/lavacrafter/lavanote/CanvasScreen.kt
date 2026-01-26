package com.lavacrafter.lavanote

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Backspace
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.HistoryEdu
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.material3.*
import androidx.compose.ui.graphics.drawscope.Stroke as ComposeStroke
import androidx.compose.foundation.clickable
import com.lavacrafter.lavanote.model.ToolType
import com.lavacrafter.lavanote.model.PenMode
import com.lavacrafter.lavanote.model.Brush

@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class)
@Composable
fun CanvasScreen(
    drawingData: DrawingData,
    strokeManager: StrokeManager
) {
    var inProgressStrokeId by remember { mutableStateOf<Int?>(null) }
    val rendererRef = remember { mutableStateOf<CanvasFrontBufferedRenderer<Int>?>(null) }
    val predictorRef = remember { mutableStateOf<MotionEventPredictor?>(null) }

    // Tool Settings States
    var selectedTool by remember { mutableStateOf(ToolType.PEN) }
    var penMode by remember { mutableStateOf(PenMode.STANDARD) }
    var penSize by remember { mutableStateOf(5f) }
    var penColor by remember { mutableStateOf(Color.BLACK) }
    
    var highlighterSize by remember { mutableStateOf(35f) }
    var highlighterColor by remember { mutableStateOf(0xFFFFFF00.toInt()) } // Yellow
    var highlighterAlpha by remember { mutableStateOf(0.5f) }
    
    var eraserSize by remember { mutableStateOf(40f) }
    var isPalmRejectionEnabled by remember { mutableStateOf(true) }

    // UI States
    var showSettingsPopup by remember { mutableStateOf(false) }
    var cursorPosition by remember { mutableStateOf<Offset?>(null) }
    val erasedStrokesInSession = remember { mutableListOf<com.lavacrafter.lavanote.manager.Stroke>() }

    // Calculated Brush
    val currentBrush = remember(selectedTool, penMode, penSize, penColor, highlighterSize, highlighterColor, highlighterAlpha, eraserSize) {
        when (selectedTool) {
            ToolType.PEN -> Brush(ToolType.PEN, penColor, penSize, 1.0f, penMode)
            ToolType.HIGHLIGHTER -> Brush(ToolType.HIGHLIGHTER, highlighterColor, highlighterSize, highlighterAlpha, PenMode.STANDARD)
            ToolType.ERASER -> Brush(ToolType.ERASER, Color.TRANSPARENT, eraserSize, 1.0f, PenMode.STANDARD)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            rendererRef.value?.release(true)
            rendererRef.value = null
            predictorRef.value = null
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .pointerInteropFilter { event ->
                    // Palm Rejection
                    if (isPalmRejectionEnabled && event.getToolType(0) != MotionEvent.TOOL_TYPE_STYLUS) {
                        return@pointerInteropFilter true // Consume but ignore
                    }

                    val renderer = rendererRef.value ?: return@pointerInteropFilter false
                    val predictor = predictorRef.value
                    
                    predictor?.record(event)

                    // S Pen Side Button handling
                    val isStylusButtonDown = (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
                    val activeTool = if (isStylusButtonDown) ToolType.ERASER else selectedTool
                    
                    val effectiveBrush = if (activeTool == ToolType.ERASER && selectedTool != ToolType.ERASER) {
                        Brush(ToolType.ERASER, Color.TRANSPARENT, 40f)
                    } else {
                        currentBrush
                    }

                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            if (activeTool == ToolType.ERASER) {
                                erasedStrokesInSession.clear()
                                cursorPosition = Offset(event.x, event.y)
                            }
                            
                            val id = strokeManager.startStroke(
                                event.x, event.y, event.eventTime, 
                                effectiveBrush, event.pressure, 
                                event.getAxisValue(MotionEvent.AXIS_TILT)
                            )
                            inProgressStrokeId = id
                            renderer.renderFrontBufferedLayer(id)
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            inProgressStrokeId?.let { id ->
                                strokeManager.addToStroke(id, event)
                                
                                if (activeTool == ToolType.ERASER) {
                                    cursorPosition = Offset(event.x, event.y)
                                    val toErase = strokeManager.pickStrokes(event.x, event.y, effectiveBrush.size, drawingData.strokes)
                                    if (toErase.isNotEmpty()) {
                                        synchronized(drawingData.lock) {
                                            toErase.forEach {
                                                drawingData.strokes.remove(it)
                                                if (!erasedStrokesInSession.any { s -> s.id == it.id }) {
                                                    erasedStrokesInSession.add(it)
                                                }
                                            }
                                        }
                                        renderer.renderMultiBufferedLayer(emptyList())
                                    }
                                }
                                renderer.renderFrontBufferedLayer(id)
                            }
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            inProgressStrokeId?.let { id ->
                                val finishedStroke = strokeManager.finishStroke(id, event)
                                synchronized(drawingData.lock) {
                                    if (activeTool == ToolType.ERASER) {
                                        if (erasedStrokesInSession.isNotEmpty()) {
                                            drawingData.undoStack.add(com.lavacrafter.lavanote.data.HistoryAction.RemoveStrokes(erasedStrokesInSession.toList()))
                                            drawingData.redoStack.clear()
                                        }
                                    } else if (finishedStroke != null) {
                                        drawingData.strokes.add(finishedStroke)
                                        drawingData.undoStack.add(com.lavacrafter.lavanote.data.HistoryAction.AddStroke(finishedStroke))
                                        drawingData.redoStack.clear()
                                    }
                                }
                                renderer.commit()
                            }
                            inProgressStrokeId = null
                            cursorPosition = null
                            true
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            inProgressStrokeId?.let { id -> strokeManager.cancelStroke(id) }
                            inProgressStrokeId = null
                            cursorPosition = null
                            renderer.renderMultiBufferedLayer(emptyList()) 
                            true
                        }
                        else -> false
                    }
                },
            factory = { context ->
                SurfaceView(context).apply {
                    predictorRef.value = MotionEventPredictor.newInstance(this)
                    setZOrderOnTop(false) 
                    holder.setFormat(PixelFormat.TRANSLUCENT)
                    
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        this.requestUnbufferedDispatch(InputDevice.SOURCE_STYLUS)
                    }

                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                try {
                                    holder.surface.setFrameRate(120f, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, Surface.CHANGE_FRAME_RATE_ALWAYS)
                                } catch (e: Exception) {}
                            }
                        }
                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                systemGestureExclusionRects = listOf(Rect(0, 0, width, height))
                            }
                        }
                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            rendererRef.value?.release(true)
                            rendererRef.value = null
                            predictorRef.value = null
                        }
                    })

                    val callbacks = object : CanvasFrontBufferedRenderer.Callback<Int> {
                        override fun onDrawFrontBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, param: Int) {
                            val stroke = strokeManager.getInProgressStroke(param)
                            val predictor = predictorRef.value
                            if (stroke != null) {
                                strokeManager.drawInProgressStroke(canvas, stroke)
                                if (predictor != null && stroke.brush.toolType != ToolType.ERASER) {
                                    strokeManager.drawPrediction(canvas, param, predictor)
                                }
                            }
                        }

                        override fun onDrawMultiBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, params: Collection<Int>) {
                            canvas.drawColor(Color.parseColor("#FCFCFC"))
                            synchronized(drawingData.lock) {
                                drawingData.strokes.forEach { strokeManager.drawStroke(canvas, it) }
                            }
                        }
                    }
                    rendererRef.value = CanvasFrontBufferedRenderer(this, callbacks)
                }
            }
        )

        // Eraser Cursor Overlay
        if (selectedTool == ToolType.ERASER && cursorPosition != null) {
            ComposeCanvas(modifier = Modifier.fillMaxSize()) {
                cursorPosition?.let { pos ->
                    drawCircle(
                        color = androidx.compose.ui.graphics.Color.Gray,
                        radius = eraserSize,
                        center = pos,
                        style = ComposeStroke(width = 2f)
                    )
                }
            }
        }

        // Top Toolbar
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(ComposeColor(0xFF333333))
                .padding(vertical = 4.dp, horizontal = 16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ToolButton("Pen", Icons.Default.Edit, selectedTool == ToolType.PEN) {
                        if (selectedTool == ToolType.PEN) showSettingsPopup = !showSettingsPopup
                        else { selectedTool = ToolType.PEN; showSettingsPopup = false }
                    }
                    ToolButton("Highlighter", Icons.Default.Brush, selectedTool == ToolType.HIGHLIGHTER) {
                        if (selectedTool == ToolType.HIGHLIGHTER) showSettingsPopup = !showSettingsPopup
                        else { selectedTool = ToolType.HIGHLIGHTER; showSettingsPopup = false }
                    }
                    ToolButton("Eraser", Icons.Default.Backspace, selectedTool == ToolType.ERASER) {
                        if (selectedTool == ToolType.ERASER) showSettingsPopup = !showSettingsPopup
                        else { selectedTool = ToolType.ERASER; showSettingsPopup = false }
                    }
                    
                    // Palm Rejection Toggle
                    IconButton(onClick = { isPalmRejectionEnabled = !isPalmRejectionEnabled }) {
                        Icon(
                            imageVector = if (isPalmRejectionEnabled) Icons.Default.PanTool else Icons.Default.PanTool,
                            contentDescription = "Palm Rejection",
                            tint = if (isPalmRejectionEnabled) ComposeColor.Green else ComposeColor.White
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconButton(onClick = {
                        synchronized(drawingData.lock) {
                            if (drawingData.undoStack.isNotEmpty()) {
                                val action = drawingData.undoStack.removeAt(drawingData.undoStack.size - 1)
                                drawingData.redoStack.add(action)
                                when (action) {
                                    is com.lavacrafter.lavanote.data.HistoryAction.AddStroke -> drawingData.strokes.remove(action.stroke)
                                    is com.lavacrafter.lavanote.data.HistoryAction.RemoveStrokes -> drawingData.strokes.addAll(action.strokes)
                                }
                            }
                        }
                        rendererRef.value?.renderMultiBufferedLayer(emptyList())
                    }) {
                        Icon(Icons.AutoMirrored.Filled.Undo, "Undo", tint = ComposeColor.White)
                    }
                    IconButton(onClick = {
                        synchronized(drawingData.lock) {
                            if (drawingData.redoStack.isNotEmpty()) {
                                val action = drawingData.redoStack.removeAt(drawingData.redoStack.size - 1)
                                drawingData.undoStack.add(action)
                                when (action) {
                                    is com.lavacrafter.lavanote.data.HistoryAction.AddStroke -> drawingData.strokes.add(action.stroke)
                                    is com.lavacrafter.lavanote.data.HistoryAction.RemoveStrokes -> drawingData.strokes.removeAll(action.strokes)
                                }
                            }
                        }
                        rendererRef.value?.renderMultiBufferedLayer(emptyList())
                    }) {
                        Icon(Icons.AutoMirrored.Filled.Redo, "Redo", tint = ComposeColor.White)
                    }
                }
            }
        }

        // Settings Popup
        if (showSettingsPopup) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ComposeColor.Black.copy(alpha = 0.1f))
                    .clickable { showSettingsPopup = false }
            ) {
                Card(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 60.dp)
                        .width(300.dp)
                        .clickable(enabled = false) { },
                    colors = CardDefaults.cardColors(containerColor = ComposeColor(0xFF444444))
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = when(selectedTool) {
                                ToolType.PEN -> "Pen Settings"
                                ToolType.HIGHLIGHTER -> "Highlighter Settings"
                                ToolType.ERASER -> "Eraser Settings"
                            },
                            color = ComposeColor.White,
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        
                        when (selectedTool) {
                            ToolType.PEN -> {
                                Text("Mode: ${if (penMode == PenMode.STANDARD) "Pressure" else "Ballpoint"}", color = ComposeColor.White)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("Standard", color = ComposeColor.White, fontSize = 12.sp)
                                    Switch(checked = penMode == PenMode.BALLPOINT, onCheckedChange = { penMode = if (it) PenMode.BALLPOINT else PenMode.STANDARD })
                                    Text("Ballpoint", color = ComposeColor.White, fontSize = 12.sp)
                                }
                                Text("Size: ${penSize.toInt()}", color = ComposeColor.White)
                                Slider(value = penSize, onValueChange = { penSize = it }, valueRange = 1f..50f)
                            }
                            ToolType.HIGHLIGHTER -> {
                                Text("Size: ${highlighterSize.toInt()}", color = ComposeColor.White)
                                Slider(value = highlighterSize, onValueChange = { highlighterSize = it }, valueRange = 10f..100f)
                                Text("Opacity: ${(highlighterAlpha * 100).toInt()}%", color = ComposeColor.White)
                                Slider(value = highlighterAlpha, onValueChange = { highlighterAlpha = it }, valueRange = 0.1f..1.0f)
                            }
                            ToolType.ERASER -> {
                                Text("Size: ${eraserSize.toInt()}", color = ComposeColor.White)
                                Slider(value = eraserSize, onValueChange = { eraserSize = it }, valueRange = 10f..200f)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ToolButton(name: String, icon: androidx.compose.ui.graphics.vector.ImageVector, isSelected: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(
            imageVector = icon,
            contentDescription = name,
            tint = if (isSelected) ComposeColor.Yellow else ComposeColor.White
        )
    }
}

                    IconButton(onClick = {
                        synchronized(drawingData.lock) {
                            if (drawingData.redoStack.isNotEmpty()) {
                                val action = drawingData.redoStack.removeAt(drawingData.redoStack.size - 1)
                                drawingData.undoStack.add(action)
                                when (action) {
                                    is com.lavacrafter.lavanote.data.HistoryAction.AddStroke -> {
                                        drawingData.strokes.add(action.stroke)
                                    }
                                    is com.lavacrafter.lavanote.data.HistoryAction.RemoveStrokes -> {
                                        drawingData.strokes.removeAll(action.strokes)
                                    }
                                }
                            }
                        }
                        rendererRef.value?.renderMultiBufferedLayer(emptyList())
                    }) {
                        Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "重做", tint = ComposeColor.White)
                    }
                }
            }
        }
    }
}

enum class Tool { PEN, HIGHLIGHTER, ERASER, SELECTOR, SHAPE }
data class ToolItem(val name: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val type: Tool)