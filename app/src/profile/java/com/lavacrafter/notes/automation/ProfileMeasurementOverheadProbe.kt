// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.os.Debug
import android.os.SystemClock
import android.view.Choreographer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

/** Phase-one A/B workload. The caller selects recorder state before invoking this probe. */
internal object ProfileMeasurementOverheadProbe {
    private const val INPUT_SEQUENCE_VERSION = "measurement-overhead-input-v2"
    private const val MAX_SAMPLES = 8192

    internal suspend fun run(
        session: ProfileCanvasAutomationSession,
        driver: ProfileJointInputDriver,
        eraseThenMove: suspend () -> Map<String, Any?>,
    ): Map<String, Any?> {
        val startedNanos = SystemClock.elapsedRealtimeNanos()
        val heapBefore = managedHeapUsed()
        val nativeBefore = Debug.getNativeHeapAllocatedSize()
        val pssBefore = Debug.getPss()
        val probe = FrameProbe(heapBefore)
        withContext(Dispatchers.Main) { probe.start() }

        val inputResults = ArrayList<Map<String, Any?>>()
        var inputResultsOverflow = 0
        fun record(result: Map<String, Any?>) {
            if (inputResults.size < MAX_SAMPLES) inputResults += result else inputResultsOverflow++
        }
        try {
            // Keep this list fixed: it is the same real touch workload in both A/B branches.
            val inputs: List<suspend () -> Map<String, Any?>> = listOf(
                { driver.pan(session, 0.55f, 260L) },
                { driver.pan(session, -0.45f, 240L) },
                { driver.pan(session, 0.70f, 280L) },
                { driver.pan(session, -0.60f, 260L) },
                { driver.pan(session, 0.50f, 240L) },
                { driver.pan(session, -0.65f, 280L) },
                { driver.pinch(session, 6.75f) },
                { driver.pinch(session, 10f) },
                eraseThenMove,
                { driver.pan(session, 0.55f, 260L) },
                eraseThenMove,
                { driver.pan(session, -0.45f, 240L) },
            )
            for ((index, input) in inputs.withIndex()) {
                val result = runCatching { input() }.getOrElse { error ->
                    if (error is CancellationException) throw error
                    mapOf(
                        "version" to INPUT_SEQUENCE_VERSION,
                        "inputAccepted" to false,
                        "failureReason" to "input-exception:${error::class.java.simpleName}",
                        "inputIndex" to index,
                    )
                }
                record(result)
                if (result["inputAccepted"] != true) break
            }
        } finally {
            // Removal is on the same thread as installation, even when an input throws.
            withContext(NonCancellable + Dispatchers.Main) { probe.stop() }
        }

        val heapAfter = managedHeapUsed()
        val nativeAfter = Debug.getNativeHeapAllocatedSize()
        val pssAfter = Debug.getPss()
        val intervals = probe.intervals()
        return linkedMapOf(
            "inputSequenceVersion" to INPUT_SEQUENCE_VERSION,
            "scope" to "ordinary-pan,pinch,destructive-edit-scene-rebuild;fling-tested-in-descriptive-baseline",
            "inputResults" to inputResults,
            "inputResultsOverflowCount" to inputResultsOverflow,
            "inputResultCount" to (inputResults.size + inputResultsOverflow),
            "noInputFailure" to if (inputResults.isEmpty()) "input-sequence-produced-no-results" else null,
            "frameSampleCount" to intervals.size + probe.intervalOverflowCount,
            "frameSampleOverflowCount" to probe.intervalOverflowCount,
            "frameCallbackIntervalsMsP50" to percentile(intervals, .50),
            "frameCallbackIntervalsMsP95" to percentile(intervals, .95),
            "frameCallbackIntervalsMsMax" to intervals.maxOrNull(),
            "frameCallbackIntervalsMs" to intervals,
            "frameIntervalDescription" to "Choreographer frame callback intervals; not renderer CPU-time or presentation time",
            "managedHeapUsedBeforeBytes" to heapBefore,
            "managedHeapUsedAfterBytes" to heapAfter,
            "managedHeapUsedPeakBytes" to probe.managedPeakBytes,
            "nativeHeapAllocatedBeforeBytes" to nativeBefore,
            "nativeHeapAllocatedAfterBytes" to nativeAfter,
            "nativeHeapAllocatedFrameSamplePeakBytes" to probe.nativePeakBytes,
            "pssBeforeKb" to pssBefore,
            "pssAfterKb" to pssAfter,
            "processElapsedMs" to (SystemClock.elapsedRealtimeNanos() - startedNanos) / 1_000_000.0,
        )
    }

    private fun managedHeapUsed(): Long {
        val runtime = Runtime.getRuntime()
        return runtime.totalMemory() - runtime.freeMemory()
    }

    private fun percentile(values: List<Double>, fraction: Double): Double? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        return sorted[((sorted.size - 1) * fraction).toInt().coerceIn(0, sorted.lastIndex)]
    }

    private class FrameProbe(initialManagedHeap: Long) {
        private val frameIntervalsMs = ArrayList<Double>(MAX_SAMPLES)
        var intervalOverflowCount: Int = 0
            private set
        var managedPeakBytes: Long = initialManagedHeap
            private set
        var nativePeakBytes: Long = Debug.getNativeHeapAllocatedSize()
            private set
        private var running = false
        private var previousFrameNanos = 0L
        private val callback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!running) return
                val used = managedHeapUsed()
                if (used > managedPeakBytes) managedPeakBytes = used
                nativePeakBytes = maxOf(nativePeakBytes, Debug.getNativeHeapAllocatedSize())
                if (previousFrameNanos != 0L) {
                    val interval = (frameTimeNanos - previousFrameNanos) / 1_000_000.0
                    if (frameIntervalsMs.size < MAX_SAMPLES) frameIntervalsMs += interval else intervalOverflowCount++
                }
                previousFrameNanos = frameTimeNanos
                Choreographer.getInstance().postFrameCallback(this)
            }
        }

        fun start() {
            running = true
            previousFrameNanos = 0L
            Choreographer.getInstance().postFrameCallback(callback)
        }

        fun stop() {
            running = false
            Choreographer.getInstance().removeFrameCallback(callback)
        }

        fun intervals(): List<Double> = frameIntervalsMs.toList()
    }
}
