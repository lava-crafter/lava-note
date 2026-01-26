package com.lavacrafter.lavanote

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Rect
import android.os.Build
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Backspace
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.PopupProperties
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer
import androidx.ink.geometry.ImmutableBox
import androidx.ink.geometry.ImmutableVec
import androidx.ink.geometry.Intersection.intersects
import androidx.ink.geometry.AffineTransform
import androidx.ink.geometry.ImmutableAffineTransform
import androidx.ink.brush.InputToolType
import com.lavacrafter.lavanote.data.DrawingData
import com.lavacrafter.lavanote.data.HistoryAction
import com.lavacrafter.lavanote.manager.StrokeManager
import com.lavacrafter.lavanote.manager.InProgressStrokeData
import com.lavacrafter.lavanote.model.Brush
import com.lavacrafter.lavanote.model.PenMode
import com.lavacrafter.lavanote.model.ToolType
import kotlin.math.roundToInt

@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class)
private fun eraseStrokesAt(x: Float, y: Float, radius: Float, drawingData: DrawingData) {
    synchronized(drawingData.lock) {
        // 使用 ImmutableBox 近似圆形选择区域
        val selectionBox = ImmutableBox.fromCenterAndDimensions(ImmutableVec(x, y), radius * 2, radius * 2)
        val iterator = drawingData.strokes.iterator()
        val removedStrokes = mutableListOf<com.lavacrafter.lavanote.manager.Stroke>()
        while (iterator.hasNext()) {
            val stroke = iterator.next()
            // 使用 Jetpack Ink SDK 的几何相交检测: 笔画网格(shape)与盒子的相交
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
fun CanvasScreen(
    drawingData: DrawingData,
    strokeManager: StrokeManager
) {
    val context = LocalContext.current
    var inProgressStrokeId by remember { mutableStateOf<Int?>(null) }
    val rendererRef = remember { mutableStateOf<CanvasFrontBufferedRenderer<Int>?>(null) }
    
    // UI 状态
    var selectedToolType by remember { mutableStateOf(ToolType.PEN) }
    var palmRejectionEnabled by remember { mutableStateOf(true) }
    
    // 工具设置状态
    var penColor by remember { mutableStateOf(ComposeColor.Black) }
    var penSize by remember { mutableStateOf(5f) }
    var penMode by remember { mutableStateOf(PenMode.FOUNTAIN_PEN) } 
    
    var highlighterColor by remember { mutableStateOf(ComposeColor.Yellow) }
    var highlighterSize by remember { mutableStateOf(30f) }
    var highlighterAlpha by remember { mutableStateOf(0.4f) }
    
    var eraserSize by remember { mutableStateOf(40f) }
    
    // 橡皮擦光标状态 (使用 Compose 绘制，避免 Buffer 残留)
    var cursorPosition by remember { mutableStateOf<Offset?>(null) }
    var isEraserActive by remember { mutableStateOf(false) }

    // 下拉菜单状态
    var activeMenuTool by remember { mutableStateOf<ToolType?>(null) }

    // 生命周期管理：释放 Renderer
    DisposableEffect(Unit) {
        onDispose {
            rendererRef.value?.release(true)
            rendererRef.value = null
        }
    }

    // 根据状态构建当前画笔
    val currentBrush = remember(selectedToolType, penColor, penSize, penMode, highlighterColor, highlighterSize, highlighterAlpha, eraserSize) {
        when (selectedToolType) {
            ToolType.PEN -> Brush(
                type = ToolType.PEN,
                color = penColor.toArgb(),
                size = penSize,
                penMode = penMode
            )
            ToolType.HIGHLIGHTER -> Brush(
                type = ToolType.HIGHLIGHTER,
                color = highlighterColor.copy(alpha = highlighterAlpha).toArgb(),
                size = highlighterSize,
                penMode = PenMode.FIXED
            )
            ToolType.ERASER -> Brush(
                type = ToolType.ERASER,
                color = android.graphics.Color.WHITE, 
                size = eraserSize,
                penMode = PenMode.FIXED
            )
            else -> Brush.createDefault()
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(ComposeColor(0xFFFCFCFC))) {
        // 1. Android SurfaceView 层 (核心绘图)
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .pointerInteropFilter { event ->
                    val renderer = rendererRef.value ?: return@pointerInteropFilter false
                    
                    // 防误触逻辑
                    val isStylus = event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS
                    if (palmRejectionEnabled && !isStylus) {
                        return@pointerInteropFilter false
                    }

                    // 橡皮擦光标位置更新
                    if (selectedToolType == ToolType.ERASER) {
                        when (event.actionMasked) {
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                cursorPosition = null
                                isEraserActive = false
                            }
                            else -> {
                                cursorPosition = Offset(event.x, event.y)
                                isEraserActive = true
                            }
                        }
                    } else {
                        cursorPosition = null
                        isEraserActive = false
                    }

                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            if (selectedToolType == ToolType.ERASER) {
                                eraseStrokesAt(event.x, event.y, eraserSize / 2, drawingData)
                                renderer.renderMultiBufferedLayer(emptyList())
                                true
                            } else {
                                val toolType = when (event.getToolType(0)) {
                                    MotionEvent.TOOL_TYPE_STYLUS -> InputToolType.STYLUS
                                    MotionEvent.TOOL_TYPE_MOUSE -> InputToolType.MOUSE
                                    MotionEvent.TOOL_TYPE_FINGER -> InputToolType.TOUCH
                                    else -> InputToolType.UNKNOWN
                                }
                                val id = strokeManager.startStroke(
                                    x = event.x, y = event.y, 
                                    eventTime = event.eventTime, 
                                    brush = currentBrush,
                                    pressure = event.pressure,
                                    tilt = event.getAxisValue(MotionEvent.AXIS_TILT),
                                    toolType = toolType
                                )
                                inProgressStrokeId = id
                                renderer.renderFrontBufferedLayer(id)
                                true
                            }
                        }
                        MotionEvent.ACTION_MOVE -> {
                            if (selectedToolType == ToolType.ERASER) {
                                eraseStrokesAt(event.x, event.y, eraserSize / 2, drawingData)
                                renderer.renderMultiBufferedLayer(emptyList())
                                true
                            } else {
                                inProgressStrokeId?.let { id ->
                                    strokeManager.addToStroke(id, event)
                                    renderer.renderFrontBufferedLayer(id)
                                }
                                true
                            }
                        }
                        MotionEvent.ACTION_UP -> {
                            inProgressStrokeId?.let { id ->
                                val finishedStroke = strokeManager.finishStroke(id, event)
                                if (finishedStroke != null) {
                                    synchronized(drawingData.lock) {
                                        drawingData.strokes.add(finishedStroke)
                                        drawingData.undoStack.add(HistoryAction.AddStroke(finishedStroke))
                                        drawingData.redoStack.clear()
                                    }
                                }
                                
                                // === 关键修复：消除预测轨迹残留 (Ghosting) ===
                                // 1. 提交前台缓冲到持久层
                                renderer.commit()
                                // 2. 强制请求重绘持久层。这会触发 Surface 的整体更新，
                                // 清除因时序问题可能残留在屏幕上的 FrontBuffer 内容
                                renderer.renderMultiBufferedLayer(emptyList())
                            }
                            inProgressStrokeId = null
                            true
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            inProgressStrokeId?.let { id -> strokeManager.cancelStroke(id) }
                            inProgressStrokeId = null
                            // Cancel 时也强制刷新，确保干净
                            renderer.renderMultiBufferedLayer(emptyList()) 
                            true
                        }
                        else -> false
                    }
                },
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    setZOrderOnTop(false) 
                    holder.setFormat(PixelFormat.TRANSLUCENT)
                    
                    // 低延迟分发
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        requestUnbufferedDispatch(InputDevice.SOURCE_STYLUS)
                    }

                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            // 强制 120Hz 刷新率
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                try {
                                    holder.surface.setFrameRate(120f, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, Surface.CHANGE_FRAME_RATE_ALWAYS)
                                } catch (_: Exception) {}
                            }
                        }
                        override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, height: Int) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                systemGestureExclusionRects = listOf(Rect(0, 0, w, height))
                            }
                        }
                        override fun surfaceDestroyed(h: SurfaceHolder) {
                            rendererRef.value?.release(true)
                            rendererRef.value = null
                        }
                    })

                    val callbacks = object : CanvasFrontBufferedRenderer.Callback<Int> {
                        override fun onDrawFrontBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, param: Int) {
                            // ！！！关键修复：每次绘制前台缓冲前先清除之前的内容 ！！！
                            // 否则之前的绘制会残留在前台缓冲区，导致笔迹重叠、变粗、出现“多边形”感
                            canvas.drawColor(android.graphics.Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                            
                            val strokeData = strokeManager.getInProgressStroke(param)
                            if (strokeData != null) {
                                strokeManager.drawStroke(canvas, strokeData)
                            }
                        }

                        override fun onDrawMultiBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, params: Collection<Int>) {
                            // 清屏 (使用白色背景)
                            canvas.drawColor(android.graphics.Color.parseColor("#FCFCFC"), PorterDuff.Mode.SRC)
                            
                            synchronized(drawingData.lock) {
                                drawingData.strokes.forEach { stroke ->
                                    // 直接使用 SDK 的渲染器绘制所有历史笔迹
                                    strokeManager.drawStroke(canvas, stroke)
                                }
                            }
                        }
                    }
                    rendererRef.value = CanvasFrontBufferedRenderer(this, callbacks)
                }
            }
        )

        // 2. 橡皮擦光标层 (Compose Canvas)
        // 这一层覆盖在 SurfaceView 上，专门画光标，避免光标被“画”进绘图缓冲区导致残留
        if (isEraserActive && cursorPosition != null) {
            ComposeCanvas(modifier = Modifier.fillMaxSize()) {
                val pos = cursorPosition!!
                // 画一个外圈黑内圈白的圆，保证在任何背景下可见
                drawCircle(
                    color = ComposeColor.White.copy(alpha = 0.5f),
                    radius = eraserSize / 2, 
                    center = pos,
                )
                drawCircle(
                    color = ComposeColor.Black,
                    radius = eraserSize / 2, 
                    center = pos,
                    style = ComposeStroke(width = 1.dp.toPx())
                )
            }
        }

        // 3. 顶部工具栏
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(60.dp) 
                .background(ComposeColor(0xFF333333))
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // --- 工具组 ---
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // 钢笔
                    ToolButtonWithMenu(
                        icon = Icons.Default.Edit,
                        isSelected = selectedToolType == ToolType.PEN,
                        onClick = { 
                            if (selectedToolType == ToolType.PEN) activeMenuTool = ToolType.PEN 
                            selectedToolType = ToolType.PEN 
                        },
                        showMenu = activeMenuTool == ToolType.PEN,
                        onDismissMenu = { activeMenuTool = null }
                    ) {
                        Column(modifier = Modifier.width(200.dp).padding(16.dp)) {
                            Text("钢笔设置", style = MaterialTheme.typography.titleSmall)
                            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                            
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("模式: ", fontSize = 12.sp)
                                Spacer(modifier = Modifier.weight(1f))
                                TextButton(onClick = { penMode = if(penMode == PenMode.FOUNTAIN_PEN) PenMode.BALLPOINT_PEN else PenMode.FOUNTAIN_PEN }) {
                                    Text(if (penMode == PenMode.FOUNTAIN_PEN) "钢笔 (压感)" else "圆珠笔 (速度)")
                                }
                            }
                            
                            Text("颜色", fontSize = 12.sp, modifier = Modifier.padding(top=8.dp))
                            Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) {
                                val colors = listOf(ComposeColor.Black, ComposeColor.Red, ComposeColor.Blue, ComposeColor(0xFF006400))
                                colors.forEach { c ->
                                    Box(modifier = Modifier
                                        .size(24.dp)
                                        .background(c, CircleShape)
                                        .clickable { penColor = c }
                                        .then(if(penColor == c) Modifier.background(ComposeColor.White.copy(alpha=0.3f), CircleShape) else Modifier)
                                    )
                                }
                            }

                            Text("粗细: ${penSize.toInt()}", fontSize = 12.sp, modifier = Modifier.padding(top=8.dp))
                            Slider(value = penSize, onValueChange = { penSize = it }, valueRange = 1f..30f)
                        }
                    }

                    // 记号笔
                    ToolButtonWithMenu(
                        icon = Icons.Default.Brush,
                        isSelected = selectedToolType == ToolType.HIGHLIGHTER,
                        onClick = { 
                            if (selectedToolType == ToolType.HIGHLIGHTER) activeMenuTool = ToolType.HIGHLIGHTER
                            selectedToolType = ToolType.HIGHLIGHTER 
                        },
                        showMenu = activeMenuTool == ToolType.HIGHLIGHTER,
                        onDismissMenu = { activeMenuTool = null }
                    ) {
                        Column(modifier = Modifier.width(200.dp).padding(16.dp)) {
                            Text("记号笔设置", style = MaterialTheme.typography.titleSmall)
                            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                            
                            Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) {
                                val colors = listOf(ComposeColor.Yellow, ComposeColor.Green, ComposeColor.Cyan, ComposeColor.Magenta)
                                colors.forEach { c ->
                                    Box(modifier = Modifier.size(24.dp).background(c.copy(alpha=0.5f), CircleShape).clickable { highlighterColor = c })
                                }
                            }

                            Text("不透明度: ${(highlighterAlpha*100).toInt()}%", fontSize = 12.sp)
                            Slider(value = highlighterAlpha, onValueChange = { highlighterAlpha = it }, valueRange = 0.1f..1f)

                            Text("粗细: ${highlighterSize.toInt()}", fontSize = 12.sp)
                            Slider(value = highlighterSize, onValueChange = { highlighterSize = it }, valueRange = 10f..80f)
                        }
                    }

                    // 橡皮擦
                    ToolButtonWithMenu(
                        icon = Icons.Default.Backspace,
                        isSelected = selectedToolType == ToolType.ERASER,
                        onClick = { 
                            if (selectedToolType == ToolType.ERASER) activeMenuTool = ToolType.ERASER
                            selectedToolType = ToolType.ERASER 
                        },
                        showMenu = activeMenuTool == ToolType.ERASER,
                        onDismissMenu = { activeMenuTool = null }
                    ) {
                         Column(modifier = Modifier.width(200.dp).padding(16.dp)) {
                             Text("橡皮擦设置", style = MaterialTheme.typography.titleSmall)
                             HorizontalDivider()
                             Text("大小: ${eraserSize.toInt()}", fontSize = 12.sp, modifier = Modifier.padding(top=8.dp))
                             Slider(value = eraserSize, onValueChange = { eraserSize = it }, valueRange = 10f..100f)
                             Text("仅笔画清除模式", fontSize = 10.sp, color = ComposeColor.Gray)
                         }
                    }

                    // 防误触开关
                    IconButton(onClick = { palmRejectionEnabled = !palmRejectionEnabled }) {
                        Icon(
                            imageVector = if (palmRejectionEnabled) Icons.Default.DoNotTouch else Icons.Default.Fingerprint,
                            contentDescription = "Palm Rejection",
                            tint = if (palmRejectionEnabled) ComposeColor.Green else ComposeColor.Gray
                        )
                    }
                }

                // --- 操作组 (撤销/重做) ---
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconButton(onClick = {
                        synchronized(drawingData.lock) {
                            if (drawingData.undoStack.isNotEmpty()) {
                                val action = drawingData.undoStack.removeAt(drawingData.undoStack.size - 1)
                                when (action) {
                                    is com.lavacrafter.lavanote.data.HistoryAction.AddStroke -> {
                                        drawingData.strokes.remove(action.stroke)
                                    }
                                    is com.lavacrafter.lavanote.data.HistoryAction.RemoveStrokes -> {
                                        drawingData.strokes.addAll(action.strokes)
                                    }
                                }
                                drawingData.redoStack.add(action)
                            }
                        }
                        rendererRef.value?.renderMultiBufferedLayer(emptyList())
                    }) {
                        Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo", tint = ComposeColor.White)
                    }

                    IconButton(onClick = {
                        synchronized(drawingData.lock) {
                            if (drawingData.redoStack.isNotEmpty()) {
                                val action = drawingData.redoStack.removeAt(drawingData.redoStack.size - 1)
                                when (action) {
                                    is com.lavacrafter.lavanote.data.HistoryAction.AddStroke -> {
                                        drawingData.strokes.add(action.stroke)
                                    }
                                    is com.lavacrafter.lavanote.data.HistoryAction.RemoveStrokes -> {
                                        drawingData.strokes.removeAll(action.strokes)
                                    }
                                }
                                drawingData.undoStack.add(action)
                            }
                        }
                        rendererRef.value?.renderMultiBufferedLayer(emptyList())
                    }) {
                        Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo", tint = ComposeColor.White)
                    }
                }
            }
        }
    }
}

@Composable
fun ToolButtonWithMenu(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    isSelected: Boolean,
    onClick: () -> Unit,
    showMenu: Boolean,
    onDismissMenu: () -> Unit,
    menuContent: @Composable ColumnScope.() -> Unit
) {
    Box {
        IconButton(onClick = onClick) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (isSelected) ComposeColor.Yellow else ComposeColor.White
            )
        }
        DropdownMenu(
            expanded = showMenu,
            onDismissRequest = onDismissMenu,
            offset = DpOffset(0.dp, 10.dp),
            properties = PopupProperties(focusable = true)
        ) {
            menuContent()
        }
    }
}