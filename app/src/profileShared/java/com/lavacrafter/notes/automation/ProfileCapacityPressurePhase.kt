// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import com.lavacrafter.notes.ink.RenderMemoryAllocator

/**
 * Opt-in post-trajectory pressure ladder for the phase6-capacity-v1 pressure gate (Phase 6 §109).
 *
 * Its own process, never the background phase's: RUNNING_* trims release memory first and would make
 * the background gate easier to pass. After the 2+30 raw is final the app reopens the panes, leaves the
 * caches of every class in place (visible at 10x, the 6.75x/1x buckets, guard tiles, and one pane hidden
 * behind Math when there are two or more), then asks the host for `am send-trim-memory RUNNING_MODERATE`,
 * `RUNNING_LOW` and `RUNNING_CRITICAL` in turn. It records the delivered level, the allocator's bytes per
 * class, PSS and the denied-reservation count at fixed offsets, and the first current frame after each
 * callback; then shows the hidden pane again at 6.75x and records when every pane is full HIGH again.
 * Writes the same `capacity-phase-<runId>-<iteration>.json` name with its own contract. Records only;
 * no GC, trim or release of its own.
 */
internal class ProfileCapacityPressurePhase {
    private val callbacks = ArrayList<Pair<Int, Long>>()
    private var callbackCount = 0L

    @Synchronized
    fun onTrimMemory(level: Int, atNanos: Long) {
        callbackCount++
        if (callbacks.size < ProfileCapacityBackgroundPhase.MAX_CALLBACKS) callbacks += level to atNanos
    }

    /** The first callback of exactly [level] at or after [sinceNanos]. */
    @Synchronized
    fun firstCallbackAfter(sinceNanos: Long, level: Int): Pair<Int, Long>? =
        callbacks.firstOrNull { (delivered, at) -> at >= sinceNanos && delivered == level }

    @Synchronized
    fun callbackSnapshot(sinceNanos: Long? = null): Map<String, Any?> {
        val selected = callbacks.filter { sinceNanos == null || it.second >= sinceNanos }
        return mapOf("count" to if (sinceNanos == null) callbackCount else selected.size.toLong(),
            "totalCount" to callbackCount, "maxRecorded" to ProfileCapacityBackgroundPhase.MAX_CALLBACKS,
            "callbacks" to selected.map { (level, at) -> mapOf("level" to level, "atNanos" to at) })
    }

    companion object {
        const val CONTRACT = "phase6-capacity-pressure-phase-v1"
        const val SCOPE = "post-trajectory;after-final-raw-publication;separate-file;record-only;own-process"

        /** ComponentCallbacks2 RUNNING_* levels, in the order the host sends them. */
        val LEVELS = listOf("RUNNING_MODERATE" to 5, "RUNNING_LOW" to 10, "RUNNING_CRITICAL" to 15)
        const val STEP_TIMEOUT_MS = 20_000L
        const val RECOVERY_TIMEOUT_MS = 10_000L

        /** Reads after each callback; 3s covers the trim itself and any refill that follows it. */
        val READ_OFFSETS_MS = listOf(250L, 500L, 1_000L, 2_000L, 3_000L)

        /**
         * Granted bytes by the gate's classes. An owner without a working set is a hidden or inactive pane;
         * for the others the allocator priority says what a lease is for.
         */
        fun categories(usage: List<RenderMemoryAllocator.OwnerUsage>): Map<String, Long> {
            val totals = linkedMapOf("visible" to 0L, "prefetchGuard" to 0L, "otherScale" to 0L, "hiddenPane" to 0L)
            usage.forEach { owner ->
                owner.bytesByPriority.forEach { (priority, bytes) ->
                    val category = when {
                        owner.workingSetSize == 0 -> "hiddenPane"
                        priority == RenderMemoryAllocator.Priority.GUARD ||
                            priority == RenderMemoryAllocator.Priority.ADJACENT_BASE ||
                            priority == RenderMemoryAllocator.Priority.SPECULATIVE -> "prefetchGuard"
                        priority == RenderMemoryAllocator.Priority.OLD_BUCKET -> "otherScale"
                        else -> "visible"
                    }
                    totals[category] = totals.getValue(category) + bytes
                }
            }
            return totals
        }

        fun usageSummary(usage: List<RenderMemoryAllocator.OwnerUsage>): List<Map<String, Any?>> = usage.map { owner ->
            mapOf("ownerId" to owner.ownerId, "workingSetSize" to owner.workingSetSize,
                "visibleExactWorkingSetBytes" to owner.visibleExactWorkingSetBytes, "leaseCount" to owner.leaseCount,
                "bytesByPriority" to owner.bytesByPriority.mapKeys { it.key.name },
                "bytesByResidency" to owner.bytesByResidency.mapKeys { it.key.name })
        }
    }
}
