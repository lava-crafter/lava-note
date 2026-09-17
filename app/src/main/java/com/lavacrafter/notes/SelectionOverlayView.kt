package com.lavacrafter.notes
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/


import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.model.CanvasViewportTransform

class SelectionOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {
    private val selectionPath = Path()
    private val lassoPath = Path()
    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.parseColor("#2196F3")
        style = Paint.Style.STROKE
        strokeWidth = 2f
        pathEffect = DashPathEffect(floatArrayOf(8f, 5f), 0f)
    }
    private val lassoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.parseColor("#2196F3")
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(7f, 4f), 0f)
    }
    private val selectionFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.argb(18, 33, 150, 243)
        style = Paint.Style.FILL
    }
    private val handleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        style = Paint.Style.FILL
    }
    private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    private val connectorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.parseColor("#2196F3")
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }

    private var selectionBounds: SelectionBounds? = null
    private var selectionTransform: SelectionTransform = SelectionTransform()
    private var previewBaseTransform: SelectionTransform? = null
    private var lassoPoints: List<Offset> = emptyList()
    private var previewVisible: Boolean = false
    private var displayScale: Float = 1f
    private var edgeResizeEnabled: Boolean = true
    private val transformMatrix = Matrix()
    private var previewRenderer: ((Canvas) -> Unit)? = null
    private var viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f)
    private var presentedViewportTransformBase: CanvasViewportTransform? = null

    var onLassoTouchEvent: ((MotionEvent) -> Boolean)? = null

    fun setViewportTransform(viewportTransform: CanvasViewportTransform) {
        this.viewportTransform = viewportTransform
        transformMatrix.set(viewportTransform.documentToScreenMatrix())
        invalidate()
    }

    fun setViewportTransformPresentation(presentedViewportTransform: CanvasViewportTransform?) {
        if (presentedViewportTransform == null) {
            presentedViewportTransformBase = null
            pivotX = 0f
            pivotY = 0f
            scaleX = 1f
            scaleY = 1f
            translationX = 0f
            translationY = 0f
            return
        }

        val baseTransform = presentedViewportTransformBase ?: viewportTransform.also {
            presentedViewportTransformBase = it
        }
        val scaleRatio = presentedViewportTransform.safeScale / baseTransform.safeScale
        pivotX = 0f
        pivotY = 0f
        scaleX = scaleRatio
        scaleY = scaleRatio
        translationX = (
            (baseTransform.screenOriginDocumentX - presentedViewportTransform.screenOriginDocumentX) *
                presentedViewportTransform.safeScale.toDouble()
            ).toFloat()
        translationY = if (presentedViewportTransform.invertYAxis) {
            (
                (presentedViewportTransform.screenOriginDocumentY - baseTransform.screenOriginDocumentY) *
                    presentedViewportTransform.safeScale.toDouble()
                ).toFloat()
        } else {
            (
                (baseTransform.screenOriginDocumentY - presentedViewportTransform.screenOriginDocumentY) *
                    presentedViewportTransform.safeScale.toDouble()
                ).toFloat()
        }
    }

    fun updateSelection(state: SelectionOverlayState, previewRenderer: ((Canvas) -> Unit)? = null) {
        this.selectionBounds = state.bounds
        this.selectionTransform = state.transform
        this.previewBaseTransform = state.previewBaseTransform
        this.lassoPoints = state.lassoPoints
        this.previewVisible = state.previewVisible
        this.displayScale = state.displayScale.coerceAtLeast(0.001f)
        this.edgeResizeEnabled = state.edgeResizeEnabled
        this.previewRenderer = previewRenderer
        invalidate()
    }

    fun clearSelection() {
        selectionBounds = null
        selectionTransform = SelectionTransform()
        previewBaseTransform = null
        lassoPoints = emptyList()
        previewVisible = false
        previewRenderer = null
        edgeResizeEnabled = true
        invalidate()
    }

    internal fun selectionHandleScreenPoint(handle: SelectionHandle): Offset? {
        if (!edgeResizeEnabled && handle.isEdgeResizeHandle()) return null
        val bounds = selectionBounds ?: return null
        val positions = selectionHandlePositions(
            bounds,
            selectionTransform,
            SELECTION_ROTATION_HANDLE_OFFSET_PX / displayScale,
        )
        val documentPoint = when (handle) {
            SelectionHandle.TOP_LEFT -> positions.topLeft
            SelectionHandle.TOP_CENTER -> positions.topCenter
            SelectionHandle.TOP_RIGHT -> positions.topRight
            SelectionHandle.RIGHT_CENTER -> positions.rightCenter
            SelectionHandle.BOTTOM_RIGHT -> positions.bottomRight
            SelectionHandle.BOTTOM_CENTER -> positions.bottomCenter
            SelectionHandle.BOTTOM_LEFT -> positions.bottomLeft
            SelectionHandle.LEFT_CENTER -> positions.leftCenter
            SelectionHandle.ROTATE -> positions.rotation
            SelectionHandle.MOVE -> positions.center
            SelectionHandle.NONE -> return null
        }
        val coordinates = floatArrayOf(documentPoint.x, documentPoint.y)
        viewportTransform.documentToScreenMatrix().mapPoints(coordinates)
        return Offset(coordinates[0], coordinates[1])
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        return onLassoTouchEvent?.invoke(event) ?: false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val strokeScale = 1f / displayScale
        selectionPaint.strokeWidth = 2f * strokeScale
        lassoPaint.strokeWidth = 3f * strokeScale
        handleStrokePaint.strokeWidth = 1f * strokeScale
        connectorPaint.strokeWidth = 1f * strokeScale

        canvas.save()
        canvas.concat(transformMatrix)

        if (previewVisible) {
            canvas.save()
            selectionBounds?.let { bounds ->
                val currentMatrix = buildSelectionMatrix(bounds, selectionTransform)
                val baseTransform = previewBaseTransform
                if (baseTransform == null) {
                    canvas.concat(currentMatrix)
                } else {
                    buildSelectionDeltaMatrix(bounds, baseTransform, selectionTransform)?.let(canvas::concat)
                }
            }
            previewRenderer?.invoke(canvas)
            canvas.restore()
        }

        if (lassoPoints.isNotEmpty()) {
            drawLasso(canvas)
        }

        val bounds = selectionBounds
        if (bounds != null) {
            val matrix = buildSelectionMatrix(bounds, selectionTransform)
            drawSelectionChrome(canvas, bounds, matrix, strokeScale)
        }

        canvas.restore()
    }

    private fun drawSelectionChrome(
        canvas: Canvas,
        bounds: SelectionBounds,
        matrix: Matrix,
        strokeScale: Float
    ) {
        val path = buildSelectionPath(bounds, matrix)
        canvas.drawPath(path, selectionFillPaint)
        canvas.drawPath(path, selectionPaint)

        val rotationHandleOffset = SELECTION_ROTATION_HANDLE_OFFSET_PX * strokeScale
        val handleRadius = 7f * strokeScale
        val positions = selectionHandlePositions(bounds, selectionTransform, rotationHandleOffset)

        canvas.drawLine(positions.topCenter.x, positions.topCenter.y, positions.rotation.x, positions.rotation.y, connectorPaint)
        drawHandle(canvas, positions.topLeft, handleRadius)
        drawHandle(canvas, positions.topRight, handleRadius)
        drawHandle(canvas, positions.bottomRight, handleRadius)
        drawHandle(canvas, positions.bottomLeft, handleRadius)
        if (edgeResizeEnabled) {
            drawHandle(canvas, positions.topCenter, handleRadius)
            drawHandle(canvas, positions.rightCenter, handleRadius)
            drawHandle(canvas, positions.bottomCenter, handleRadius)
            drawHandle(canvas, positions.leftCenter, handleRadius)
        }
        drawHandle(canvas, positions.rotation, handleRadius * 0.95f)
    }

    private fun drawHandle(canvas: Canvas, point: Offset, radius: Float) {
        canvas.drawCircle(point.x, point.y, radius, handleFillPaint)
        canvas.drawCircle(point.x, point.y, radius, handleStrokePaint)
    }

    private fun drawLasso(canvas: Canvas) {
        if (lassoPoints.size == 1) {
            val point = lassoPoints[0]
            canvas.drawCircle(point.x, point.y, 18f / displayScale, lassoPaint)
            return
        }
        lassoPath.reset()
        lassoPath.moveTo(lassoPoints[0].x, lassoPoints[0].y)
        for (index in 1 until lassoPoints.size) {
            val point = lassoPoints[index]
            lassoPath.lineTo(point.x, point.y)
        }
        canvas.drawPath(lassoPath, lassoPaint)
    }
}
