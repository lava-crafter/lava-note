// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import java.util.IdentityHashMap

/** Bounded copy-factory cohort, not a native allocation accountant or a renderer benchmark. */
internal object ProfileMeshFormatCopyProbe {
    const val COUNT = 8192
    const val BATCH = 256
    const val MAX_RISE_BYTES = 32L * 1024 * 1024
    const val MAX_PHASE_NANOS = 2_000_000_000L

    data class Point(val atNanos: Long, val nativeBytes: Long, val gcCount: Long?) {
        fun map(): Map<String, Any?> = mapOf("atNanos" to atNanos, "nativeBytes" to nativeBytes, "gcCount" to gcCount)
    }

    data class Phase(val name: String, val retainedCount: Int, val stop: String?, val points: List<Point>) {
        fun map(): Map<String, Any?> = mapOf("name" to name, "retainedCount" to retainedCount,
            "stop" to stop, "points" to points.map { it.map() })
    }

    class Held<F : Any> internal constructor(
        private var pool: List<F>?, private var reused: List<F>?, private var copied: List<F>?,
        val phases: List<Phase>, private val equivalent: (F, F) -> Boolean,
    ) : AutoCloseable {
        fun describe(): Map<String, Any?> {
            val keys = checkNotNull(pool)
            val control = checkNotNull(reused)
            val fresh = checkNotNull(copied)
            val identities = IdentityHashMap<F, Boolean>()
            val poolIds = IdentityHashMap<F, Boolean>()
            keys.forEach { poolIds[it] = true }
            var allNew = true
            fresh.forEach {
                if (poolIds.containsKey(it)) allNew = false
                if (identities.put(it, true) != null) allNew = false
            }
            val completed = phases.size == 2 && phases.all { it.stop == null && it.retainedCount == COUNT }
            // Equivalence checks may enter JNI; deliberately AFTER the measured allocation window.
            // A cap/GC/time stop must not be followed by another cohort of JNI calls.
            val semantics = if (completed && allNew) fresh.withIndex().all { (index, value) ->
                equivalent(keys[index % keys.size], value)
            } else null
            return mapOf("requestedCount" to COUNT, "batchCount" to BATCH,
                "maxNativeRiseBytes" to MAX_RISE_BYTES, "maxPhaseNanos" to MAX_PHASE_NANOS,
                "poolSize" to keys.size, "controlRetainedCount" to control.size,
                "freshRetainedCount" to fresh.size, "freshIdentityCount" to identities.size,
                "allFreshObjectsNew" to allNew, "formatSemanticsEquivalent" to semantics,
                "observationCompleted" to (completed && allNew && semantics == true),
                "phases" to phases.map { it.map() }, "probeReferencesHeld" to true,
                "nativeOwnerBytesKnown" to false, "nativePhysicalReleaseKnown" to false,
                "scope" to "retained-format-factory-cohort;not-UI-or-exact-format-capacity")
        }

        fun retainsPayload(): Boolean = pool != null || reused != null || copied != null
        override fun close() { pool = null; reused = null; copied = null }
    }

    fun <F : Any> capture(
        existingFormats: List<F>, freshCopy: (Int) -> F, equivalent: (F, F) -> Boolean,
        read: () -> Point,
    ): Held<F> {
        require(existingFormats.size == 5000) { "Probe requires the unchanged5k model cohort" }
        val control = ArrayList<F>(COUNT)
        val copies = ArrayList<F>(COUNT)
        val phases = mutableListOf<Phase>()
        fun phase(name: String, target: MutableList<F>, create: (Int) -> F): Phase {
            val points = mutableListOf(read())
            val first = points.first()
            val previous = phases.lastOrNull()?.points?.lastOrNull()
            var stop: String? = when {
                first.gcCount == null || first.gcCount < 0 -> "gc-unavailable"
                first.nativeBytes < 0 -> "native-read-invalid"
                first.atNanos <= 0 || (previous != null && first.atNanos < previous.atNanos) -> "clock-invalid"
                previous != null && first.gcCount != previous.gcCount -> "gc-between-phases"
                else -> null
            }
            while (target.size < COUNT && stop == null) {
                repeat(minOf(BATCH, COUNT - target.size)) { target += create(target.size) }
                val point = read()
                points += point
                stop = when {
                    point.atNanos < points[points.lastIndex - 1].atNanos -> "clock-invalid"
                    point.nativeBytes < 0 || first.nativeBytes < 0 -> "native-read-invalid"
                    point.gcCount == null || point.gcCount != first.gcCount -> "gc-changed"
                    point.atNanos - first.atNanos >= MAX_PHASE_NANOS -> "phase-time-limit"
                    point.nativeBytes - first.nativeBytes >= MAX_RISE_BYTES -> "native-rise-limit"
                    else -> null
                }
            }
            return Phase(name, target.size, stop, points)
        }
        try {
            phases += phase("reuse-existing", control) { existingFormats[it % existingFormats.size] }
            if (phases.last().stop == null) {
                phases += phase("fresh-copy", copies, freshCopy)
            }
            return Held(existingFormats, control, copies, phases, equivalent)
        } catch (failure: Throwable) {
            control.clear(); copies.clear()
            throw failure
        }
    }
}
