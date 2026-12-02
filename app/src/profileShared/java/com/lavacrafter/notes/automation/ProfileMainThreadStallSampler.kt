// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Record-only main-thread stall evidence for the capacity background phase (Phase 6 §92).
 *
 * A background thread posts a heartbeat to the main looper every [PERIOD_MS]. While a heartbeat
 * is late by more than [LATE_MS], it samples the main thread's stack, keeping a run of identical
 * stacks as one entry with its first/last sample time and count. Bounded; never changes timing
 * beyond the heartbeat itself and runs only between [start] and [stop].
 */
internal class ProfileMainThreadStallSampler(
    private val clock: () -> Long = SystemClock::elapsedRealtimeNanos,
    private val stack: () -> List<String> = {
        Looper.getMainLooper().thread.stackTrace.take(MAX_FRAMES).map(StackTraceElement::toString)
    },
) {
    private val samples = ArrayList<MutableMap<String, Any?>>()
    private var droppedSamples = 0L
    @Volatile private var lastBeatAtNanos = 0L
    @Volatile private var running = false
    private var thread: Thread? = null

    fun start() {
        check(!running) { "stall sampler already running" }
        synchronized(this) { samples.clear(); droppedSamples = 0L }
        lastBeatAtNanos = clock()
        running = true
        val main = Handler(Looper.getMainLooper())
        thread = Thread({
            val pending = AtomicBoolean(false)
            val beat = Runnable { lastBeatAtNanos = clock(); pending.set(false) }
            while (running) {
                if (pending.compareAndSet(false, true)) main.post(beat)
                try { Thread.sleep(PERIOD_MS) } catch (_: InterruptedException) { break }
                observe(clock())
            }
        }, "profile-stall-sampler").apply { isDaemon = true; start() }
    }

    fun stop(): Map<String, Any?> {
        running = false
        thread?.interrupt()
        thread?.join(1_000L)
        thread = null
        return snapshot()
    }

    /** One observation at [nowNanos]; separate from the thread so the run-merging rule is testable. */
    @Synchronized
    fun observe(nowNanos: Long) {
        val lateNanos = nowNanos - lastBeatAtNanos
        if (lateNanos < LATE_MS * 1_000_000L) return
        val frames = stack()
        val last = samples.lastOrNull()
        if (last != null && last["stack"] == frames && last["beatAtNanos"] == lastBeatAtNanos) {
            last["lastAtNanos"] = nowNanos
            last["count"] = (last["count"] as Int) + 1
            last["lateMs"] = lateNanos / 1_000_000L
            return
        }
        if (samples.size >= MAX_SAMPLES) { droppedSamples++; return }
        samples += linkedMapOf("firstAtNanos" to nowNanos, "lastAtNanos" to nowNanos, "count" to 1,
            "beatAtNanos" to lastBeatAtNanos, "lateMs" to lateNanos / 1_000_000L, "stack" to frames)
    }

    @Synchronized
    fun snapshot(): Map<String, Any?> = mapOf(
        "scope" to "main-looper-heartbeat;late-over-${LATE_MS}ms-samples-main-stack;record-only",
        "periodMs" to PERIOD_MS, "lateMs" to LATE_MS, "maxSamples" to MAX_SAMPLES, "maxFrames" to MAX_FRAMES,
        "droppedSamples" to droppedSamples, "samples" to samples.map { LinkedHashMap(it) },
    )

    fun setLastBeatForTest(atNanos: Long) { lastBeatAtNanos = atNanos }

    companion object {
        const val PERIOD_MS = 20L
        const val LATE_MS = 100L
        const val MAX_SAMPLES = 256
        const val MAX_FRAMES = 40
    }
}
