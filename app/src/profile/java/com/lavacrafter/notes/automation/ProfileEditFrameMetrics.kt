// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import android.view.Choreographer
import com.lavacrafter.notes.performance.CanvasPerformanceMetrics
import com.lavacrafter.notes.performance.HistoryEditFrameRecorder
import org.json.JSONArray
import org.json.JSONObject

/** Bounded raw Window evidence, not a claim that an input frame is edit-effective or presented. */
internal class ProfileEditFrameMetrics(private val window: Window) : AutoCloseable {
    private val thread = HandlerThread("profile-edit-frames")
    private val lock = Any()
    private val records = ArrayList<JSONObject>()
    private var overflow = 0
    private var closed = false
    private val evidenceRecorder: HistoryEditFrameRecorder
    private val vsyncCallback = object : Choreographer.VsyncCallback {
        override fun onVsync(frame: Choreographer.FrameData) {
            if (closed) return
            CanvasPerformanceMetrics.editFrames?.let {
                it.callbackFrameTimeNanos = frame.frameTimeNanos
                it.preferredTimelineId = frame.preferredFrameTimeline.vsyncId
            }
            Choreographer.getInstance().postVsyncCallback(this)
        }
    }
    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, drops ->
        val row = JSONObject().apply {
            put("intendedVsyncNanos", metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP))
            put("actualVsyncNanos", metrics.getMetric(FrameMetrics.VSYNC_TIMESTAMP))
            put("timelineId", if (Build.VERSION.SDK_INT >= 36) metrics.getMetric(FrameMetrics.FRAME_TIMELINE_VSYNC_ID) else -1L)
            put("totalNanos", metrics.getMetric(FrameMetrics.TOTAL_DURATION))
            put("drawNanos", metrics.getMetric(FrameMetrics.DRAW_DURATION))
            put("layoutNanos", metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION))
            put("syncNanos", metrics.getMetric(FrameMetrics.SYNC_DURATION))
            put("commandNanos", metrics.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION))
            put("gpuNanos", if (Build.VERSION.SDK_INT >= 31) metrics.getMetric(FrameMetrics.GPU_DURATION) else -1L)
            put("dropped", drops)
        }
        synchronized(lock) { if (records.size < 8192) records += row else overflow++ }
    }

    init {
        CanvasPerformanceMetrics.enableEditFrames(true)
        evidenceRecorder = checkNotNull(CanvasPerformanceMetrics.editFrames)
        thread.start()
        window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper))
        Choreographer.getInstance().postVsyncCallback(vsyncCallback)
    }

    fun export(): JSONObject = synchronized(lock) {
        val recorder = evidenceRecorder
        val evidence = recorder.snapshot()
        JSONObject().put("schemaVersion", 1).put("measurementVersion", "profile-edit-frame-warm-calibration-v4")
            .put("initialRasterPolicy", "current-joint-high-observed-before-input-no-cache-flush")
            .put("scope", "single-pane-production-pdf-ink-edit-navigation-descriptive")
            .put("overflowCount", overflow).put("rawFrames", JSONArray(records.toList()))
            .put("editEffectiveFrameIdentified", false).put("performanceGateEligible", false)
            .put("historyDrawOverflowCount", recorder.overflowCount)
            .put("historyDraws", JSONArray(evidence.first.map { d -> JSONObject().apply {
                put("noteId", d.noteId); put("branchId", d.branchId ?: JSONObject.NULL); put("revision", d.revision)
                put("frameToken", d.frameToken ?: JSONObject.NULL); put("callbackFrameTimeNanos", d.callbackFrameTimeNanos)
                put("preferredTimelineId", d.preferredTimelineId); put("startedNanos", d.startedNanos); put("endedNanos", d.endedNanos)
                put("prepareNanos", d.prepareNanos); put("renderNanos", d.renderNanos); put("hardware", d.hardware)
                put("targetStrokeId", d.targetStrokeId ?: JSONObject.NULL); put("targetPresent", d.targetPresent ?: JSONObject.NULL)
                put("fullCaptureCount", d.fullCaptureCount); put("deltaCaptureCount", d.deltaCaptureCount)
                put("hiddenStrokeIdCount", d.hiddenStrokeIdCount)
            } }))
            .put("edits", JSONArray(evidence.second.map { e -> JSONObject().apply {
                put("noteId", e.noteId); put("branchId", e.branchId ?: JSONObject.NULL)
                put("beforeRevision", e.beforeRevision); put("afterRevision", e.afterRevision)
                put("startedNanos", e.startedNanos); put("endedNanos", e.endedNanos); put("targetRemoved", e.targetRemoved)
                put("targetStrokeId", e.targetStrokeId ?: JSONObject.NULL)
            } }))
    }

    fun awaitClosed() {
        thread.join(2_000L)
        check(!thread.isAlive) { "Frame metrics collector did not drain" }
    }

    override fun close() {
        closed = true
        CanvasPerformanceMetrics.enableEditFrames(false)
        Choreographer.getInstance().removeVsyncCallback(vsyncCallback)
        window.removeOnFrameMetricsAvailableListener(listener)
        thread.quitSafely()
    }
}
