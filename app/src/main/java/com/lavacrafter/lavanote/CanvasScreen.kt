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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

class InkGLRenderer(
    private val strokeManager: StrokeManager,
    private val drawingData: DrawingData
) {
    private var isInitialized = false
    private var lastWidth = -1
    private var lastHeight = -1
    private var quadProgram = 0
    private var quadPositionHandle = 0
    private var quadTexCoordHandle = 0
    private var quadSamplerHandle = 0
    private var quadMatrixHandle = 0

    private var strokeProgram = 0
    private var strokePositionHandle = 0
    private var strokeMatrixHandle = 0
    private var strokeColorHandle = 0

    private var historyFbo: Int = 0
    private var historyTexture: Int = 0
    private var historyStencil: Int = 0
    private var width = 0
    private var height = 0
    private val projectionMatrix = FloatArray(16)
    private val finalMatrix = FloatArray(16)
    
    // Quad vertices are fine for NDC (-1 to 1)
    private val quadVertices: FloatBuffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(floatArrayOf(-1f, 1f, -1f, -1f, 1f, 1f, 1f, -1f)).position(0) }
    // Texture coordinates match standard Top-Down texture reading (0,1 is top left)
    private val quadTexCoords: FloatBuffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(floatArrayOf(0f, 1f, 0f, 0f, 1f, 1f, 1f, 0f)).position(0) }

    fun ensureInitialized(w: Int, h: Int) {
        if (!isInitialized) {
            onSurfaceCreated()
            isInitialized = true
        }
        if (w != lastWidth || h != lastHeight) {
            onSurfaceChanged(w, h)
            lastWidth = w; lastHeight = h
        }
    }

    private fun onSurfaceCreated() {
        quadProgram = createProgram(QUAD_VERTEX_SHADER, QUAD_FRAGMENT_SHADER)
        quadPositionHandle = GLES20.glGetAttribLocation(quadProgram, "aPosition")
        quadTexCoordHandle = GLES20.glGetAttribLocation(quadProgram, "aTexCoord")
        quadSamplerHandle = GLES20.glGetUniformLocation(quadProgram, "uTexture")
        quadMatrixHandle = GLES20.glGetUniformLocation(quadProgram, "uMatrix")

        strokeProgram = createProgram(StrokeManager.STROKE_VERTEX_SHADER, StrokeManager.STROKE_FRAGMENT_SHADER)
        strokePositionHandle = GLES20.glGetAttribLocation(strokeProgram, "aPosition")
        strokeMatrixHandle = GLES20.glGetUniformLocation(strokeProgram, "uMatrix")
        strokeColorHandle = GLES20.glGetUniformLocation(strokeProgram, "uColor")
    }

    private fun onSurfaceChanged(w: Int, h: Int) {
        width = w; height = h
        // FIX: Coordinate Inversion. 
        // Previously: bottom=h, top=0. Changed to: bottom=0, top=h
        // Note: Android Touch Y is 0 at top. OpenGL Y is 0 at bottom.
        // To draw "correctly" with standard Identity logic in shaders, we often invert here.
        // Using (0, w, h, 0) matches Android's "Y-down" coordinate system.
        // However, if your textures are upside down, it's often cleaner to flip the matrix here.
        // If you experienced Y-Inversion, switching to '0f, h.toFloat()' usually solves the visual mismatch relative to FBO.
        android.opengl.Matrix.orthoM(projectionMatrix, 0, 0f, w.toFloat(), 0f, h.toFloat(), -1f, 1f)
        
        setupHistoryFbo(w, h)
        redrawHistoryToFbo()
    }

    private fun setupHistoryFbo(w: Int, h: Int) {
        if (historyTexture != 0) { 
            GLES20.glDeleteTextures(1, intArrayOf(historyTexture), 0)
            GLES20.glDeleteFramebuffers(1, intArrayOf(historyFbo), 0)
            GLES20.glDeleteRenderbuffers(1, intArrayOf(historyStencil), 0)
        }
        val textures = intArrayOf(0); GLES20.glGenTextures(1, textures, 0); historyTexture = textures[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, historyTexture)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        
        val fbos = intArrayOf(0); GLES20.glGenFramebuffers(1, fbos, 0); historyFbo = fbos[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, historyFbo)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, historyTexture, 0)
        
        val rbs = intArrayOf(0); GLES20.glGenRenderbuffers(1, rbs, 0); historyStencil = rbs[0]
        GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, historyStencil)
        GLES20.glRenderbufferStorage(GLES20.GL_RENDERBUFFER, GLES20.GL_STENCIL_INDEX8, w, h)
        GLES20.glFramebufferRenderbuffer(GLES20.GL_FRAMEBUFFER, GLES20.GL_STENCIL_ATTACHMENT, GLES20.GL_RENDERBUFFER, historyStencil)
        
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    fun redrawHistoryToFbo() {
        if (width <= 0 || height <= 0) return
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, historyFbo)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glClearColor(0.988f, 0.988f, 0.988f, 1.0f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_STENCIL_BUFFER_BIT)
        
        synchronized(drawingData.lock) {
            drawingData.strokes.forEach { drawStrokeGeometry(it) }
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    fun bakeStroke(stroke: Stroke) {
        if (width <= 0 || height <= 0) return
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, historyFbo)
        GLES20.glViewport(0, 0, width, height)
        drawStrokeGeometry(stroke)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    private fun drawStrokeGeometry(stroke: Stroke, matrix: FloatArray = projectionMatrix) {
        GLES20.glUseProgram(strokeProgram)
        GLES20.glUniformMatrix4fv(strokeMatrixHandle, 1, false, matrix, 0)

        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        strokeManager.drawStrokeGL(strokePositionHandle, strokeColorHandle, stroke)

        GLES20.glDisable(GLES20.GL_BLEND)
    }

    private fun drawInProgressStrokeGeometry(id: Int, matrix: FloatArray) {
        GLES20.glUseProgram(strokeProgram)
        GLES20.glUniformMatrix4fv(strokeMatrixHandle, 1, false, matrix, 0)

        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        strokeManager.drawInProgressStrokeGL(strokePositionHandle, strokeColorHandle, id)

        GLES20.glDisable(GLES20.GL_BLEND)
    }

    fun drawLayers(inProgressStrokeId: Int?, transform: FloatArray) {
        // 1. Draw History Quad
        // Ensure blending is correct for drawing a texture over the background
        GLES20.glUseProgram(quadProgram)
        GLES20.glUniformMatrix4fv(quadMatrixHandle, 1, false, transform, 0)
        GLES20.glEnableVertexAttribArray(quadPositionHandle); GLES20.glVertexAttribPointer(quadPositionHandle, 2, GLES20.GL_FLOAT, false, 0, quadVertices)
        GLES20.glEnableVertexAttribArray(quadTexCoordHandle); GLES20.glVertexAttribPointer(quadTexCoordHandle, 2, GLES20.GL_FLOAT, false, 0, quadTexCoords)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, historyTexture); GLES20.glUniform1i(quadSamplerHandle, 0)
        
        // Use standard alpha blending for the layer composition
        GLES20.glEnable(GLES20.GL_BLEND); GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        // 2. Draw Active Stroke
        inProgressStrokeId?.let { id ->
            Matrix.multiplyMM(finalMatrix, 0, transform, 0, projectionMatrix, 0)
            drawInProgressStrokeGeometry(id, finalMatrix)
        }
        
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    private fun createProgram(v: String, f: String): Int {
        val vs = loadShader(GLES20.GL_VERTEX_SHADER, v); val fs = loadShader(GLES20.GL_FRAGMENT_SHADER, f)
        val p = GLES20.glCreateProgram(); GLES20.glAttachShader(p, vs); GLES20.glAttachShader(p, fs); GLES20.glLinkProgram(p); return p
    }

    private fun loadShader(type: Int, s: String): Int = GLES20.glCreateShader(type).also { GLES20.glShaderSource(it, s); GLES20.glCompileShader(it) }

    companion object {
        private const val QUAD_VERTEX_SHADER = "attribute vec4 aPosition; attribute vec2 aTexCoord; uniform mat4 uMatrix; varying vec2 vTexCoord; void main() { gl_Position = uMatrix * aPosition; vTexCoord = aTexCoord; }"
        private const val QUAD_FRAGMENT_SHADER = "precision mediump float; varying vec2 vTexCoord; uniform sampler2D uTexture; void main() { gl_FragColor = texture2D(uTexture, vTexCoord); }"
    }
}

// ... Rest of CanvasScreen.kt (eraseStrokesAt, CanvasScreen, ToolButtonWithMenu) remains identical ...
// Ensure you copy the rest of the file content here if you are replacing the whole file.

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
    var inProgressStrokeId by remember { mutableStateOf<Int?>(null) }
    var activePointerId by remember { mutableStateOf(-1) }
    val inkGLRenderer = remember { InkGLRenderer(strokeManager, drawingData) }
    val rendererRef = remember { mutableStateOf<GLFrontBufferedRenderer<Int>?>(null) }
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

    DisposableEffect(Unit) { onDispose { rendererRef.value?.release(true); rendererRef.value = null } }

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
                
                if (selectedToolType == ToolType.ERASER) {
                    when (event.actionMasked) {
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> { cursorPosition = null; isEraserActive = false }
                        else -> { cursorPosition = Offset(event.x, event.y); isEraserActive = true }
                    }
                } else { cursorPosition = null; isEraserActive = false }

                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                        if (inProgressStrokeId == null) {
                            if (selectedToolType == ToolType.ERASER) {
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
                                if (selectedToolType == ToolType.ERASER) {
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
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) requestUnbufferedDispatch(InputDevice.SOURCE_STYLUS)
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
