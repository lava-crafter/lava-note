// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.util.Log
import android.view.MotionEvent
import androidx.ink.authoring.InProgressStrokesView
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import com.lavacrafter.notes.canvas.WorkspaceInputTrace
import com.lavacrafter.notes.canvas.viewport.toInProgressStrokeMaskPath

internal class LowLatencyInProgressStrokesHost(context: Context) : android.widget.FrameLayout(context) {
    private var lastClipRect: Rect? = null
    private var lastMaskWidth = -1
    private var lastMaskHeight = -1
    private var lastMaskVisibleBounds: Rect? = null
    private var lastMaskOcclusionBounds: List<Rect> = emptyList()
    private var lastLoggedSurfaceState: String? = null
    var lastClipStateInvalid: Boolean = false

    val inProgressView: InProgressStrokesView = InProgressStrokesView(context).apply {
        setBackgroundColor(Color.TRANSPARENT)
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    init {
        clipChildren = false
        clipToPadding = false
        addView(inProgressView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        inProgressView.eagerInit()
    }

    fun setClipRect(value: Rect?) {
        if (lastClipRect != value) {
            lastClipRect = value?.let { Rect(it) }
            inProgressView.clipBounds = value
        }
    }

    /**
     * Clips the ink layer to the stroke's page as soon as the stroke starts. Waiting for the next composition left the
     * whole stroke unclipped on device: the composition that applies [setClipRect] did not run while the pen was down,
     * so ink past the page edge showed until the hand-off (Phase 10 record §9).
     */
    fun applyStrokeClip(clip: Rect?) {
        val valid = clip?.takeUnless { it.isEmpty || it.right <= 0 || it.bottom <= 0 || it.left >= width || it.top >= height }
        // A finished stroke that history has not taken over yet is still drawn here, inside the clip it started with.
        // Keep that area too, or a stroke that starts on another page cuts it out until the hand-off (PR #162 review).
        val held = lastClipRect
        val applied = if (valid != null && held != null && held != valid && inProgressView.getFinishedStrokes().isNotEmpty()) {
            Rect(valid).apply { union(held) }
        } else {
            valid
        }
        setClipRect(applied)
        updateMaskPath(applied, lastMaskOcclusionBounds)
    }

    fun updateMaskPath(visibleBounds: Rect?, occlusionBounds: List<Rect>) {
        if (lastMaskWidth == width &&
            lastMaskHeight == height &&
            lastMaskVisibleBounds == visibleBounds &&
            lastMaskOcclusionBounds == occlusionBounds
        ) {
            return
        }
        lastMaskWidth = width
        lastMaskHeight = height
        lastMaskVisibleBounds = visibleBounds?.let(::Rect)
        lastMaskOcclusionBounds = occlusionBounds.map(::Rect)
        inProgressView.maskPath = visibleBounds.toInProgressStrokeMaskPath(
            viewWidth = width,
            viewHeight = height,
            occlusionBounds = occlusionBounds,
        )
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        updateMaskPath(lastMaskVisibleBounds, lastMaskOcclusionBounds)
    }

    fun render() {
        inProgressView.postInvalidateOnAnimation()
    }

    fun recordSurfaceState(noteId: Long, shouldRender: Boolean, clipRect: Rect?) {
        if (!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) return
        val state = "noteId=$noteId shouldRender=$shouldRender clip=$clipRect " +
            "host=${viewState()} ink=${inProgressView.viewState()}"
        if (state != lastLoggedSurfaceState) {
            lastLoggedSurfaceState = state
            Log.d(LONG_NOTE_INK_EXPERIMENT_TAG, "lowLatencyHostState: $state")
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        logLifecycle("attached")
    }

    override fun onDetachedFromWindow() {
        logLifecycle("detached")
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (shouldLogTouch(event)) {
            Log.d(LONG_NOTE_INK_EXPERIMENT_TAG, "lowLatencyHostDispatch: phase=enter ${touchState(event)}")
        }
        val handled = super.dispatchTouchEvent(event)
        if (shouldLogTouch(event)) {
            Log.d(LONG_NOTE_INK_EXPERIMENT_TAG, "lowLatencyHostDispatch: phase=exit handled=$handled ${touchState(event)}")
        }
        return handled
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        val intercepted = super.onInterceptTouchEvent(event)
        if (shouldLogTouch(event)) {
            Log.d(
                LONG_NOTE_INK_EXPERIMENT_TAG,
                "lowLatencyHostIntercept: intercepted=$intercepted ${touchState(event)}",
            )
        }
        return intercepted
    }

    private fun logLifecycle(event: String) {
        if (!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) return
        Log.d(
            LONG_NOTE_INK_EXPERIMENT_TAG,
            "lowLatencyHostLifecycle: event=$event host=${viewState()} ink=${inProgressView.viewState()}",
        )
    }

    private fun shouldLogTouch(event: MotionEvent): Boolean {
        if (!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) return false
        return WorkspaceInputTrace.isBoundaryEvent(event)
    }

    private fun touchState(event: MotionEvent): String {
        return "${WorkspaceInputTrace.eventSummary(event)} host@${System.identityHashCode(this)} " +
            "ink@${System.identityHashCode(inProgressView)} host=${viewState()} ink=${inProgressView.viewState()}"
    }

    private fun android.view.View.viewState(): String {
        return "attached=$isAttachedToWindow visibility=$visibility alpha=$alpha " +
            "bounds=[$left,$top,$right,$bottom] size=${width}x$height"
    }
}
