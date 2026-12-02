// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.history

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
import com.lavacrafter.notes.ink.HistoryInvalidationScope

internal interface HistoryRedrawScheduler {
    /**
     * Records a content mutation immediately without requesting a draw. This lets a later
     * input-idle redraw distinguish an additive revision from an untracked revision change.
     */
    fun recordInvalidation(invalidationScope: HistoryInvalidationScope) = Unit

    fun requestRedraw(
        reason: String,
        invalidationScope: HistoryInvalidationScope = HistoryInvalidationScope.Full,
    )

    fun requestRedrawAfterInputIdle(
        reason: String,
        invalidationScope: HistoryInvalidationScope = HistoryInvalidationScope.Full,
    )

    fun flushNow(
        reason: String,
        invalidationScope: HistoryInvalidationScope = HistoryInvalidationScope.Full,
    )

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
    private val onScheduledRedraw: (String, HistoryInvalidationScope) -> Unit,
    private val onImmediateRedraw: (String, HistoryInvalidationScope) -> Unit = onScheduledRedraw,
    private val onInvalidationRecorded: (HistoryInvalidationScope) -> Unit = {},
    private val normalCoalesceDelayMs: Long = DEFAULT_NORMAL_COALESCE_DELAY_MS,
    private val inputIdleDelayMs: Long = DEFAULT_INPUT_IDLE_DELAY_MS,
    private val maxIdleDelayMs: Long = DEFAULT_MAX_IDLE_DELAY_MS,
    private val callbackDispatcher: HistoryRedrawCallbackDispatcher = MainThreadHistoryRedrawCallbackDispatcher(),
    private val clock: () -> Long = { SystemClock.uptimeMillis() },
) : HistoryRedrawScheduler {
    constructor(
        onScheduledRedraw: (String) -> Unit,
        onImmediateRedraw: (String) -> Unit = onScheduledRedraw,
        normalCoalesceDelayMs: Long = DEFAULT_NORMAL_COALESCE_DELAY_MS,
        inputIdleDelayMs: Long = DEFAULT_INPUT_IDLE_DELAY_MS,
        maxIdleDelayMs: Long = DEFAULT_MAX_IDLE_DELAY_MS,
        callbackDispatcher: HistoryRedrawCallbackDispatcher = MainThreadHistoryRedrawCallbackDispatcher(),
        clock: () -> Long = { SystemClock.uptimeMillis() },
    ) : this(
        onScheduledRedraw = { reason, _ -> onScheduledRedraw(reason) },
        onImmediateRedraw = { reason, _ -> onImmediateRedraw(reason) },
        normalCoalesceDelayMs = normalCoalesceDelayMs,
        inputIdleDelayMs = inputIdleDelayMs,
        maxIdleDelayMs = maxIdleDelayMs,
        callbackDispatcher = callbackDispatcher,
        clock = clock,
    )

    constructor(bridge: CanvasHistoryRedrawBridge) : this(
        onScheduledRedraw = { reason, invalidationScope ->
            bridge.requestRedraw(reason = reason, immediate = true, invalidationScope = invalidationScope)
        },
        onImmediateRedraw = { reason, invalidationScope ->
            bridge.requestRedraw(reason = reason, immediate = true, invalidationScope = invalidationScope)
        },
        onInvalidationRecorded = bridge::recordInvalidation,
    )

    private val normalRedrawRunnable = Runnable { runNormalRedraw() }
    private val idleRedrawRunnable = Runnable { runIdleRedraw() }

    private var realtimeInputActive: Boolean = false
    private var redrawScheduled: Boolean = false
    private var idleRedrawScheduled: Boolean = false
    private var pendingNormalReason: String? = null
    private var pendingIdleReason: String? = null
    private var pendingNormalScope: HistoryInvalidationScope? = null
    private var pendingIdleScope: HistoryInvalidationScope? = null
    private var firstPendingIdleUptimeMs: Long = NO_PENDING_IDLE_UPTIME_MS

    override fun recordInvalidation(invalidationScope: HistoryInvalidationScope) {
        onInvalidationRecorded(invalidationScope)
    }

    override fun requestRedraw(reason: String, invalidationScope: HistoryInvalidationScope) {
        val resolution = synchronized(this) {
            pendingNormalReason = reason
            pendingNormalScope = mergeScope(pendingNormalScope, invalidationScope)
            if (realtimeInputActive) {
                if (pendingIdleReason == null) {
                    pendingIdleReason = reason
                    firstPendingIdleUptimeMs = clock()
                }
                pendingIdleScope = mergeScope(pendingIdleScope, invalidationScope)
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

    override fun requestRedrawAfterInputIdle(reason: String, invalidationScope: HistoryInvalidationScope) {
        synchronized(this) {
            if (pendingIdleReason == null) {
                firstPendingIdleUptimeMs = clock()
            }
            pendingIdleReason = reason
            pendingIdleScope = mergeScope(pendingIdleScope, invalidationScope)
        }
        logDebug("historyRedrawScheduler: idle scheduled reason=$reason")
        rescheduleIdleRedraw()
    }

    override fun flushNow(reason: String, invalidationScope: HistoryInvalidationScope) {
        val scopeToFlush = synchronized(this) {
            val pendingScope = mergeScope(pendingIdleScope, pendingNormalScope) ?: HistoryInvalidationScope.None
            clearPendingStateLocked()
            pendingScope.merge(invalidationScope)
        }
        callbackDispatcher.removeCallbacks(normalRedrawRunnable)
        callbackDispatcher.removeCallbacks(idleRedrawRunnable)
        onImmediateRedraw(reason, scopeToFlush)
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
            val normalScope = pendingNormalScope
            pendingNormalScope = null
            when {
                normalReason == null -> NormalRedrawResolution.NoOp
                realtimeInputActive -> {
                    if (pendingIdleReason == null) {
                        pendingIdleReason = normalReason
                        firstPendingIdleUptimeMs = clock()
                    }
                    pendingIdleScope = mergeScope(pendingIdleScope, normalScope)
                    idleRedrawScheduled = true
                    NormalRedrawResolution.DeferToIdle(computeIdleDelayLocked(nowUptimeMs = clock()))
                }
                pendingIdleReason == null -> NormalRedrawResolution.Run(
                    reason = normalReason,
                    invalidationScope = normalScope ?: HistoryInvalidationScope.Full,
                    cancelIdleRedraw = false,
                )
                else -> {
                    val runScope = mergeScope(pendingIdleScope, normalScope) ?: HistoryInvalidationScope.Full
                    pendingIdleReason = null
                    pendingIdleScope = null
                    firstPendingIdleUptimeMs = NO_PENDING_IDLE_UPTIME_MS
                    idleRedrawScheduled = false
                    NormalRedrawResolution.Run(
                        reason = normalReason,
                        invalidationScope = runScope,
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
                onScheduledRedraw(result.reason, result.invalidationScope)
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
                    val reason = resolvePendingReasonLocked()
                    val scope = resolvePendingScopeLocked()
                    clearPendingStateLocked()
                    IdleRedrawResolution.Run(reason, scope)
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
                onScheduledRedraw(result.reason, result.invalidationScope)
            }
        }
    }

    private fun logDebug(message: String) {
        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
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

    private fun resolvePendingScopeLocked(): HistoryInvalidationScope {
        return mergeScope(pendingIdleScope, pendingNormalScope) ?: HistoryInvalidationScope.Full
    }

    private fun mergeScope(
        left: HistoryInvalidationScope?,
        right: HistoryInvalidationScope?,
    ): HistoryInvalidationScope? {
        return when {
            left == null -> right
            right == null -> left
            else -> left.merge(right)
        }
    }

    private fun clearPendingStateLocked() {
        redrawScheduled = false
        idleRedrawScheduled = false
        pendingNormalReason = null
        pendingIdleReason = null
        pendingNormalScope = null
        pendingIdleScope = null
        firstPendingIdleUptimeMs = NO_PENDING_IDLE_UPTIME_MS
    }

    private sealed class IdleRedrawResolution {
        object NoOp : IdleRedrawResolution()

        data class Reschedule(val delayMs: Long) : IdleRedrawResolution()

        data class Run(
            val reason: String,
            val invalidationScope: HistoryInvalidationScope,
        ) : IdleRedrawResolution()
    }

    private sealed class NormalRedrawResolution {
        object NoOp : NormalRedrawResolution()

        data class DeferToIdle(val delayMs: Long) : NormalRedrawResolution()

        data class Run(
            val reason: String,
            val invalidationScope: HistoryInvalidationScope,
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
    private val onCommittedRedraw: (String, HistoryInvalidationScope) -> Unit,
    private val onImmediateRedraw: (String, HistoryInvalidationScope) -> Unit = onCommittedRedraw,
    private val onInvalidationRecorded: (HistoryInvalidationScope) -> Unit = {},
) : HistoryRedrawScheduler {
    constructor(
        onCommittedRedraw: (String) -> Unit,
        onImmediateRedraw: (String) -> Unit = onCommittedRedraw,
    ) : this(
        onCommittedRedraw = { reason, _ -> onCommittedRedraw(reason) },
        onImmediateRedraw = { reason, _ -> onImmediateRedraw(reason) },
    )

    constructor(bridge: CanvasHistoryRedrawBridge) : this(
        onCommittedRedraw = { reason, invalidationScope ->
            bridge.requestRedraw(reason = reason, immediate = false, invalidationScope = invalidationScope)
        },
        onImmediateRedraw = { reason, invalidationScope ->
            bridge.requestRedraw(reason = reason, immediate = true, invalidationScope = invalidationScope)
        },
        onInvalidationRecorded = bridge::recordInvalidation,
    )

    override fun recordInvalidation(invalidationScope: HistoryInvalidationScope) {
        onInvalidationRecorded(invalidationScope)
    }

    override fun requestRedraw(reason: String, invalidationScope: HistoryInvalidationScope) {
        onCommittedRedraw(reason, invalidationScope)
    }

    override fun requestRedrawAfterInputIdle(reason: String, invalidationScope: HistoryInvalidationScope) {
        onCommittedRedraw(reason, invalidationScope)
    }

    override fun flushNow(reason: String, invalidationScope: HistoryInvalidationScope) {
        onImmediateRedraw(reason, invalidationScope)
    }

    override fun onRealtimeInputStarted() = Unit

    override fun onRealtimeInputEnded() = Unit
}
