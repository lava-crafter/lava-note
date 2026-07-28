package com.lavacrafter.notes.canvas.history

import android.os.Handler
import android.os.Looper
import com.lavacrafter.notes.HistoryCanvasView
import com.lavacrafter.notes.canvas.logCanvasDebug
import com.lavacrafter.notes.ink.HistoryInvalidationScope

internal class CanvasHistoryRedrawBridge(
    private val historyCanvasViewProvider: () -> HistoryCanvasView?,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val redrawRunnable = Runnable { runPendingRedraw() }

    @Volatile
    private var redrawScheduled = false

    @Volatile
    private var pendingReason: String? = null
    private var pendingInvalidationScope: HistoryInvalidationScope? = null

    fun recordInvalidation(invalidationScope: HistoryInvalidationScope) {
        val record: () -> Unit = {
            historyCanvasViewProvider()?.recordHistoryInvalidation(invalidationScope)
            Unit
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            record()
        } else {
            mainHandler.post(record)
        }
    }

    fun requestRedraw(
        reason: String = "unspecified",
        immediate: Boolean = false,
        invalidationScope: HistoryInvalidationScope = HistoryInvalidationScope.Full,
    ) {
        if (immediate) {
            val scopeToRun = synchronized(this) {
                val pendingScope = pendingInvalidationScope ?: HistoryInvalidationScope.None
                pendingReason = null
                pendingInvalidationScope = null
                redrawScheduled = false
                mainHandler.removeCallbacks(redrawRunnable)
                pendingScope.merge(invalidationScope)
            }
            logCanvasDebug("CanvasHistoryRedrawBridge") { "requestRedraw immediate reason=$reason" }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                runRedraw(reason, scopeToRun)
            } else {
                mainHandler.post { runRedraw(reason, scopeToRun) }
            }
            return
        }

        val shouldSchedule = synchronized(this) {
            pendingReason = reason
            pendingInvalidationScope = mergeScope(pendingInvalidationScope, invalidationScope)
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
        requestRedraw(reason = "strokes-committed")
    }

    fun onStrokesErased() {
        requestRedraw(reason = "strokes-erased")
    }

    fun onSelectionMutated() {
        requestRedraw(reason = "selection-mutated")
    }

    private fun runPendingRedraw() {
        val pending = synchronized(this) {
            redrawScheduled = false
            val reason = pendingReason ?: "unspecified"
            val scope = pendingInvalidationScope ?: HistoryInvalidationScope.Full
            pendingReason = null
            pendingInvalidationScope = null
            reason to scope
        }
        runRedraw(pending.first, pending.second)
    }

    private fun runRedraw(reason: String, invalidationScope: HistoryInvalidationScope) {
        val historyCanvasView = historyCanvasViewProvider() ?: return
        logCanvasDebug("CanvasHistoryRedrawBridge") { "rebuildHistory reason=$reason" }
        historyCanvasView.rebuildHistory(invalidationScope)
    }

    private fun mergeScope(
        left: HistoryInvalidationScope?,
        right: HistoryInvalidationScope,
    ): HistoryInvalidationScope {
        return left?.merge(right) ?: right
    }
}
