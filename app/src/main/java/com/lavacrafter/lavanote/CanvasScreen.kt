package com.lavacrafter.lavanote

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.os.Build
import android.util.Log
import android.view.MotionEvent
import android.view.Surface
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer
import androidx.input.motionprediction.MotionEventPredictor
import androidx.ink.strokes.InProgressStroke
import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.StrokeInputBatch
import androidx.ink.strokes.ImmutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import androidx.ink.brush.Brush
import androidx.ink.brush.StockBrushes
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.geometry.AffineTransform
import androidx.ink.nativeloader.NativeLoader
import androidx.annotation.ColorInt
import kotlinx.coroutines.delay

private const val TAG = "LavaCanvas"

// --- Enum for UI State ---
enum class BrushType { FOUNTAIN_PEN, BALLPOINT, HIGHLIGHTER, MARKER, ERASER }

// --- Data Model ---
class DrawingData {
    val lock = Any()

    // Status
    var isStylusOnly = false

    // androidx.ink Data Model
    var inProgressStroke: InProgressStroke? = null
    val undoStack = mutableListOf<Stroke>()
    val redoStack = mutableListOf<Stroke>()

    // Current Brush
    var brush: Brush = Brush.builder()
        .setFamily(StockBrushes.pressurePenV1)
        .setColorIntArgb(Color.parseColor("#001052"))
        .setSize(5f)
        .setEpsilon(0.1f)
        .build()
}

// Simple parameter class for Renderer
data class RenderParams(val x: Float, val y: Float)

