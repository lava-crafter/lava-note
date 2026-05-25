package com.lavacrafter.notes.canvas.history

import android.os.Handler
import android.os.Looper
import com.lavacrafter.notes.HistoryCanvasView
import com.lavacrafter.notes.canvas.logCanvasDebug

internal class CanvasHistoryRedrawBridge(
    private val historyCanvasViewProvider: () -> HistoryCanvasView?,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val redrawRunnable = Runnable { runPendingRedraw() }

    @Volatile
    private var redrawScheduled = false

    @Volatile
    private var pendingReason: String? = null

    fun requestRedraw(reason: String = "unspecified", immediate: Boolean = false) {
        if (immediate) {
            synchronized(this) {
                pendingReason = reason
                redrawScheduled = false
                mainHandler.removeCallbacks(redrawRunnable)
            }
            logCanvasDebug("CanvasHistoryRedrawBridge") { "requestRedraw immediate reason=$reason" }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                runRedraw(reason)
            } else {
                mainHandler.post { runRedraw(reason) }
            }
            return
        }

        val shouldSchedule = synchronized(this) {
            pendingReason = reason
            if (redrawScheduled) {
                false
            } else {
                redrawScheduled = true
                true
            }
        }
        logCanvasDebug("CanvasHistoryRedrawBridge") { "requestRedraw scheduled reason=$reason shouldSchedule=$shouldSchedule" }
        if (shouldSchedule) {
            mainHandler.postDelayed(redrawRunnable, 16L)
        }
    }

    fun onStrokesCommitted() {
        requestRedraw(reason = "strokes-committed", immediate = true)
    }

    fun onStrokesErased() {
        requestRedraw(reason = "strokes-erased")
    }

    fun onSelectionMutated() {
        requestRedraw(reason = "selection-mutated")
    }

    private fun runPendingRedraw() {
        val reason = synchronized(this) {
            redrawScheduled = false
            pendingReason.also { pendingReason = null }
        } ?: "unspecified"
        runRedraw(reason)
    }

    private fun runRedraw(reason: String) {
        val historyCanvasView = historyCanvasViewProvider() ?: return
        logCanvasDebug("CanvasHistoryRedrawBridge") { "rebuildHistory reason=$reason" }
        historyCanvasView.rebuildHistory()
    }
}
