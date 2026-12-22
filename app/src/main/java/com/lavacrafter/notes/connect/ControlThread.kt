// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.connect

import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The one thread that decides about sync: it owns the state of [ConnectTransport] and [SyncCoordinator]. */
internal interface ControlThread {
    /** Runs [task] after everything already submitted. Safe from any thread. */
    fun execute(task: () -> Unit)

    fun schedule(delayMillis: Long, task: () -> Unit): Cancellation

    /** Milliseconds on a clock that only moves forward. */
    fun now(): Long

    fun interface Cancellation {
        /** Called on the control thread, this keeps a task that has not begun from running. */
        fun cancel()
    }
}

/** A thread that starts with the first task. */
internal class ExecutorControlThread : ControlThread {
    private val executor = Executors.newSingleThreadScheduledExecutor { Thread(it, "sync-control").apply { isDaemon = true } }

    override fun execute(task: () -> Unit) = executor.execute { run(task) }

    override fun schedule(delayMillis: Long, task: () -> Unit): ControlThread.Cancellation {
        val future = executor.schedule({ run(task) }, delayMillis, TimeUnit.MILLISECONDS)
        return ControlThread.Cancellation { future.cancel(false) }
    }

    override fun now(): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())

    /** The executor would swallow the exception of a scheduled task without a trace. */
    private fun run(task: () -> Unit) {
        try {
            task()
        } catch (e: Throwable) {
            Log.e(TAG, "sync control task failed", e)
        }
    }
}

internal const val TAG = "LavaSync"

/** Enough of a device ID to tell devices apart in the log. */
internal fun shortId(deviceId: String): String = deviceId.take(8)
