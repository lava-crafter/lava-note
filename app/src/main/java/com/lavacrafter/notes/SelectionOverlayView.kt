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
import com.lavacrafter.notes.data.ImageCropRect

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
    private var cropFullBounds: SelectionBounds? = null
    private var cropRect = ImageCropRect()
    private var cropRotation = 0f
    private var cropPageBounds: android.graphics.RectF? = null
    private val cropShadePaint = Paint().apply { color = android.graphics.Color.argb(128, 0, 0, 0) }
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
        cropFullBounds = null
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
        cropFullBounds?.let { full ->
            val point = cropHandlePoints(full)[handle] ?: return null
            val coordinates = floatArrayOf(point.x, point.y)
            Matrix().apply { setRotate(cropRotation, full.centerX, full.centerY) }.mapPoints(coordinates)
            return viewportTransform.documentToScreen(Offset(coordinates[0], coordinates[1]))
        }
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

        cropFullBounds?.let { full ->
            drawCrop(canvas, full, strokeScale)
            canvas.restore()
            return
        }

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

    fun setImageCrop(fullBounds: SelectionBounds?, crop: ImageCropRect = ImageCropRect(), rotation: Float = 0f, pageBounds: android.graphics.RectF? = null) {
        cropFullBounds = fullBounds
        cropRect = crop
        cropRotation = rotation
        cropPageBounds = pageBounds
        if (fullBounds != null) displayScale = viewportTransform.safeScale
        invalidate()
    }

    private fun cropHandlePoints(full: SelectionBounds): Map<SelectionHandle, Offset> {
        val left = full.left + cropRect.left * full.width
        val right = full.left + cropRect.right * full.width
        val top = full.top + cropRect.top * full.height
        val bottom = full.top + cropRect.bottom * full.height
        return mapOf(
            SelectionHandle.TOP_LEFT to Offset(left, top),
            SelectionHandle.TOP_CENTER to Offset((left + right) * 0.5f, top),
            SelectionHandle.TOP_RIGHT to Offset(right, top),
            SelectionHandle.RIGHT_CENTER to Offset(right, (top + bottom) * 0.5f),
            SelectionHandle.BOTTOM_RIGHT to Offset(right, bottom),
            SelectionHandle.BOTTOM_CENTER to Offset((left + right) * 0.5f, bottom),
            SelectionHandle.BOTTOM_LEFT to Offset(left, bottom),
            SelectionHandle.LEFT_CENTER to Offset(left, (top + bottom) * 0.5f),
        )
    }

    private fun drawCrop(canvas: Canvas, full: SelectionBounds, strokeScale: Float) {
        canvas.save()
        cropPageBounds?.let { canvas.clipRect(it) }
        canvas.rotate(cropRotation, full.centerX, full.centerY)
        val left = full.left + cropRect.left * full.width
        val top = full.top + cropRect.top * full.height
        val right = full.left + cropRect.right * full.width
        val bottom = full.top + cropRect.bottom * full.height
        val shade = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addRect(full.left, full.top, full.right, full.bottom, Path.Direction.CW)
            addRect(left, top, right, bottom, Path.Direction.CW)
        }
        canvas.drawPath(shade, cropShadePaint)
        canvas.restore()
        canvas.save()
        canvas.rotate(cropRotation, full.centerX, full.centerY)
        canvas.drawRect(left, top, right, bottom, selectionPaint)
        cropHandlePoints(full).values.forEach { drawHandle(canvas, it, 7f * strokeScale) }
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
