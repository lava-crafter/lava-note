// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import java.lang.ref.WeakReference

/** Weak Java-side samples only; not evidence of mesh bytes or physical/native release. */
internal class ProfileSdkBufferReferenceProbe(
    private val capacity: Int = 4096,
    private val makeWeak: (Any) -> WeakReference<Any> = { WeakReference(it) },
    private val samplingStage: String = "scale10",
) {
    private data class PairSample(val cycle: Int, val buffer: WeakReference<Any>, val mesh: WeakReference<Any>)
    private val samples = ArrayDeque<PairSample>()
    private var dropped = 0L
    private var lastSampledCycle: Int? = null
    private var sampledWindows = 0L
    private var lastVisitedEntries = 0
    init { require(capacity > 0) }

    /** Cycles are monotonic in the driver; no SDK access outside the registered visible stage. */
    @Synchronized private fun sampleVisible(cycle: Int, stage: String, sdkMap: () -> Map<*, *>) {
        if (stage != samplingStage || lastSampledCycle?.let { cycle <= it } == true) return
        val map = sdkMap()
        synchronized(map) { recordPairs(cycle, map.entries) }
        lastSampledCycle = cycle
        sampledWindows++
    }

    /** Examines a bounded prefix; map iteration can expunge stale SDK keys. */
    @Synchronized fun recordPairs(cycle: Int, entries: Iterable<Map.Entry<*, *>>) {
        var index = 0
        val iterator = entries.iterator()
        while (index < 128 && iterator.hasNext()) {
            val entry = iterator.next()
            // Weak map keys can disappear: read once and retain only during sampling.
            val buffer = entry.key
            val mesh = entry.value
            if (index % 4 == 0 && buffer != null && mesh != null) {
                if (samples.size == capacity) { samples.removeFirst(); dropped++ }
                samples.addLast(PairSample(cycle, makeWeak(buffer), makeWeak(mesh)))
            }
            index++
        }
        lastVisitedEntries = index
    }

    @Synchronized fun snapshot(): Map<String, Any> {
        val grouped = samples.groupBy { it.cycle }.mapValues { (_, values) ->
            val counts = longArrayOf(0, 0, 0, 0)
            values.forEach { sample ->
                val b = sample.buffer.get() != null
                val m = sample.mesh.get() != null
                counts[when { b && m -> 0; !b && m -> 1; b && !m -> 2; else -> 3 }]++
            }
            mapOf("sampledPairs" to values.size, "bothAlive" to counts[0], "bufferDeadMeshAlive" to counts[1],
                "bufferAliveMeshDead" to counts[2], "bothDead" to counts[3])
        }
        return mapOf("scope" to "bounded-prefix-samples;visible-$samplingStage-iterator-may-expunge-stale-sdk-keys;not-passive;not-native-release-evidence",
            "samplingStage" to samplingStage, "sampledWindows" to sampledWindows,
            "lastSampledCycle" to (lastSampledCycle ?: "none"), "lastVisitedEntries" to lastVisitedEntries,
            "capacity" to capacity, "droppedSamples" to dropped, "sampleWindowCycles" to grouped.keys.sorted(),
            "byCycle" to grouped.mapKeys { (cycle, _) -> cycle.toString() }) // Android JSONObject requires String keys.
    }
    @Synchronized fun clear() {
        samples.clear(); dropped = 0; lastSampledCycle = null
        sampledWindows = 0; lastVisitedEntries = 0
    }

    companion object {
        fun capture(probe: ProfileSdkBufferReferenceProbe?, cycle: Int, stage: String,
            sdkMap: () -> Map<*, *>): Map<String, Any>? {
            probe ?: return null // Disabled diagnostics never even resolve the SDK.
            probe.sampleVisible(cycle, stage, sdkMap)
            return probe.snapshot()
        }
    }
}
