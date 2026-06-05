package com.lavacrafter.notes.canvas.history

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.lavacrafter.notes.BuildConfig

internal interface HistoryRedrawScheduler {
    fun requestRedraw(reason: String)

    fun requestRedrawAfterInputIdle(reason: String)

    fun flushNow(reason: String)

    fun onRealtimeInputStarted()

    fun onRealtimeInputEnded()
}

internal interface HistoryRedrawCallbackDispatcher {
    fun postDelayed(runnable: Runnable, delayMs: Long)

    fun removeCallbacks(runnable: Runnable)
}

private class MainThreadHistoryRedrawCallbackDispatcher : HistoryRedrawCallbackDispatcher {
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun postDelayed(runnable: Runnable, delayMs: Long) {
        mainHandler.postDelayed(runnable, delayMs)
    }

    override fun removeCallbacks(runnable: Runnable) {
        mainHandler.removeCallbacks(runnable)
    }
}

internal class CoalescingHistoryRedrawScheduler(
    private val onScheduledRedraw: (String) -> Unit,
    private val onImmediateRedraw: (String) -> Unit = onScheduledRedraw,
    private val normalCoalesceDelayMs: Long = DEFAULT_NORMAL_COALESCE_DELAY_MS,
    private val inputIdleDelayMs: Long = DEFAULT_INPUT_IDLE_DELAY_MS,
    private val maxIdleDelayMs: Long = DEFAULT_MAX_IDLE_DELAY_MS,
    private val callbackDispatcher: HistoryRedrawCallbackDispatcher = MainThreadHistoryRedrawCallbackDispatcher(),
    private val clock: () -> Long = { SystemClock.uptimeMillis() },
) : HistoryRedrawScheduler {
    constructor(bridge: CanvasHistoryRedrawBridge) : this(
        onScheduledRedraw = { reason -> bridge.requestRedraw(reason = reason, immediate = true) },
        onImmediateRedraw = { reason -> bridge.requestRedraw(reason = reason, immediate = true) },
    )

    private val normalRedrawRunnable = Runnable { runNormalRedraw() }
    private val idleRedrawRunnable = Runnable { runIdleRedraw() }

    private var realtimeInputActive: Boolean = false
    private var redrawScheduled: Boolean = false
    private var idleRedrawScheduled: Boolean = false
    private var pendingNormalReason: String? = null
    private var pendingIdleReason: String? = null
    private var firstPendingIdleUptimeMs: Long = NO_PENDING_IDLE_UPTIME_MS

    override fun requestRedraw(reason: String) {
        val resolution = synchronized(this) {
            pendingNormalReason = reason
            if (realtimeInputActive) {
                if (pendingIdleReason == null) {
                    pendingIdleReason = reason
                    firstPendingIdleUptimeMs = clock()
                }
                redrawScheduled = false
                idleRedrawScheduled = true
                RequestRedrawResolution.DeferToIdle(computeIdleDelayLocked(nowUptimeMs = clock()))
            } else if (redrawScheduled) {
                RequestRedrawResolution.NoOp
            } else {
                redrawScheduled = true
                RequestRedrawResolution.ScheduleNormal
            }
        }

        when (resolution) {
            RequestRedrawResolution.NoOp -> Unit
            RequestRedrawResolution.ScheduleNormal -> {
                callbackDispatcher.postDelayed(normalRedrawRunnable, normalCoalesceDelayMs)
            }
            is RequestRedrawResolution.DeferToIdle -> {
                callbackDispatcher.removeCallbacks(normalRedrawRunnable)
                callbackDispatcher.removeCallbacks(idleRedrawRunnable)
                callbackDispatcher.postDelayed(idleRedrawRunnable, resolution.delayMs)
            }
        }
    }

    override fun requestRedrawAfterInputIdle(reason: String) {
        synchronized(this) {
            if (pendingIdleReason == null) {
                firstPendingIdleUptimeMs = clock()
            }
            pendingIdleReason = reason
        }
        logDebug("historyRedrawScheduler: idle scheduled reason=$reason")
        rescheduleIdleRedraw()
    }

    override fun flushNow(reason: String) {
        synchronized(this) {
            clearPendingStateLocked()
        }
        callbackDispatcher.removeCallbacks(normalRedrawRunnable)
        callbackDispatcher.removeCallbacks(idleRedrawRunnable)
        onImmediateRedraw(reason)
    }

    override fun onRealtimeInputStarted() {
        val changed = synchronized(this) {
            val changed = !realtimeInputActive
            realtimeInputActive = true
            changed
        }
        if (changed) {
            logDebug("historyRealtime: started")
        }
        rescheduleIdleRedraw()
    }

    override fun onRealtimeInputEnded() {
        val changed = synchronized(this) {
            val changed = realtimeInputActive
            realtimeInputActive = false
            changed
        }
        if (changed) {
            logDebug("historyRealtime: ended")
        }
        rescheduleIdleRedraw()
    }

    private fun runNormalRedraw() {
        val result = synchronized(this) {
            redrawScheduled = false
            val normalReason = pendingNormalReason
            pendingNormalReason = null
            when {
                normalReason == null -> NormalRedrawResolution.NoOp
                realtimeInputActive -> {
                    if (pendingIdleReason == null) {
                        pendingIdleReason = normalReason
                        firstPendingIdleUptimeMs = clock()
                    }
                    idleRedrawScheduled = true
                    NormalRedrawResolution.DeferToIdle(computeIdleDelayLocked(nowUptimeMs = clock()))
                }
                pendingIdleReason == null -> NormalRedrawResolution.Run(
                    reason = normalReason,
                    cancelIdleRedraw = false,
                )
                else -> {
                    pendingIdleReason = null
                    firstPendingIdleUptimeMs = NO_PENDING_IDLE_UPTIME_MS
                    idleRedrawScheduled = false
                    NormalRedrawResolution.Run(
                        reason = normalReason,
                        cancelIdleRedraw = true,
                    )
                }
            }
        }

        when (result) {
            NormalRedrawResolution.NoOp -> Unit
            is NormalRedrawResolution.DeferToIdle -> {
                callbackDispatcher.removeCallbacks(idleRedrawRunnable)
                callbackDispatcher.postDelayed(idleRedrawRunnable, result.delayMs)
            }
            is NormalRedrawResolution.Run -> {
                if (result.cancelIdleRedraw) {
                    callbackDispatcher.removeCallbacks(idleRedrawRunnable)
                }
                onScheduledRedraw(result.reason)
            }
        }
    }

    private fun runIdleRedraw() {
        val result = synchronized(this) {
            val idleReason = pendingIdleReason
            if (idleReason == null) {
                idleRedrawScheduled = false
                IdleRedrawResolution.NoOp
            } else {
                val remainingMaxDelayMs = remainingIdleMaxDelayLocked(nowUptimeMs = clock())
                if (realtimeInputActive && remainingMaxDelayMs > 0L) {
                    idleRedrawScheduled = true
                    IdleRedrawResolution.Reschedule(remainingMaxDelayMs)
                } else {
                    idleRedrawScheduled = false
                    IdleRedrawResolution.Run(resolvePendingReasonLocked().also { clearPendingStateLocked() })
                }
            }
        }

        when (result) {
            IdleRedrawResolution.NoOp -> Unit
            is IdleRedrawResolution.Reschedule -> {
                callbackDispatcher.postDelayed(idleRedrawRunnable, result.delayMs)
            }
            is IdleRedrawResolution.Run -> {
                callbackDispatcher.removeCallbacks(normalRedrawRunnable)
                logDebug("historyRedrawScheduler: idle run reason=${result.reason}")
                onScheduledRedraw(result.reason)
            }
        }
    }

    private fun logDebug(message: String) {
        if (BuildConfig.DEBUG) {
            Log.d("LongNoteInk", message)
        }
    }

    private fun rescheduleIdleRedraw() {
        val delayMs = synchronized(this) {
            if (pendingIdleReason == null) {
                idleRedrawScheduled = false
                null
            } else {
                idleRedrawScheduled = true
                computeIdleDelayLocked(nowUptimeMs = clock())
            }
        }
        callbackDispatcher.removeCallbacks(idleRedrawRunnable)
        if (delayMs != null) {
            callbackDispatcher.postDelayed(idleRedrawRunnable, delayMs)
        }
    }

    private fun computeIdleDelayLocked(nowUptimeMs: Long): Long {
        val remainingMaxDelayMs = remainingIdleMaxDelayLocked(nowUptimeMs)
        if (remainingMaxDelayMs <= 0L) {
            return 0L
        }
        return if (realtimeInputActive) {
            remainingMaxDelayMs
        } else {
            minOf(inputIdleDelayMs, remainingMaxDelayMs)
        }
    }

    private fun remainingIdleMaxDelayLocked(nowUptimeMs: Long): Long {
        if (firstPendingIdleUptimeMs == NO_PENDING_IDLE_UPTIME_MS) {
            return maxIdleDelayMs
        }
        val waitedMs = (nowUptimeMs - firstPendingIdleUptimeMs).coerceAtLeast(0L)
        return (maxIdleDelayMs - waitedMs).coerceAtLeast(0L)
    }

    private fun resolvePendingReasonLocked(): String {
        return pendingIdleReason ?: pendingNormalReason ?: "unspecified"
    }

    private fun clearPendingStateLocked() {
        redrawScheduled = false
        idleRedrawScheduled = false
        pendingNormalReason = null
        pendingIdleReason = null
        firstPendingIdleUptimeMs = NO_PENDING_IDLE_UPTIME_MS
    }

    private sealed class IdleRedrawResolution {
        object NoOp : IdleRedrawResolution()

        data class Reschedule(val delayMs: Long) : IdleRedrawResolution()

        data class Run(val reason: String) : IdleRedrawResolution()
    }

    private sealed class NormalRedrawResolution {
        object NoOp : NormalRedrawResolution()

        data class DeferToIdle(val delayMs: Long) : NormalRedrawResolution()

        data class Run(
            val reason: String,
            val cancelIdleRedraw: Boolean,
        ) : NormalRedrawResolution()
    }

    private sealed class RequestRedrawResolution {
        object NoOp : RequestRedrawResolution()

        object ScheduleNormal : RequestRedrawResolution()

        data class DeferToIdle(val delayMs: Long) : RequestRedrawResolution()
    }

    private companion object {
        const val DEFAULT_NORMAL_COALESCE_DELAY_MS = 16L
        const val DEFAULT_INPUT_IDLE_DELAY_MS = 64L
        const val DEFAULT_MAX_IDLE_DELAY_MS = 192L
        const val NO_PENDING_IDLE_UPTIME_MS = -1L
    }
}

internal class ImmediateHistoryRedrawScheduler(
    private val onCommittedRedraw: (String) -> Unit,
    private val onImmediateRedraw: (String) -> Unit = onCommittedRedraw,
) : HistoryRedrawScheduler {
    constructor(bridge: CanvasHistoryRedrawBridge) : this(
        onCommittedRedraw = { reason -> bridge.requestRedraw(reason = reason, immediate = false) },
        onImmediateRedraw = { reason -> bridge.requestRedraw(reason = reason, immediate = true) },
    )

    override fun requestRedraw(reason: String) {
        onCommittedRedraw(reason)
    }

    override fun requestRedrawAfterInputIdle(reason: String) {
        onCommittedRedraw(reason)
    }

    override fun flushNow(reason: String) {
        onImmediateRedraw(reason)
    }

    override fun onRealtimeInputStarted() = Unit

    override fun onRealtimeInputEnded() = Unit
}