@Composable
fun CanvasScreen() {
    val drawingData = remember { DrawingData() }
    val currentTool = remember { mutableStateOf(BrushType.FOUNTAIN_PEN) }
    val toolBeforeButton = remember { mutableStateOf<BrushType?>(null) }
    
    val activity = LocalContext.current as? Activity
    DisposableEffect(activity) {
        val window = activity?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    val rendererRef = remember { mutableStateOf<CanvasFrontBufferedRenderer<RenderParams>?>(null) }
    val predictorRef = remember { mutableStateOf<MotionEventPredictor?>(null) }
    val strokeToViewTransform = remember { Matrix() }

    val context = LocalContext.current
    val maxFrameRate = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.display?.supportedModes?.maxByOrNull { it.refreshRate }?.refreshRate ?: 120f
        } else {
            60f
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ComposeColor(0xFFE7E7E9))
    ) {
        AndroidView(
            factory = { context ->
                SurfaceView(context).apply {
                    setZOrderOnTop(true)
                    setBackgroundColor(Color.WHITE)
                    holder.setFormat(PixelFormat.TRANSPARENT)

                    predictorRef.value = MotionEventPredictor.newInstance(this)

                    val callback = object : CanvasFrontBufferedRenderer.Callback<RenderParams> {
                        
                        override fun onDrawFrontBufferedLayer(
                            canvas: Canvas,
                            bufferWidth: Int,
                            bufferHeight: Int,
                            param: RenderParams
                        ) {
                            // CRITICAL: Clear the layer
                            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                            
                            synchronized(drawingData.lock) {
                                drawingData.inProgressStroke?.let { stroke ->
                                    val renderer = CanvasStrokeRenderer.create()
                                    renderer.draw(canvas, stroke, strokeToViewTransform)
                                }
                            }
                        }

                        override fun onDrawMultiBufferedLayer(
                            canvas: Canvas,
                            bufferWidth: Int,
                            bufferHeight: Int,
                            params: Collection<RenderParams>
                        ) {
                            // Clear with background color
                            canvas.drawColor(Color.WHITE)
                            
                            synchronized(drawingData.lock) {
                                val renderer = CanvasStrokeRenderer.create()
                                for (stroke in drawingData.undoStack) {
                                    renderer.draw(canvas, stroke, strokeToViewTransform)
                                }
                            }
                        }
                    }

                    val renderer = CanvasFrontBufferedRenderer(this, callback)
                    rendererRef.value = renderer

                    setOnTouchListener { v, event ->
                        val currentRenderer = rendererRef.value ?: return@setOnTouchListener false
                        
                        val toolType = event.getToolType(0)
                        if (toolType == 3) return@setOnTouchListener true // Palm rejection
                        if (drawingData.isStylusOnly && toolType == MotionEvent.TOOL_TYPE_FINGER) return@setOnTouchListener true

                        predictorRef.value?.record(event)

                        // S-Pen Side Button Logic
                        val isSideButtonDown = (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
                        if (isSideButtonDown && currentTool.value != BrushType.ERASER) {
                            toolBeforeButton.value = currentTool.value
                            currentTool.value = BrushType.ERASER
                        } else if (!isSideButtonDown && toolBeforeButton.value != null) {
                            currentTool.value = toolBeforeButton.value!!
                            toolBeforeButton.value = null
                        }

                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    (v as? SurfaceView)?.holder?.surface?.setFrameRate(maxFrameRate, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                                }
                                
                                synchronized(drawingData.lock) {
                                    if (currentTool.value != BrushType.ERASER) {
                                        val inProgress = InProgressStroke()
                                        inProgress.start(drawingData.brush)
                                        drawingData.inProgressStroke = inProgress
                                        
                                        val orientation = event.getAxisValue(MotionEvent.AXIS_ORIENTATION)
                                        val normalizedOrientation = if (orientation < 0) {
                                            orientation + (2 * Math.PI).toFloat()
                                        } else {
                                            orientation
                                        }
                                        
                                        val batch = MutableStrokeInputBatch()
                                        batch.addOrThrow(
                                            type = if (event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) InputToolType.STYLUS else InputToolType.TOUCH,
                                            x = event.x,
                                            y = event.y,
                                            elapsedTimeMillis = event.eventTime,
                                            pressure = event.pressure,
                                            tiltRadians = event.getAxisValue(MotionEvent.AXIS_TILT),
                                            orientationRadians = normalizedOrientation
                                        )
                                        inProgress.enqueueInputs(batch, ImmutableStrokeInputBatch.EMPTY)
                                    }
                                }
                                currentRenderer.renderFrontBufferedLayer(RenderParams(event.x, event.y))
                            }
                            
                            MotionEvent.ACTION_MOVE -> {
                                synchronized(drawingData.lock) {
                                    val inProgress = drawingData.inProgressStroke
                                    if (inProgress != null && currentTool.value != BrushType.ERASER) {
                                        val batch = MutableStrokeInputBatch()
                                        for (i in 0 until event.historySize) {
                                            val hOrientation = event.getHistoricalAxisValue(MotionEvent.AXIS_ORIENTATION, i)
                                            val hNormalized = if (hOrientation < 0) {
                                                hOrientation + (2 * Math.PI).toFloat()
                                            } else {
                                                hOrientation
                                            }
                                            batch.addOrThrow(
                                                type = if (event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) InputToolType.STYLUS else InputToolType.TOUCH,
                                                x = event.getHistoricalX(i),
                                                y = event.getHistoricalY(i),
                                                elapsedTimeMillis = event.getHistoricalEventTime(i),
                                                pressure = event.getHistoricalPressure(i),
                                                tiltRadians = event.getHistoricalAxisValue(MotionEvent.AXIS_TILT, i),
                                                orientationRadians = hNormalized
                                            )
                                        }
                                        val mOrientation = event.getAxisValue(MotionEvent.AXIS_ORIENTATION)
                                        val mNormalized = if (mOrientation < 0) {
                                            mOrientation + (2 * Math.PI).toFloat()
                                        } else {
                                            mOrientation
                                        }
                                        batch.addOrThrow(
                                            type = if (event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) InputToolType.STYLUS else InputToolType.TOUCH,
                                            x = event.x,
                                            y = event.y,
                                            elapsedTimeMillis = event.eventTime,
                                            pressure = event.pressure,
                                            tiltRadians = event.getAxisValue(MotionEvent.AXIS_TILT),
                                            orientationRadians = mNormalized
                                        )
                                        inProgress.enqueueInputs(batch, ImmutableStrokeInputBatch.EMPTY)
                                    }
                                }
                                currentRenderer.renderFrontBufferedLayer(RenderParams(event.x, event.y))
                            }
                            
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    (v as? SurfaceView)?.holder?.surface?.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                                }

                                synchronized(drawingData.lock) {
                                    val inProgress = drawingData.inProgressStroke
                                    if (inProgress != null && currentTool.value != BrushType.ERASER) {
                                        val batch = MutableStrokeInputBatch()
                                        batch.addOrThrow(
                                            type = if (event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) InputToolType.STYLUS else InputToolType.TOUCH,
                                            x = event.x,
                                            y = event.y,
                                            elapsedTimeMillis = event.eventTime,
                                            pressure = event.pressure,
                                            tiltRadians = event.getAxisValue(MotionEvent.AXIS_TILT),
                                            orientationRadians = event.getAxisValue(MotionEvent.AXIS_ORIENTATION)
                                        )
                                        inProgress.enqueueInputs(batch, ImmutableStrokeInputBatch.EMPTY)
                                        
                                        val finalStroke = inProgress.toImmutable()
                                        drawingData.undoStack.add(finalStroke)
                                        drawingData.redoStack.clear()
                                        drawingData.inProgressStroke = null
                                    }
                                }
                                currentRenderer.renderMultiBufferedLayer(listOf(RenderParams(event.x, event.y)))
                            }
                        }
                        true
                    }
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // 顶部工具栏高度：调整为原来的 0.75 倍 (5% -> 3.75%)
        val screenWidthDp = LocalConfiguration.current.screenWidthDp
        val toolbarHeight = (screenWidthDp * 0.0375f).dp
        
        var hoveredToolName by remember { mutableStateOf<String?>(null) }
        var showTooltip by remember { mutableStateOf(false) }

        LaunchedEffect(hoveredToolName) {
            if (hoveredToolName != null) {
                delay(1000)
                showTooltip = true
            } else {
                showTooltip = false
            }
        }

        fun Modifier.toolHover(name: String): Modifier = this
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        when (event.type) {
                            PointerEventType.Enter -> hoveredToolName = name
                            PointerEventType.Exit -> hoveredToolName = null
                        }
                    }
                }
            }

        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(toolbarHeight)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ComposeColor(0xFF252525))
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Fountain Pen
                IconButton(
                    modifier = Modifier.toolHover("Fountain Pen"),
                    onClick = {
                        currentTool.value = BrushType.FOUNTAIN_PEN
                        drawingData.brush = Brush.builder()
                            .setFamily(StockBrushes.pressurePenV1)
                            .setColorIntArgb(Color.parseColor("#001052"))
                            .setSize(5f)
                            .setEpsilon(0.1f)
                            .build()
                    }
                ) {
                    Icon(
                        Icons.Filled.Brush, 
                        contentDescription = "Fountain Pen", 
                        tint = if (currentTool.value == BrushType.FOUNTAIN_PEN) ComposeColor.Cyan else ComposeColor.White
                    )
                }
                // Ballpoint Pen
                IconButton(
                    modifier = Modifier.toolHover("Ballpoint Pen"),
                    onClick = {
                        currentTool.value = BrushType.BALLPOINT
                        drawingData.brush = Brush.builder()
                            .setFamily(StockBrushes.pressurePenV1)
                            .setColorIntArgb(Color.parseColor("#001052"))
                            .setSize(3f)
                            .setEpsilon(0.1f)
                            .build()
                    }
                ) {
                    Icon(
                        Icons.Filled.Edit, 
                        contentDescription = "Ballpoint Pen", 
                        tint = if (currentTool.value == BrushType.BALLPOINT) ComposeColor.Cyan else ComposeColor.White
                    )
                }
                // Highlighter
                IconButton(
                    modifier = Modifier.toolHover("Highlighter"),
                    onClick = {
                        currentTool.value = BrushType.HIGHLIGHTER
                        drawingData.brush = Brush.builder()
                            .setFamily(StockBrushes.markerV1)
                            .setColorIntArgb(Color.parseColor("#FFFF00"))
                            .setSize(40f)
                            .setEpsilon(0.1f)
                            .build()
                    }
                ) {
                    Icon(
                        Icons.Filled.HistoryEdu, 
                        contentDescription = "Highlighter", 
                        tint = if (currentTool.value == BrushType.HIGHLIGHTER) ComposeColor.Cyan else ComposeColor.White
                    )
                }
                // Marker
                IconButton(
                    modifier = Modifier.toolHover("Marker"),
                    onClick = {
                        currentTool.value = BrushType.MARKER
                        drawingData.brush = Brush.builder()
                            .setFamily(StockBrushes.markerV1)
                            .setColorIntArgb(Color.parseColor("#2E7D32"))
                            .setSize(10f)
                            .setEpsilon(0.1f)
                            .build()
                    }
                ) {
                    Icon(
                        Icons.Filled.Brush, 
                        contentDescription = "Marker", 
                        tint = if (currentTool.value == BrushType.MARKER) ComposeColor.Cyan else ComposeColor.White
                    )
                }
                // Eraser
                IconButton(
                    modifier = Modifier.toolHover("Eraser"),
                    onClick = {
                        currentTool.value = BrushType.ERASER
                    }
                ) {
                    Icon(
                        Icons.Filled.Backspace, 
                        contentDescription = "Eraser", 
                        tint = if (currentTool.value == BrushType.ERASER) ComposeColor.Cyan else ComposeColor.White
                    )
                }
                
                // Stylus Only Mode
                IconButton(
                    modifier = Modifier.toolHover("Stylus Only Mode"),
                    onClick = {
                        drawingData.isStylusOnly = !drawingData.isStylusOnly
                    }
                ) {
                    Icon(
                        Icons.Filled.PanTool, 
                        contentDescription = "Stylus Only", 
                        tint = if (drawingData.isStylusOnly) ComposeColor.Green else ComposeColor.White
                    )
                }

                Spacer(modifier = Modifier.weight(1f))
                
                // Undo
                IconButton(
                    modifier = Modifier.toolHover("Undo"),
                    onClick = {
                        synchronized(drawingData.lock) {
                            if (drawingData.undoStack.isNotEmpty()) {
                                drawingData.redoStack.add(drawingData.undoStack.removeAt(drawingData.undoStack.size - 1))
                            }
                        }
                        rendererRef.value?.renderMultiBufferedLayer(emptyList())
                    }
                ) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo", tint = ComposeColor.White)
                }
                // Redo
                IconButton(
                    modifier = Modifier.toolHover("Redo"),
                    onClick = {
                        synchronized(drawingData.lock) {
                            if (drawingData.redoStack.isNotEmpty()) {
                                drawingData.undoStack.add(drawingData.redoStack.removeAt(drawingData.redoStack.size - 1))
                            }
                        }
                        rendererRef.value?.renderMultiBufferedLayer(emptyList())
                    }
                ) {
                    Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo", tint = ComposeColor.White)
                }
            }
            
            // Tooltip
            if (showTooltip && hoveredToolName != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .offset(y = 20.dp)
                        .background(ComposeColor(0xAA000000), shape = androidx.compose.foundation.shape.RoundedCornerShape(4.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = hoveredToolName!!,
                        color = ComposeColor.White,
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
}
