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
import android.graphics.Matrix
import android.graphics.RectF
import android.os.SystemClock
import android.util.Size
import android.util.AttributeSet
import android.util.Log
import android.view.MotionEvent
import android.view.View
import androidx.ink.brush.ExperimentalInkCustomBrushApi
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.StrokeCoordinateSpace

@OptIn(ExperimentalInkCustomBrushApi::class)
internal class FinishedStrokeHandoffOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {
    private data class HandoffStroke(
        val stroke: Stroke,
        val addedAtUptimeMillis: Long,
    )

    private val strokeRenderer = CanvasStrokeRenderer.create()
    private val handoffStrokes = LinkedHashMap<Int, HandoffStroke>()
    private val failsafeRunnable = Runnable { removeExpiredStrokes() }

    var onRenderedStrokeIds: ((Set<Int>) -> Unit)? = null

    private var presentedViewportTransformBase: CanvasViewportTransform? = null

    var viewportTransform: CanvasViewportTransform = CanvasViewportTransform(1f, 0f, 0f)
        set(value) {
            if (field == value) return
            field = value
            postInvalidateOnAnimation()
        }

    var viewportRect: RectF? = null
        set(value) {
            if (field == value) return
            field = value?.let { RectF(it) }
            postInvalidateOnAnimation()
        }

    var pageLayout: PageLayout? = null
        set(value) {
            if (samePageLayout(field, value)) return
            field = value
            postInvalidateOnAnimation()
        }

    init {
        setWillNotDraw(false)
        setLayerType(LAYER_TYPE_HARDWARE, null)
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
        translationX = presentedViewportTransform.offsetX - (baseTransform.offsetX * scaleRatio)
        translationY = presentedViewportTransform.offsetY - (baseTransform.offsetY * scaleRatio)
    }

    fun addStroke(stroke: Stroke) {
        handoffStrokes[stroke.id] = HandoffStroke(
            stroke = stroke,
            addedAtUptimeMillis = SystemClock.uptimeMillis(),
        )
        trimOverflowIfNeeded()
        scheduleFailsafeRemoval()
        postInvalidateOnAnimation()
    }

    fun removeStroke(strokeId: Int) {
        if (handoffStrokes.remove(strokeId) != null) {
            postInvalidateOnAnimation()
        }
        cancelFailsafeIfIdle()
    }

    fun removeStrokes(strokeIds: Set<Int>) {
        var changed = false
        strokeIds.forEach { strokeId ->
            changed = handoffStrokes.remove(strokeId) != null || changed
        }
        if (changed) {
            postInvalidateOnAnimation()
        }
        cancelFailsafeIfIdle()
    }

    fun clearStrokes() {
        if (handoffStrokes.isEmpty()) {
            return
        }
        handoffStrokes.clear()
        removeCallbacks(failsafeRunnable)
        postInvalidateOnAnimation()
    }

    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (handoffStrokes.isEmpty()) {
            return
        }

        val visibleRect = viewportRect
        val documentToScreenMatrix = viewportTransform.documentToScreenMatrix()
        val renderedStrokeIds = linkedSetOf<Int>()
        handoffStrokes.values.forEach { handoffStroke ->
            if (drawStroke(canvas, handoffStroke.stroke, visibleRect, documentToScreenMatrix)) {
                renderedStrokeIds += handoffStroke.stroke.id
            }
        }
        if (renderedStrokeIds.isNotEmpty()) {
            onRenderedStrokeIds?.invoke(renderedStrokeIds)
        }
    }

    override fun onDetachedFromWindow() {
        setViewportTransformPresentation(null)
        clearStrokes()
        super.onDetachedFromWindow()
    }

    private fun drawStroke(
        canvas: Canvas,
        stroke: Stroke,
        visibleRect: RectF?,
        documentToScreenMatrix: Matrix,
    ): Boolean {
        val pageRect = StrokeSpaceHelper.resolvePageRect(
            stroke = stroke,
            pageLayout = pageLayout,
            canvasDimensions = Size(width.coerceAtLeast(1), height.coerceAtLeast(1)),
        )
        val bounds = StrokeSpaceHelper.strokeBoundsInDocument(stroke, pageRect)
        if (visibleRect != null && bounds != null && !intersects(bounds, visibleRect)) {
            return false
        }

        if (visibleRect != null && pageRect != null && !intersects(pageRect, visibleRect)) {
            return false
        }
        val saveCount = canvas.save()
        try {
            canvas.concat(documentToScreenMatrix)
            if (pageRect != null) {
                canvas.clipRect(pageRect)
            }
            if (stroke.coordinateSpace == StrokeCoordinateSpace.PageLocal && pageRect != null) {
                canvas.translate(pageRect.left, pageRect.top)
            }
            strokeRenderer.draw(canvas, stroke.inkStroke, documentToScreenMatrix, 0f)
            return true
        } catch (e: RuntimeException) {
            Log.w(TAG, "CanvasStrokeRenderer failed for handoff strokeId=${stroke.id}; skipping stroke", e)
            return false
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    private fun trimOverflowIfNeeded() {
        while (handoffStrokes.size > MAX_HANDOFF_STROKES) {
            val oldestId = handoffStrokes.keys.firstOrNull() ?: return
            handoffStrokes.remove(oldestId)
            Log.w(TAG, "trimOverflowIfNeeded: removed oldest handoff strokeId=$oldestId")
        }
    }

    private fun scheduleFailsafeRemoval() {
        removeCallbacks(failsafeRunnable)
        postDelayed(failsafeRunnable, MAX_HANDOFF_AGE_MS)
    }

    private fun removeExpiredStrokes() {
        if (handoffStrokes.isEmpty()) {
            return
        }
        val now = SystemClock.uptimeMillis()
        val expiredIds = handoffStrokes.values
            .filter { now - it.addedAtUptimeMillis >= MAX_HANDOFF_AGE_MS }
            .map { it.stroke.id }
        if (expiredIds.isNotEmpty()) {
            expiredIds.forEach { strokeId -> handoffStrokes.remove(strokeId) }
            Log.w(TAG, "removeExpiredStrokes: removed expired handoff strokeIds=$expiredIds")
            postInvalidateOnAnimation()
        }
        if (handoffStrokes.isNotEmpty()) {
            scheduleFailsafeRemoval()
        }
    }

    private fun cancelFailsafeIfIdle() {
        if (handoffStrokes.isEmpty()) {
            removeCallbacks(failsafeRunnable)
        }
    }

    private fun intersects(left: RectF, right: RectF): Boolean {
        return left.left < right.right && left.right > right.left && left.top < right.bottom && left.bottom > right.top
    }

    private fun samePageLayout(left: PageLayout?, right: PageLayout?): Boolean {
        if (left === right) return true
        if (left == null || right == null) return false
        return left.renderSignature == right.renderSignature &&
            left.pageCount == right.pageCount &&
            left.documentWidthPx == right.documentWidthPx &&
            left.documentHeightPx == right.documentHeightPx
    }

    private companion object {
        const val TAG = "FinishedHandoffOverlay"
        const val MAX_HANDOFF_STROKES = 64
        const val MAX_HANDOFF_AGE_MS = 3_000L
    }
}
