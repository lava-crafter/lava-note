package com.lavacrafter.lavanote

import android.content.Context
import android.opengl.GLES20
import android.opengl.Matrix
import android.graphics.RectF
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

    private val maxTasksPerFrame = 10
    private val maxBakePerFrame = 10
    private val maxPendingBakesBeforeFullRedraw = 20
    
    // History Layer (Tiles)
    private val tiles = mutableListOf<Tile>()
    private val tileSize = 1024
    private var historyCachedCount = 0
    private var historyFullRedrawNeeded = true

    private class Tile(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        var fboId: Int = 0,
        var texId: Int = 0,
        var isDirty: Boolean = true
    )
    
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
                0f, 0f, 0f, 1f, // Top-Left (x, y, u, v)
                0f, 1f, 0f, 0f, // Bottom-Left
                1f, 0f, 1f, 1f, // Top-Right
                1f, 1f, 1f, 0f  // Bottom-Right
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

        Matrix.orthoM(projectionMatrix, 0, 0f, w.toFloat(), h.toFloat(), 0f, -1f, 1f)
        
        initTiles(w, h)
        historyFullRedrawNeeded = true
        redrawHistoryToFboInternal(true)
        onRequestRender()
    }

    fun release() {
        isSurfaceCreated = false
        glTasks.clear()
        
        tiles.forEach { tile ->
            val buf = IntArray(1)
            if (tile.fboId != 0) { buf[0] = tile.fboId; GLES20.glDeleteFramebuffers(1, buf, 0) }
            if (tile.texId != 0) { buf[0] = tile.texId; GLES20.glDeleteTextures(1, buf, 0) }
        }
        tiles.clear()
        
        if (quadProgram != 0) GLES20.glDeleteProgram(quadProgram).also { quadProgram = 0 }
        if (strokeProgram != 0) GLES20.glDeleteProgram(strokeProgram).also { strokeProgram = 0 }
    }

    fun onDrawFrame(transform: FloatArray, inProgressId: Int? = null, framebufferId: Int = 0) {
        if (!isSurfaceCreated) return

        val isFrontBuffer = inProgressId != null
        processGlTasks(!isFrontBuffer)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebufferId)
        GLES20.glViewport(0, 0, width, height)
        
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_STENCIL_BUFFER_BIT)

        if (!isFrontBuffer) {
            // Only draw history in the multi-buffered (back) layer
            drawHistoryLayer(transform)
        }
        
        // Always draw active strokes (front buffer only has the current one, 
        // back buffer might draw remaining concurrent ones)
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
        // Set tiles dirty immediately so they are eligible for redraw in the next frame
        val bounds = stroke.bounds ?: strokeManager.computeBounds(stroke.inkStroke)
        tiles.forEach { tile ->
            val tileRect = android.graphics.RectF(tile.x.toFloat(), tile.y.toFloat(), (tile.x + tile.width).toFloat(), (tile.y + tile.height).toFloat())
            if (android.graphics.RectF.intersects(tileRect, bounds)) {
                tile.isDirty = true
            }
        }
        onRequestRender()
    }

    fun redrawHistoryToFbo(rect: android.graphics.RectF? = null) {
        glTasks.add { 
            pendingBakeStrokes.clear()
            if (rect == null) {
                historyFullRedrawNeeded = true
            } else {
                tiles.forEach { tile ->
                    val tileRect = android.graphics.RectF(tile.x.toFloat(), tile.y.toFloat(), (tile.x + tile.width).toFloat(), (tile.y + tile.height).toFloat())
                    if (android.graphics.RectF.intersects(tileRect, rect)) {
                        tile.isDirty = true
                    }
                }
            }
            redrawHistoryToFboInternal(true)
            onRequestRender()
        }
    }

    private fun processGlTasks(isFullUpdate: Boolean) {
        var tasksProcessed = 0
        val taskBudget = if (isFullUpdate) 100 else maxTasksPerFrame
        while (tasksProcessed < taskBudget && glTasks.isNotEmpty()) {
            glTasks.poll()?.invoke()
            tasksProcessed++
        }

        if (pendingBakeStrokes.size > maxPendingBakesBeforeFullRedraw) {
            pendingBakeStrokes.clear()
            historyFullRedrawNeeded = true
            redrawHistoryToFboInternal(isFullUpdate)
            onRequestRender()
            return
        }

        var bakeProcessed = 0
        val bakeBudget = if (isFullUpdate) 50 else maxBakePerFrame
        while (bakeProcessed < bakeBudget && pendingBakeStrokes.isNotEmpty()) {
            pendingBakeStrokes.poll()?.let { bakeStrokeInternal(it) }
            bakeProcessed++
        }
        
        if (tiles.any { it.isDirty }) {
            redrawHistoryToFboInternal(isFullUpdate)
        }
    }

    private fun bakeStrokeInternal(stroke: Stroke) {
        if (!isStrokeLive(stroke.id)) return
        if (width <= 0 || height <= 0 || tiles.isEmpty()) return
        
        val bounds = stroke.bounds ?: strokeManager.computeBounds(stroke.inkStroke)
        
        val intersectingTiles = tiles.filter { tile ->
            val tileRect = android.graphics.RectF(tile.x.toFloat(), tile.y.toFloat(), (tile.x + tile.width).toFloat(), (tile.y + tile.height).toFloat())
            android.graphics.RectF.intersects(tileRect, bounds)
        }
        
        if (intersectingTiles.isEmpty()) return

        val strokeToDraw = if (stroke.geomData == null) {
            val geom = strokeManager.buildGeomDataFromInkStroke(stroke.inkStroke)
            if (geom.isEmpty()) return
            Stroke(stroke.id, stroke.brush, stroke.inkStroke, geom, bounds)
        } else {
            stroke
        }

        GLES20.glUseProgram(strokeProgram)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        val tileProj = FloatArray(16)
        intersectingTiles.forEach { tile ->
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, tile.fboId)
            GLES20.glViewport(0, 0, tile.width, tile.height)
            
            Matrix.orthoM(tileProj, 0, tile.x.toFloat(), (tile.x + tile.width).toFloat(), (tile.y + tile.height).toFloat(), tile.y.toFloat(), -1f, 1f)
            GLES20.glUniformMatrix4fv(strokeMvpHandle, 1, false, tileProj, 0)
            
            drawStrokeNoState(strokeToDraw)
            tile.isDirty = false // Clear dirty flag since we just baked into it
        }
        
        GLES20.glFlush()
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

    private fun redrawHistoryToFboInternal(isFullUpdate: Boolean = false) {
        if (width <= 0 || height <= 0 || tiles.isEmpty()) return

        synchronized(drawingData.lock) {
            val total = drawingData.strokes.size
            if (historyFullRedrawNeeded || total < historyCachedCount) {
                tiles.forEach { it.isDirty = true }
                historyFullRedrawNeeded = false
                historyCachedCount = 0
            }

            val dirtyTiles = tiles.filter { it.isDirty }
            if (dirtyTiles.isEmpty()) {
                if (total > historyCachedCount) {
                    // Incremental bake remaining
                    for (i in historyCachedCount until total) {
                        bakeStrokeInternal(drawingData.strokes[i])
                    }
                }
                return
            }

            GLES20.glUseProgram(strokeProgram)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

            var tilesProcessed = 0
            val budget = if (isFullUpdate) 100 else 12 

            val tileProj = FloatArray(16)
            for (tile in dirtyTiles) {
                if (tilesProcessed >= budget) break
                
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, tile.fboId)
                GLES20.glViewport(0, 0, tile.width, tile.height)
                
                // CRITICAL: Clear tile before redrawing its contents
                GLES20.glClearColor(0f, 0f, 0f, 0f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

                Matrix.orthoM(tileProj, 0, tile.x.toFloat(), (tile.x + tile.width).toFloat(), (tile.y + tile.height).toFloat(), tile.y.toFloat(), -1f, 1f)
                GLES20.glUniformMatrix4fv(strokeMvpHandle, 1, false, tileProj, 0)

                val tileRect = android.graphics.RectF(tile.x.toFloat(), tile.y.toFloat(), (tile.x + tile.width).toFloat(), (tile.y + tile.height).toFloat())
                
                // Redraw all strokes intersecting this tile up to current global count
                drawingData.strokes.forEachIndexed { index, stroke ->
                    val bounds = stroke.bounds ?: strokeManager.computeBounds(stroke.inkStroke)
                    if (android.graphics.RectF.intersects(tileRect, bounds)) {
                        drawStrokeNoState(stroke)
                    }
                }
                
                tile.isDirty = false
                tilesProcessed++
            }

            GLES20.glDisable(GLES20.GL_BLEND)
            
            // If we are incrementally baking (not redrawing everything), 
            // record that we've processed these strokes.
            if (historyCachedCount < total && !dirtyTiles.any { it.isDirty }) {
                historyCachedCount = total
            }
            
            if (tiles.any { it.isDirty }) {
                onRequestRender()
            }
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    private fun drawHistoryLayer(transform: FloatArray) {
        if (tiles.isEmpty()) return

        GLES20.glUseProgram(quadProgram)
        GLES20.glEnable(GLES20.GL_BLEND)
        // Tiles contain pre-multiplied alpha if cleared to (0,0,0,0) and drawn with SRC_ALPHA
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        // Matches drawActiveStrokes matrix order: transform * projection
        val viewProj = FloatArray(16)
        Matrix.multiplyMM(viewProj, 0, transform, 0, projectionMatrix, 0)

        val tileModel = FloatArray(16)
        val mvp = FloatArray(16)

        tiles.forEach { tile ->
            if (tile.texId == 0) return@forEach

            Matrix.setIdentityM(tileModel, 0)
            Matrix.translateM(tileModel, 0, tile.x.toFloat(), tile.y.toFloat(), 0f)
            Matrix.scaleM(tileModel, 0, tile.width.toFloat(), tile.height.toFloat(), 1f)
            
            Matrix.multiplyMM(mvp, 0, viewProj, 0, tileModel, 0)
            
            GLES20.glUniformMatrix4fv(quadMatrixHandle, 1, false, mvp, 0)
            
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tile.texId)
            GLES20.glUniform1i(quadTextureHandle, 0)
            
            quadVertices.position(0)
            GLES20.glEnableVertexAttribArray(quadPositionHandle)
            GLES20.glVertexAttribPointer(quadPositionHandle, 2, GLES20.GL_FLOAT, false, 16, quadVertices)
            
            quadVertices.position(2)
            GLES20.glEnableVertexAttribArray(quadTexCoordHandle)
            GLES20.glVertexAttribPointer(quadTexCoordHandle, 2, GLES20.GL_FLOAT, false, 16, quadVertices)
            
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }
        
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

    private fun initTiles(w: Int, h: Int) {
        // Release old tiles
        tiles.forEach { tile ->
            val buf = IntArray(1)
            if (tile.fboId != 0) { buf[0] = tile.fboId; GLES20.glDeleteFramebuffers(1, buf, 0) }
            if (tile.texId != 0) { buf[0] = tile.texId; GLES20.glDeleteTextures(1, buf, 0) }
        }
        tiles.clear()

        val cols = (w + tileSize - 1) / tileSize
        val rows = (h + tileSize - 1) / tileSize

        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val tx = c * tileSize
                val ty = r * tileSize
                val tw = kotlin.math.min(tileSize, w - tx)
                val th = kotlin.math.min(tileSize, h - ty)

                val fboIds = IntArray(1); GLES20.glGenFramebuffers(1, fboIds, 0)
                val texIds = IntArray(1); GLES20.glGenTextures(1, texIds, 0)
                
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texIds[0])
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, tw, th, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboIds[0])
                GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, texIds[0], 0)
                
                GLES20.glClearColor(0f, 0f, 0f, 0f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                
                tiles.add(Tile(tx, ty, tw, th, fboIds[0], texIds[0]))
            }
        }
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