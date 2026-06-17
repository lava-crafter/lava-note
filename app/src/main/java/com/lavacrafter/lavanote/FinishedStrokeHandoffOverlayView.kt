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
import android.graphics.RectF
import android.os.SystemClock
import android.util.Size
import android.util.AttributeSet
import android.util.Log
import android.view.MotionEvent
import android.view.View
import androidx.ink.brush.ExperimentalInkCustomBrushApi
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.canvas.ENABLE_LONG_NOTE_INK_EXPERIMENT_LOGS
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout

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
        val renderedStrokeIds = linkedSetOf<Int>()
        handoffStrokes.values.forEach { handoffStroke ->
            if (drawStroke(canvas, handoffStroke.stroke, visibleRect)) {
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
        val strokeToScreenMatrix = StrokeSpaceHelper.strokeToScreenMatrix(stroke, pageRect, viewportTransform)
            ?: return false
        val strokeScreenBounds = StrokeSpaceHelper.strokeBoundsInScreen(
            stroke = stroke,
            pageRect = pageRect,
            viewportTransform = viewportTransform,
        )
        val saveCount = canvas.save()
        try {
            canvas.concat(strokeToScreenMatrix)
            if (pageRect != null) {
                canvas.clipRect(StrokeSpaceHelper.pageBoundsInStrokeSpace(stroke.coordinateSpace, pageRect))
            }
            strokeRenderer.draw(canvas, stroke.inkStroke, strokeToScreenMatrix, 0f)
            logHandoffStrokeDraw(stroke, pageRect, bounds, strokeScreenBounds, visibleRect)
            return true
        } catch (e: RuntimeException) {
            Log.w(TAG, "CanvasStrokeRenderer failed for handoff strokeId=${stroke.id}; skipping stroke", e)
            return false
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    private fun trimOverflowIfNeeded() {
        if (handoffStrokes.size > MAX_HANDOFF_STROKES_WARNING_THRESHOLD) {
            Log.w(
                TAG,
                "handoff backlog exceeded soft limit size=${handoffStrokes.size}; retaining strokes until history-confirmed"
            )
        }
    }

    private fun scheduleFailsafeRemoval() {
        removeCallbacks(failsafeRunnable)
        postDelayed(failsafeRunnable, MAX_HANDOFF_AGE_WARNING_MS)
    }

    private fun removeExpiredStrokes() {
        if (handoffStrokes.isEmpty()) {
            return
        }
        val now = SystemClock.uptimeMillis()
        val expiredIds = handoffStrokes.values
            .filter { now - it.addedAtUptimeMillis >= MAX_HANDOFF_AGE_WARNING_MS }
            .map { it.stroke.id }
        if (expiredIds.isNotEmpty()) {
            Log.w(TAG, "handoff strokes expired but retained until history-confirmed strokeIds=$expiredIds")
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

    private fun logHandoffStrokeDraw(
        stroke: Stroke,
        pageRect: RectF?,
        documentBounds: RectF?,
        screenBounds: RectF?,
        visibleRect: RectF?,
    ) {
        if ((!(BuildConfig.DEBUG || ENABLE_LONG_NOTE_INK_EXPERIMENT_LOGS)) || stroke.coordinateSpace != com.lavacrafter.notes.model.StrokeCoordinateSpace.PageLocal) {
            return
        }
        Log.d(
            LONG_NOTE_INK_EXPERIMENT_TAG,
            "handoffOverlay: strokeId=${stroke.id} pageIndex=${stroke.pageIndex} coordinateSpace=${stroke.coordinateSpace} pointCount=${stroke.points.size} pageRect=$pageRect viewportScale=${viewportTransform.safeScale} viewportOrigin=(${viewportTransform.screenOriginDocumentX},${viewportTransform.screenOriginDocumentY}) visibleRect=$visibleRect ownBounds=${StrokeSpaceHelper.strokeBoundsInOwnSpace(stroke)} documentBounds=$documentBounds screenBounds=$screenBounds"
        )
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
        const val MAX_HANDOFF_STROKES_WARNING_THRESHOLD = 64
        const val MAX_HANDOFF_AGE_WARNING_MS = 3_000L
    }
}
