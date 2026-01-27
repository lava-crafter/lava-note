package com.lavacrafter.lavanote

import android.content.Context
import android.opengl.GLES20
import android.opengl.Matrix
import android.util.Log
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
    private val glTasks = ConcurrentLinkedQueue<() -> Unit>()
    private var isInitialized = false
    private var lastWidth = -1
    private var lastHeight = -1
    
    // Shader resource IDs
    private var quadProgram = 0
    private var quadPositionHandle = 0
    private var quadTexCoordHandle = 0
    private var quadSamplerHandle = 0
    private var quadMatrixHandle = 0

    private var strokeProgram = 0
    private var strokePositionHandle = 0
    private var strokeMatrixHandle = 0
    private var strokeColorHandle = 0

    // FBO Resources
    private var historyFbo = 0
    private var historyTexture = 0
    private var historyStencil = 0
    
    private var width = 0
    private var height = 0
    private val projectionMatrix = FloatArray(16)
    private val finalMatrix = FloatArray(16)
    
    // Interleaved vertices (x, y, u, v) - Fixes coordinate alignment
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
        if (!isInitialized) {
            onSurfaceCreated()
            isInitialized = true
        }
        if (w != lastWidth || h != lastHeight) {
            onSurfaceChanged(w, h)
            lastWidth = w; lastHeight = h
        }
        processGlTasks()
    }

    private fun processGlTasks() {
        while (glTasks.isNotEmpty()) {
            glTasks.poll()?.invoke()
        }
    }

    private fun onSurfaceCreated() {
        // Fix for "black screen" - explicit white clear on creation
        GLES20.glClearColor(1f, 1f, 1f, 1f)
        
        quadProgram = createProgram(QUAD_VERTEX_SHADER, QUAD_FRAGMENT_SHADER)
        quadPositionHandle = GLES20.glGetAttribLocation(quadProgram, "aPosition")
        quadTexCoordHandle = GLES20.glGetAttribLocation(quadProgram, "aTexCoord")
        quadSamplerHandle = GLES20.glGetUniformLocation(quadProgram, "uTexture")
        quadMatrixHandle = GLES20.glGetUniformLocation(quadProgram, "uMatrix")

        strokeProgram = createProgram(StrokeManager.STROKE_VERTEX_SHADER, StrokeManager.STROKE_FRAGMENT_SHADER)
        strokePositionHandle = GLES20.glGetAttribLocation(strokeProgram, "aPosition")
        strokeMatrixHandle = GLES20.glGetUniformLocation(strokeProgram, "uMatrix")
        strokeColorHandle = GLES20.glGetUniformLocation(strokeProgram, "uColor")
        
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
    }

    private fun onSurfaceChanged(w: Int, h: Int) {
        width = w; height = h
        GLES20.glViewport(0, 0, w, h)
        // Set Ortho Matrix to match Android's screen coordinates (Y down)
        Matrix.orthoM(projectionMatrix, 0, 0f, w.toFloat(), h.toFloat(), 0f, -1f, 1f)
        
        initHistoryFbo(w, h)
        redrawHistoryToFboInternal()
    }

    private fun initHistoryFbo(w: Int, h: Int) {
        // Cleanup existing FBO resources if any
        val buffers = IntArray(3)
        if (historyFbo != 0) buffers[0] = historyFbo
        if (historyStencil != 0) buffers[1] = historyStencil
        if (historyFbo != 0 || historyStencil != 0) GLES20.glDeleteFramebuffers(1, buffers, 0)
        if (historyTexture != 0) {
            buffers[0] = historyTexture
            GLES20.glDeleteTextures(1, buffers, 0)
        }

        val fboIds = IntArray(1); GLES20.glGenFramebuffers(1, fboIds, 0); historyFbo = fboIds[0]
        val texIds = IntArray(1); GLES20.glGenTextures(1, texIds, 0); historyTexture = texIds[0]
        val rbIds = IntArray(1); GLES20.glGenRenderbuffers(1, rbIds, 0); historyStencil = rbIds[0]

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, historyTexture)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, historyFbo)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, historyTexture, 0)
        
        GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, historyStencil)
        GLES20.glRenderbufferStorage(GLES20.GL_RENDERBUFFER, GLES20.GL_STENCIL_INDEX8, w, h)
        GLES20.glFramebufferRenderbuffer(GLES20.GL_FRAMEBUFFER, GLES20.GL_STENCIL_ATTACHMENT, GLES20.GL_RENDERBUFFER, historyStencil)
        
        // Clear FBO initially with white
        GLES20.glClearColor(1f, 1f, 1f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_STENCIL_BUFFER_BIT)
        
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    fun bakeStroke(stroke: Stroke) {
        glTasks.add {
            if (width <= 0 || height <= 0 || historyFbo == 0) return@add
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, historyFbo)
            GLES20.glViewport(0, 0, width, height)
            drawStrokeGeometry(stroke)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            onRequestRender()
        }
    }

    fun redrawHistoryToFbo() {
        glTasks.add { 
            redrawHistoryToFboInternal()
            onRequestRender()
        }
    }

    private fun redrawHistoryToFboInternal() {
        if (width <= 0 || height <= 0 || historyFbo == 0) return
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, historyFbo)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glClearColor(1f, 1f, 1f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_STENCIL_BUFFER_BIT)
        
        synchronized(drawingData.lock) {
            drawingData.strokes.forEach { drawStrokeGeometry(it) }
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    fun release() {
        glTasks.clear()
        if (historyTexture != 0) GLES20.glDeleteTextures(1, intArrayOf(historyTexture), 0).also { historyTexture = 0 }
        if (historyFbo != 0) GLES20.glDeleteFramebuffers(1, intArrayOf(historyFbo), 0).also { historyFbo = 0 }
        if (historyStencil != 0) GLES20.glDeleteRenderbuffers(1, intArrayOf(historyStencil), 0).also { historyStencil = 0 }
        if (quadProgram != 0) GLES20.glDeleteProgram(quadProgram).also { quadProgram = 0 }
        if (strokeProgram != 0) GLES20.glDeleteProgram(strokeProgram).also { strokeProgram = 0 }
        isInitialized = false
    }

    private fun drawStrokeGeometry(stroke: Stroke, matrix: FloatArray = projectionMatrix) {
        GLES20.glUseProgram(strokeProgram)
        GLES20.glUniformMatrix4fv(strokeMatrixHandle, 1, false, matrix, 0)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        strokeManager.drawStrokeGL(strokePositionHandle, strokeColorHandle, stroke)
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    fun drawLayers(inProgressStrokeId: Int?, transform: FloatArray) {
        // 1. Draw History Quad (FBO contents)
        GLES20.glUseProgram(quadProgram)
        GLES20.glUniformMatrix4fv(quadMatrixHandle, 1, false, transform, 0)
        
        quadVertices.position(0)
        GLES20.glEnableVertexAttribArray(quadPositionHandle)
        GLES20.glVertexAttribPointer(quadPositionHandle, 2, GLES20.GL_FLOAT, false, 16, quadVertices)
        
        quadVertices.position(2)
        GLES20.glEnableVertexAttribArray(quadTexCoordHandle)
        GLES20.glVertexAttribPointer(quadTexCoordHandle, 2, GLES20.GL_FLOAT, false, 16, quadVertices)
        
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, historyTexture)
        GLES20.glUniform1i(quadSamplerHandle, 0)
        
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        // 2. Draw Active Stroke
        inProgressStrokeId?.let { id ->
            Matrix.multiplyMM(finalMatrix, 0, transform, 0, projectionMatrix, 0)
            GLES20.glUseProgram(strokeProgram)
            GLES20.glUniformMatrix4fv(strokeMatrixHandle, 1, false, finalMatrix, 0)
            strokeManager.drawInProgressStrokeGL(strokePositionHandle, strokeColorHandle, id)
        }
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    private fun createProgram(v: String, f: String): Int {
        val vs = loadShader(GLES20.GL_VERTEX_SHADER, v); val fs = loadShader(GLES20.GL_FRAGMENT_SHADER, f)
        val p = GLES20.glCreateProgram(); GLES20.glAttachShader(p, vs); GLES20.glAttachShader(p, fs); GLES20.glLinkProgram(p); return p
    }

    private fun loadShader(type: Int, s: String): Int = GLES20.glCreateShader(type).also { GLES20.glShaderSource(it, s); GLES20.glCompileShader(it) }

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
