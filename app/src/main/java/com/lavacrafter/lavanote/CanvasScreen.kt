package com.lavacrafter.lavanote

import android.graphics.Color
import android.graphics.PixelFormat
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Build
import android.view.InputDevice
import android.view.MotionEvent
import android.view.SurfaceView
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.DoNotTouch
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.drawscope.Stroke as ComposeStroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.PopupProperties
import androidx.graphics.lowlatency.GLFrontBufferedRenderer
import androidx.graphics.opengl.egl.EGLManager
import androidx.ink.geometry.ImmutableBox
import androidx.ink.geometry.ImmutableVec
import androidx.ink.geometry.Intersection.intersects
import androidx.ink.geometry.AffineTransform
import androidx.ink.brush.InputToolType
import com.lavacrafter.lavanote.data.DrawingData
import com.lavacrafter.lavanote.data.HistoryAction
import com.lavacrafter.lavanote.manager.StrokeManager
import com.lavacrafter.lavanote.manager.Stroke
import com.lavacrafter.lavanote.model.Brush
import com.lavacrafter.lavanote.model.PenMode
import com.lavacrafter.lavanote.model.ToolType
import android.view.Surface
import android.view.SurfaceHolder

@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class)
private fun eraseStrokesAt(x: Float, y: Float, radius: Float, drawingData: DrawingData) {
    synchronized(drawingData.lock) {
        val selectionBox = ImmutableBox.fromCenterAndDimensions(ImmutableVec(x, y), radius * 2, radius * 2)
        val iterator = drawingData.strokes.iterator()
        val removedStrokes = mutableListOf<Stroke>()
        while (iterator.hasNext()) {
            val stroke = iterator.next()
            if (stroke.inkStroke.shape.intersects(selectionBox, AffineTransform.IDENTITY)) {
                iterator.remove()
                removedStrokes.add(stroke)
            }
        }
        if (removedStrokes.isNotEmpty()) {
            drawingData.undoStack.add(HistoryAction.RemoveStrokes(removedStrokes))
            drawingData.redoStack.clear()
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class)
@Composable
fun CanvasScreen(drawingData: DrawingData, strokeManager: StrokeManager) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var inProgressStrokeId by remember { mutableStateOf<Int?>(null) }
    var activePointerId by remember { mutableStateOf(-1) }
    val rendererRef = remember { mutableStateOf<GLFrontBufferedRenderer<Int>?>(null) }
    
    val inkGLRenderer = remember { 
        InkGLRenderer(
            context = context,
            strokeManager = strokeManager,
            drawingData = drawingData,
            onRequestRender = {
                // Request a multi-buffered layer render to refresh the UI (e.g. after bake or undo)
                rendererRef.value?.renderMultiBufferedLayer(emptyList())
            }
        )
    }
    
    var selectedToolType by remember { mutableStateOf(ToolType.PEN) }
    var palmRejectionEnabled by remember { mutableStateOf(true) }
    var penColor by remember { mutableStateOf(ComposeColor.Black) }
    var penSize by remember { mutableStateOf(5f) }
    var penMode by remember { mutableStateOf(PenMode.FOUNTAIN_PEN) } 
    var highlighterColor by remember { mutableStateOf(ComposeColor.Yellow) }
    var highlighterSize by remember { mutableStateOf(30f) }
    var highlighterAlpha by remember { mutableStateOf(0.4f) }
    var eraserSize by remember { mutableStateOf(40f) }
    var cursorPosition by remember { mutableStateOf<Offset?>(null) }
    var isEraserActive by remember { mutableStateOf(false) }
    var activeMenuTool by remember { mutableStateOf<ToolType?>(null) }

    DisposableEffect(Unit) { onDispose { rendererRef.value?.release(true); rendererRef.value = null; inkGLRenderer.release() } }

    val currentBrush = remember(selectedToolType, penColor, penSize, penMode, highlighterColor, highlighterSize, highlighterAlpha, eraserSize) {
        when (selectedToolType) {
            ToolType.PEN -> Brush(ToolType.PEN, penColor.toArgb(), penSize, 1f, penMode)
            ToolType.HIGHLIGHTER -> Brush(ToolType.HIGHLIGHTER, highlighterColor.copy(alpha = highlighterAlpha).toArgb(), highlighterSize, highlighterAlpha, PenMode.FIXED)
            ToolType.ERASER -> Brush(ToolType.ERASER, Color.WHITE, eraserSize, 1f, PenMode.FIXED)
            else -> Brush.createDefault()
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(ComposeColor(0xFFFCFCFC))) {
        AndroidView(
            modifier = Modifier.fillMaxSize().pointerInteropFilter { event ->
                val renderer = rendererRef.value ?: return@pointerInteropFilter false
                
                val actionIndex = event.actionIndex
                val pointerId = event.getPointerId(actionIndex)

                if (palmRejectionEnabled && event.getToolType(actionIndex) != MotionEvent.TOOL_TYPE_STYLUS && event.getToolType(actionIndex) != MotionEvent.TOOL_TYPE_MOUSE) return@pointerInteropFilter false
                
                val isSideButtonPressed = (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
                val effectivelyEraser = selectedToolType == ToolType.ERASER || isSideButtonPressed

                if (effectivelyEraser) {
                    when (event.actionMasked) {
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> { cursorPosition = null; isEraserActive = false }
                        else -> { cursorPosition = Offset(event.x, event.y); isEraserActive = true }
                    }
                } else { cursorPosition = null; isEraserActive = false }

                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                        if (inProgressStrokeId == null) {
                            if (effectivelyEraser) {
                                activePointerId = pointerId
                                eraseStrokesAt(event.getX(actionIndex), event.getY(actionIndex), eraserSize / 2, drawingData)
                                inkGLRenderer.redrawHistoryToFbo(); renderer.renderMultiBufferedLayer(emptyList())
                            } else {
                                activePointerId = pointerId
                                val tt = when (event.getToolType(actionIndex)) { MotionEvent.TOOL_TYPE_STYLUS -> InputToolType.STYLUS; MotionEvent.TOOL_TYPE_FINGER -> InputToolType.TOUCH; else -> InputToolType.UNKNOWN }
                                inProgressStrokeId = strokeManager.startStroke(event.getX(actionIndex), event.getY(actionIndex), event.eventTime, currentBrush, event.getPressure(actionIndex), event.getAxisValue(MotionEvent.AXIS_TILT, actionIndex), tt)
                                renderer.renderFrontBufferedLayer(inProgressStrokeId!!)
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (activePointerId != -1) {
                            val pointerIndex = event.findPointerIndex(activePointerId)
                            if (pointerIndex != -1) {
                                if (effectivelyEraser) {
                                    eraseStrokesAt(event.getX(pointerIndex), event.getY(pointerIndex), eraserSize / 2, drawingData)
                                    inkGLRenderer.redrawHistoryToFbo(); renderer.renderMultiBufferedLayer(emptyList())
                                } else { inProgressStrokeId?.let { strokeManager.addToStroke(it, event, pointerIndex); renderer.renderFrontBufferedLayer(it) } }
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                        if (pointerId == activePointerId) {
                            inProgressStrokeId?.let { id ->
                                val pointerIndex = event.findPointerIndex(activePointerId)
                                val finalIndex = if (pointerIndex != -1) pointerIndex else actionIndex
                                val s = strokeManager.finishStroke(id, event, finalIndex)
                                if (s != null) { synchronized(drawingData.lock) { drawingData.strokes.add(s); drawingData.undoStack.add(HistoryAction.AddStroke(s)); drawingData.redoStack.clear() }; inkGLRenderer.bakeStroke(s) }
                                renderer.commit(); renderer.renderMultiBufferedLayer(emptyList())
                            }
                            inProgressStrokeId = null; activePointerId = -1
                        }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> { 
                        inProgressStrokeId?.let { strokeManager.cancelStroke(it) }
                        inProgressStrokeId = null; activePointerId = -1; renderer.renderMultiBufferedLayer(emptyList()); true 
                    }
                    else -> false
                }
            },
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    setZOrderOnTop(false); holder.setFormat(PixelFormat.TRANSLUCENT)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        requestUnbufferedDispatch(InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        holder.addCallback(object : SurfaceHolder.Callback {
                            override fun surfaceCreated(h: SurfaceHolder) {
                                h.surface.setFrameRate(120f, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
                            }
                            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, h1: Int) {}
                            override fun surfaceDestroyed(h: SurfaceHolder) {
                                inkGLRenderer.release()
                            }
                        })
                    }
                    setOnGenericMotionListener { _, event ->
                        if (event.actionMasked == MotionEvent.ACTION_HOVER_MOVE) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                holder.surface.setFrameRate(120f, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
                            }
                        }
                        false
                    }
                    val callbacks = object : GLFrontBufferedRenderer.Callback<Int> {
                        override fun onDrawFrontBufferedLayer(eglManager: EGLManager, width: Int, height: Int, bufferInfo: androidx.graphics.lowlatency.BufferInfo, transform: FloatArray, param: Int) {
                            inkGLRenderer.ensureInitialized(width, height)
                            GLES20.glViewport(0, 0, width, height); GLES20.glClearColor(0.988f, 0.988f, 0.988f, 1.0f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_STENCIL_BUFFER_BIT); inkGLRenderer.drawLayers(param, transform)
                        }
                        override fun onDrawMultiBufferedLayer(eglManager: EGLManager, width: Int, height: Int, bufferInfo: androidx.graphics.lowlatency.BufferInfo, transform: FloatArray, params: Collection<Int>) {
                            inkGLRenderer.ensureInitialized(width, height)
                            GLES20.glViewport(0, 0, width, height); GLES20.glClearColor(0.988f, 0.988f, 0.988f, 1.0f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_STENCIL_BUFFER_BIT); inkGLRenderer.drawLayers(null, transform)
                        }
                    }
                    rendererRef.value = GLFrontBufferedRenderer(this@apply, callbacks)
                }
            }
        )

        if (isEraserActive && cursorPosition != null) {
            ComposeCanvas(modifier = Modifier.fillMaxSize()) {
                drawCircle(color = ComposeColor.White.copy(alpha = 0.5f), radius = eraserSize / 2, center = cursorPosition!!)
                drawCircle(color = ComposeColor.Black, radius = eraserSize / 2, center = cursorPosition!!, style = ComposeStroke(width = 1.dp.toPx()))
            }
        }

        Box(modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().height(60.dp).background(ComposeColor(0xFF333333)).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ToolButtonWithMenu(icon = Icons.Default.Edit, isSelected = selectedToolType == ToolType.PEN, onClick = { if (selectedToolType == ToolType.PEN) activeMenuTool = ToolType.PEN; selectedToolType = ToolType.PEN }, showMenu = activeMenuTool == ToolType.PEN, onDismissMenu = { activeMenuTool = null }) {
                        Column(modifier = Modifier.width(200.dp).padding(16.dp)) {
                            Text("钢笔设置", style = MaterialTheme.typography.titleSmall)
                            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) { Text("模式: ", fontSize = 12.sp); Spacer(modifier = Modifier.weight(1f)); TextButton(onClick = { penMode = if(penMode == PenMode.FOUNTAIN_PEN) PenMode.BALLPOINT_PEN else PenMode.FOUNTAIN_PEN }) { Text(if (penMode == PenMode.FOUNTAIN_PEN) "钢笔 (压感)" else "圆珠笔 (速度)") } }
                            Text("颜色", fontSize = 12.sp, modifier = Modifier.padding(top=8.dp))
                            Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) { listOf(ComposeColor.Black, ComposeColor.Red, ComposeColor.Blue, ComposeColor(0xFF006400)).forEach { c -> Box(modifier = Modifier.size(24.dp).background(c, CircleShape).clickable { penColor = c }.then(if(penColor == c) Modifier.background(ComposeColor.White.copy(alpha=0.3f), CircleShape) else Modifier)) } }
                            Text("粗细: ${penSize.toInt()}", fontSize = 12.sp, modifier = Modifier.padding(top=8.dp)); Slider(value = penSize, onValueChange = { penSize = it }, valueRange = 1f..30f)
                        }
                    }
                    ToolButtonWithMenu(icon = Icons.Default.Brush, isSelected = selectedToolType == ToolType.HIGHLIGHTER, onClick = { if (selectedToolType == ToolType.HIGHLIGHTER) activeMenuTool = ToolType.HIGHLIGHTER; selectedToolType = ToolType.HIGHLIGHTER }, showMenu = activeMenuTool == ToolType.HIGHLIGHTER, onDismissMenu = { activeMenuTool = null }) {
                        Column(modifier = Modifier.width(200.dp).padding(16.dp)) {
                            Text("记号笔设置", style = MaterialTheme.typography.titleSmall)
                            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                            Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) { listOf(ComposeColor.Yellow, ComposeColor.Green, ComposeColor.Cyan, ComposeColor.Magenta).forEach { c -> Box(modifier = Modifier.size(24.dp).background(c.copy(alpha=0.5f), CircleShape).clickable { highlighterColor = c }) } }
                            Text("不透明度: ${(highlighterAlpha*100).toInt()}%", fontSize = 12.sp); Slider(value = highlighterAlpha, onValueChange = { highlighterAlpha = it }, valueRange = 0.1f..1f)
                            Text("粗细: ${highlighterSize.toInt()}", fontSize = 12.sp); Slider(value = highlighterSize, onValueChange = { highlighterSize = it }, valueRange = 10f..80f)
                        }
                    }
                    ToolButtonWithMenu(icon = Icons.AutoMirrored.Filled.Backspace, isSelected = selectedToolType == ToolType.ERASER, onClick = { if (selectedToolType == ToolType.ERASER) activeMenuTool = ToolType.ERASER; selectedToolType = ToolType.ERASER }, showMenu = activeMenuTool == ToolType.ERASER, onDismissMenu = { activeMenuTool = null }) {
                        Column(modifier = Modifier.width(200.dp).padding(16.dp)) { Text("橡皮擦设置", style = MaterialTheme.typography.titleSmall); HorizontalDivider(); Text("大小: ${eraserSize.toInt()}", fontSize = 12.sp, modifier = Modifier.padding(top=8.dp)); Slider(value = eraserSize, onValueChange = { eraserSize = it }, valueRange = 10f..100f) }
                    }
                    IconButton(onClick = { palmRejectionEnabled = !palmRejectionEnabled }) { Icon(imageVector = if (palmRejectionEnabled) Icons.Default.DoNotTouch else Icons.Default.Fingerprint, contentDescription = "Palm Rejection", tint = if (palmRejectionEnabled) ComposeColor.Green else ComposeColor.Gray) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconButton(onClick = { synchronized(drawingData.lock) { if (drawingData.undoStack.isNotEmpty()) { val action = drawingData.undoStack.removeAt(drawingData.undoStack.size - 1); when (action) { is HistoryAction.AddStroke -> drawingData.strokes.remove(action.stroke); is HistoryAction.RemoveStrokes -> drawingData.strokes.addAll(action.strokes) }; drawingData.redoStack.add(action); inkGLRenderer.redrawHistoryToFbo() } }; rendererRef.value?.renderMultiBufferedLayer(emptyList()) }) { Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo", tint = ComposeColor.White) }
                    IconButton(onClick = { synchronized(drawingData.lock) { if (drawingData.redoStack.isNotEmpty()) { val action = drawingData.redoStack.removeAt(drawingData.redoStack.size - 1); when (action) { is HistoryAction.AddStroke -> drawingData.strokes.add(action.stroke); is HistoryAction.RemoveStrokes -> drawingData.strokes.removeAll(action.strokes) }; drawingData.undoStack.add(action); inkGLRenderer.redrawHistoryToFbo() } }; rendererRef.value?.renderMultiBufferedLayer(emptyList()) }) { Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo", tint = ComposeColor.White) }
                }
            }
        }
    }
}

@Composable
fun ToolButtonWithMenu(icon: androidx.compose.ui.graphics.vector.ImageVector, isSelected: Boolean, onClick: () -> Unit, showMenu: Boolean, onDismissMenu: () -> Unit, menuContent: @Composable ColumnScope.() -> Unit) {
    Box { IconButton(onClick = onClick) { Icon(imageVector = icon, contentDescription = null, tint = if (isSelected) ComposeColor.Yellow else ComposeColor.White) }; DropdownMenu(expanded = showMenu, onDismissRequest = onDismissMenu, offset = DpOffset(0.dp, 10.dp), properties = PopupProperties(focusable = true)) { menuContent() } }
}
