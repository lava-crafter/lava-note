package com.lavacrafter.lavanote

import android.content.Context
import android.opengl.GLES20
import android.opengl.Matrix
import com.lavacrafter.lavanote.data.DrawingData
import com.lavacrafter.lavanote.manager.Stroke
import com.lavacrafter.lavanote.manager.StrokeManager
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.ConcurrentLinkedQueue

class InkGLRenderer(
    private val context: Context,
    private val strokeManager: StrokeManager,
    private val drawingData: DrawingData,
    private val onRequestRender: () -> Unit = {}
) {
    // GL State
    private var width: Int = 0
    private var height: Int = 0
    private var isSurfaceCreated = false

    // Transform Matrices
    private val projectionMatrix = FloatArray(16)
    private val finalMatrix = FloatArray(16)

    // Active strokes tracked for rendering
    private val activeStrokes = ConcurrentLinkedQueue<Int>()

    // Stroke Bake Queue
    private val glTasks = ConcurrentLinkedQueue<() -> Unit>()
    private val pendingBakeStrokes = ConcurrentLinkedQueue<Stroke>()

    private val maxTasksPerFrame = 2
    private val maxBakePerFrame = 2
    private val maxPendingBakesBeforeFullRedraw = 6
    
    // History Layer (FBO)
    private var historyFboId = 0
    private var historyTexId = 0
    private var historyStencilId = 0
    private var historyCachedCount = 0
    private var historyFullRedrawNeeded = true
    
    // Shader Handles
    private var quadProgram = 0
    private var quadPositionHandle = 0
    private var quadTexCoordHandle = 0
    private var quadTextureHandle = 0
    private var quadMatrixHandle = 0

    private var strokeProgram = 0
    private var strokePositionHandle = 0
    private var strokeColorHandle = 0
    private var strokeMvpHandle = 0

    // Quad vertex data
    private val quadVertices: FloatBuffer = ByteBuffer.allocateDirect(4 * 4 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(floatArrayOf(
                -1f,  1f, 0f, 1f, // Top-Left
                -1f, -1f, 0f, 0f, // Bottom-Left
                 1f,  1f, 1f, 1f, // Top-Right
                 1f, -1f, 1f, 0f  // Bottom-Right
            ))
            position(0)
        }

    fun ensureInitialized(w: Int, h: Int) {
        if (!isSurfaceCreated) {
            onSurfaceCreated()
            isSurfaceCreated = true
        }
        if (w != width || h != height) {
            onSurfaceChanged(w, h)
        }
    }

    fun onSurfaceCreated() {
        // Fix: Surface 背景设为透明，以便看到底下的 Compose 背景
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        
        // Debug: Log OpenGL capabilities
        android.util.Log.d("InkGLRenderer", "GL_VERSION: ${GLES20.glGetString(GLES20.GL_VERSION)}")
        android.util.Log.d("InkGLRenderer", "GL_RENDERER: ${GLES20.glGetString(GLES20.GL_RENDERER)}")
        
        initShaders()
    }

    fun onSurfaceChanged(w: Int, h: Int) {
        width = w
        height = h
        GLES20.glViewport(0, 0, w, h)

        Matrix.orthoM(projectionMatrix, 0, 0f, w.toFloat(), 0f, h.toFloat(), -1f, 1f)
        
        initHistoryFbo(w, h)
        historyFullRedrawNeeded = true
        redrawHistoryToFboInternal()
    }

    fun release() {
        isSurfaceCreated = false
        glTasks.clear()
        val buffers = IntArray(2)
        if (historyFboId != 0) { buffers[0] = historyFboId; GLES20.glDeleteFramebuffers(1, buffers, 0); historyFboId = 0 }
        if (historyStencilId != 0) { buffers[0] = historyStencilId; GLES20.glDeleteRenderbuffers(1, buffers, 0); historyStencilId = 0 }
        if (historyTexId != 0) { buffers[0] = historyTexId; GLES20.glDeleteTextures(1, buffers, 0); historyTexId = 0 }
        
        if (quadProgram != 0) GLES20.glDeleteProgram(quadProgram).also { quadProgram = 0 }
        if (strokeProgram != 0) GLES20.glDeleteProgram(strokeProgram).also { strokeProgram = 0 }
    }

    fun onDrawFrame(transform: FloatArray, inProgressId: Int? = null, framebufferId: Int = 0) {
        if (!isSurfaceCreated) return

        processGlTasks()

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebufferId)
        GLES20.glViewport(0, 0, width, height)
        
        // Clear to transparent for normal compositing
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_STENCIL_BUFFER_BIT)

        drawHistoryLayer(transform)
        drawActiveStrokes(transform, inProgressId)
    }

    // Interaction APIs
    fun startInProgressStroke(id: Int) {
        if (!activeStrokes.contains(id)) activeStrokes.add(id)
    }

    fun finishInProgressStroke(id: Int) {
        activeStrokes.remove(id)
    }

    fun bakeStroke(stroke: Stroke) {
        pendingBakeStrokes.add(stroke)
        onRequestRender()
    }

    fun redrawHistoryToFbo() {
        glTasks.add { 
            pendingBakeStrokes.clear()
            historyFullRedrawNeeded = true
            redrawHistoryToFboInternal()
            onRequestRender()
        }
    }

    private fun processGlTasks() {
        var tasksProcessed = 0
        while (tasksProcessed < maxTasksPerFrame && glTasks.isNotEmpty()) {
            glTasks.poll()?.invoke()
            tasksProcessed++
        }

        if (pendingBakeStrokes.size > maxPendingBakesBeforeFullRedraw) {
            pendingBakeStrokes.clear()
            historyFullRedrawNeeded = true
            redrawHistoryToFboInternal()
            onRequestRender()
            return
        }

        var bakeProcessed = 0
        while (bakeProcessed < maxBakePerFrame && pendingBakeStrokes.isNotEmpty()) {
            pendingBakeStrokes.poll()?.let { bakeStrokeInternal(it) }
            bakeProcessed++
        }
    }

    private fun bakeStrokeInternal(stroke: Stroke) {
        if (!isStrokeLive(stroke.id)) return
        if (width <= 0 || height <= 0 || historyFboId == 0) return
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, historyFboId)
        GLES20.glViewport(0, 0, width, height)

        // 注意：不要在这里 clear，否则会擦除旧笔迹。只绘制新笔画。
        val strokeToDraw = if (stroke.geomData == null) {
            val geom = strokeManager.buildGeomDataFromInkStroke(stroke.inkStroke)
            if (geom.isEmpty()) {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                return
            }
            Stroke(stroke.id, stroke.brush, stroke.inkStroke, geom)
        } else {
            stroke
        }

        GLES20.glUseProgram(strokeProgram)
        GLES20.glUniformMatrix4fv(strokeMvpHandle, 1, false, projectionMatrix, 0)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        drawStrokeNoState(strokeToDraw)
        GLES20.glDisable(GLES20.GL_BLEND)

        synchronized(drawingData.lock) {
            historyCachedCount = kotlin.math.max(historyCachedCount, drawingData.strokes.size)
            val lightStroke = stroke.copy(geomData = null)
            replaceStrokeReferences(lightStroke)
        }

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    private fun isStrokeLive(id: Int): Boolean {
        synchronized(drawingData.lock) {
            return drawingData.strokes.any { it.id == id }
        }
    }

    private fun redrawHistoryToFboInternal() {
        if (width <= 0 || height <= 0 || historyFboId == 0) return
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, historyFboId)
        GLES20.glViewport(0, 0, width, height)

        synchronized(drawingData.lock) {
            val total = drawingData.strokes.size
            val needFullRedraw = historyFullRedrawNeeded || total < historyCachedCount

            if (needFullRedraw) {
                // Fix: FBO 必须清除为透明
                GLES20.glClearColor(0f, 0f, 0f, 0f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_STENCIL_BUFFER_BIT)

                GLES20.glUseProgram(strokeProgram)
                GLES20.glUniformMatrix4fv(strokeMvpHandle, 1, false, projectionMatrix, 0)
                GLES20.glEnable(GLES20.GL_BLEND)
                GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

                drawingData.strokes.forEach { drawStrokeNoState(it) }

                GLES20.glDisable(GLES20.GL_BLEND)
                historyCachedCount = total
                historyFullRedrawNeeded = false
            } else if (total > historyCachedCount) {
                GLES20.glUseProgram(strokeProgram)
                GLES20.glUniformMatrix4fv(strokeMvpHandle, 1, false, projectionMatrix, 0)
                GLES20.glEnable(GLES20.GL_BLEND)
                GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

                for (i in historyCachedCount until total) {
                    drawStrokeNoState(drawingData.strokes[i])
                }

                GLES20.glDisable(GLES20.GL_BLEND)
                historyCachedCount = total
            }
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    private fun drawHistoryLayer(transform: FloatArray) {
        GLES20.glUseProgram(quadProgram)
        GLES20.glUniformMatrix4fv(quadMatrixHandle, 1, false, transform, 0)
        
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, historyTexId)
        GLES20.glUniform1i(quadTextureHandle, 0)
        
        quadVertices.position(0)
        GLES20.glEnableVertexAttribArray(quadPositionHandle)
        GLES20.glVertexAttribPointer(quadPositionHandle, 2, GLES20.GL_FLOAT, false, 16, quadVertices)
        
        quadVertices.position(2)
        GLES20.glEnableVertexAttribArray(quadTexCoordHandle)
        GLES20.glVertexAttribPointer(quadTexCoordHandle, 2, GLES20.GL_FLOAT, false, 16, quadVertices)
        
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    private fun drawActiveStrokes(transform: FloatArray, inProgressId: Int?) {
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        // Debug: Log active stroke rendering
        android.util.Log.d("InkGLRenderer", "Drawing active strokes: inProgressId=$inProgressId, activeStrokes=${activeStrokes.size}")

        // Draw primary stroke
        inProgressId?.let { id ->
            // Combine projection with renderer transform to match buffer orientation.
            Matrix.multiplyMM(finalMatrix, 0, transform, 0, projectionMatrix, 0)
            
            // Debug: Log matrix values
            android.util.Log.d("InkGLRenderer", "Matrix: [${finalMatrix[0]}, ${finalMatrix[5]}, ${finalMatrix[10]}, ${finalMatrix[12]}, ${finalMatrix[13]}]")
            android.util.Log.d("InkGLRenderer", "Viewport: ${width}x${height}")
            
            GLES20.glUseProgram(strokeProgram)
            GLES20.glUniformMatrix4fv(strokeMvpHandle, 1, false, finalMatrix, 0)
            strokeManager.drawInProgressStrokeGL(strokePositionHandle, strokeColorHandle, id)
        }
        
        // Draw other concurrent strokes
        activeStrokes.forEach { id ->
            if (id != inProgressId) {
                Matrix.multiplyMM(finalMatrix, 0, transform, 0, projectionMatrix, 0)
                GLES20.glUseProgram(strokeProgram)
                GLES20.glUniformMatrix4fv(strokeMvpHandle, 1, false, finalMatrix, 0)
                strokeManager.drawInProgressStrokeGL(strokePositionHandle, strokeColorHandle, id)
            }
        }
        
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    private fun drawSingleStroke(stroke: Stroke, matrix: FloatArray) {
        GLES20.glUseProgram(strokeProgram)
        GLES20.glUniformMatrix4fv(strokeMvpHandle, 1, false, matrix, 0)

        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        drawStrokeNoState(stroke)

        GLES20.glDisable(GLES20.GL_BLEND)
    }

    private fun drawStrokeNoState(stroke: Stroke) {
        if (stroke.geomData == null) {
            val geom = strokeManager.buildGeomDataFromInkStroke(stroke.inkStroke)
            if (geom.isEmpty()) return
            val tempStroke = Stroke(stroke.id, stroke.brush, stroke.inkStroke, geom)
            strokeManager.drawStrokeGL(strokePositionHandle, strokeColorHandle, tempStroke)
        } else {
            strokeManager.drawStrokeGL(strokePositionHandle, strokeColorHandle, stroke)
        }
    }

    private fun replaceStrokeReferences(lightStroke: Stroke) {
        val id = lightStroke.id
        val strokesList = drawingData.strokes
        for (i in strokesList.indices) {
            if (strokesList[i].id == id) {
                strokesList[i] = lightStroke
                break
            }
        }

        for (i in drawingData.undoStack.indices) {
            val action = drawingData.undoStack[i]
            drawingData.undoStack[i] = when (action) {
                is com.lavacrafter.lavanote.data.HistoryAction.AddStroke ->
                    if (action.stroke.id == id) com.lavacrafter.lavanote.data.HistoryAction.AddStroke(lightStroke) else action
                is com.lavacrafter.lavanote.data.HistoryAction.RemoveStrokes -> {
                    val updated = action.strokes.map { if (it.id == id) lightStroke else it }
                    com.lavacrafter.lavanote.data.HistoryAction.RemoveStrokes(updated)
                }
            }
        }

        for (i in drawingData.redoStack.indices) {
            val action = drawingData.redoStack[i]
            drawingData.redoStack[i] = when (action) {
                is com.lavacrafter.lavanote.data.HistoryAction.AddStroke ->
                    if (action.stroke.id == id) com.lavacrafter.lavanote.data.HistoryAction.AddStroke(lightStroke) else action
                is com.lavacrafter.lavanote.data.HistoryAction.RemoveStrokes -> {
                    val updated = action.strokes.map { if (it.id == id) lightStroke else it }
                    com.lavacrafter.lavanote.data.HistoryAction.RemoveStrokes(updated)
                }
            }
        }
    }

    private fun initHistoryFbo(w: Int, h: Int) {
        val fboIds = IntArray(1); GLES20.glGenFramebuffers(1, fboIds, 0); historyFboId = fboIds[0]
        val texIds = IntArray(1); GLES20.glGenTextures(1, texIds, 0); historyTexId = texIds[0]
        val rbIds = IntArray(1); GLES20.glGenRenderbuffers(1, rbIds, 0); historyStencilId = rbIds[0]
        
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, historyTexId)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, historyFboId)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, historyTexId, 0)
        
        GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, historyStencilId)
        GLES20.glRenderbufferStorage(GLES20.GL_RENDERBUFFER, GLES20.GL_STENCIL_INDEX8, w, h)
        GLES20.glFramebufferRenderbuffer(GLES20.GL_FRAMEBUFFER, GLES20.GL_STENCIL_ATTACHMENT, GLES20.GL_RENDERBUFFER, historyStencilId)
        
        // Init clear to transparent
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_STENCIL_BUFFER_BIT)
        
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    private fun initShaders() {
        quadProgram = createProgram(QUAD_VERTEX_SHADER, QUAD_FRAGMENT_SHADER)
        quadPositionHandle = GLES20.glGetAttribLocation(quadProgram, "aPosition")
        quadTexCoordHandle = GLES20.glGetAttribLocation(quadProgram, "aTexCoord")
        quadTextureHandle = GLES20.glGetUniformLocation(quadProgram, "uTexture")
        quadMatrixHandle = GLES20.glGetUniformLocation(quadProgram, "uMatrix")

        strokeProgram = createProgram(StrokeManager.STROKE_VERTEX_SHADER, StrokeManager.STROKE_FRAGMENT_SHADER)
        strokePositionHandle = GLES20.glGetAttribLocation(strokeProgram, "aPosition")
        strokeMvpHandle = GLES20.glGetUniformLocation(strokeProgram, "uMatrix")
        strokeColorHandle = GLES20.glGetUniformLocation(strokeProgram, "uColor")
        
        // Debug: Log shader handles
        android.util.Log.d("InkGLRenderer", "Stroke shader handles - program:$strokeProgram, position:$strokePositionHandle, mvp:$strokeMvpHandle, color:$strokeColorHandle")
    }

    private fun createProgram(v: String, f: String): Int {
        val vs = loadShader(GLES20.GL_VERTEX_SHADER, v)
        val fs = loadShader(GLES20.GL_FRAGMENT_SHADER, f)
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glLinkProgram(p)
        
        // Debug: Check program link status
        val status = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == GLES20.GL_FALSE) {
            val log = GLES20.glGetProgramInfoLog(p)
            android.util.Log.e("InkGLRenderer", "Program link failed: $log")
        } else {
            android.util.Log.d("InkGLRenderer", "Program linked successfully: $p")
        }
        
        return p
    }

    private fun loadShader(type: Int, s: String): Int = GLES20.glCreateShader(type).also { 
        GLES20.glShaderSource(it, s)
        GLES20.glCompileShader(it)
        
        // Debug: Check shader compile status
        val status = IntArray(1)
        GLES20.glGetShaderiv(it, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == GLES20.GL_FALSE) {
            val log = GLES20.glGetShaderInfoLog(it)
            android.util.Log.e("InkGLRenderer", "Shader compile failed (type=$type): $log")
        }
    }

    companion object {
        private val QUAD_VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            uniform mat4 uMatrix;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = uMatrix * aPosition;
                vTexCoord = aTexCoord;
            }
        """.trimIndent()

        private val QUAD_FRAGMENT_SHADER = """
            precision mediump float;
            varying vec2 vTexCoord;
            uniform sampler2D uTexture;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord);
            }
        """.trimIndent()
    }
}