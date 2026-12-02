// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import java.lang.ref.WeakReference

/** Bounded diagnostic sampling only; weak-reference counts say nothing about native bytes or physical freeing. */
internal class ProfileLifecycleReferenceProbe(
    private val capacity: Int = 512,
    private val makeWeak: (Any) -> WeakReference<Any> = { WeakReference(it) }
) {
    private data class Sample(val kind: String, val id: Long, val cycle: Long, val stage: String, val reference: WeakReference<Any>)

    private val samples = ArrayDeque<Sample>()
    private val observedByKind = linkedMapOf<String, Long>().apply { KINDS.forEach { put(it, 0L) } }
    private var nextId = 0L
    private var evicted = 0L
    private var cycle = 0L
    private var stage = ""

    init { require(capacity > 0) }

    @Synchronized fun setWindow(cycle: Long, stage: String) {
        this.cycle = cycle
        this.stage = stage
    }

    @Synchronized fun track(kind: String, value: Any) {
        require(kind in KINDS) { "Unknown lifecycle reference kind: $kind" }
        // Compose can report the same attached View on every update. Count reference
        // identities, not callback invocations, without retaining an identity-key map.
        if (samples.any { it.kind == kind && it.reference.get() === value }) return
        if (samples.size == capacity) {
            samples.removeFirst()
            evicted++
        }
        observedByKind[kind] = observedByKind.getValue(kind) + 1
        samples.addLast(Sample(kind, ++nextId, cycle, stage, makeWeak(value)))
    }

    @Synchronized fun snapshot(): Map<String, Any> {
        val kinds = KINDS.associateWith { kind ->
            val selected = samples.filter { it.kind == kind }
            val live = selected.filter { it.reference.get() != null }
            mapOf<String, Any?>(
                "observedCount" to observedByKind.getValue(kind),
                "sampledLiveCount" to live.size,
                "sampledDeadCount" to selected.size - live.size,
                "oldestLiveCycle" to live.minOfOrNull { it.cycle }
            )
        }
        return mapOf("scope" to "weak-sampled-references-not-native-bytes-or-physical-release",
            "currentWindow" to mapOf("cycle" to cycle, "stage" to stage),
            "totalObserved" to nextId, "evictedCount" to evicted, "capacity" to capacity, "byKind" to kinds)
    }

    private companion object {
        val KINDS = listOf("canvas-view", "canvas-session", "document-state", "ink-stroke")
    }
}
