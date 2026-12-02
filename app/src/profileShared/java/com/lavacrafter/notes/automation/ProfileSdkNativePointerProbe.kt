// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

/** Scalar-only SDK pointer observer. Counts are callbacks, not byte or release measurements. */
internal class ProfileSdkNativePointerProbe(
    private val capacity: Int = 65_536,
    private val sampleStride: Int = 64,
) {
    init { require(capacity >= 0); require(sampleStride > 0) }

    internal data class AllocationTicket internal constructor(
        val pointer: Long, val cycle: Int, val stage: String, val sequence: Long,
    )

    private data class Window(val cycle: Int, var allocs: Long = 0, var cleanups: Long = 0,
        var matchedCleanups: Long = 0)
    private data class Sample(val ticket: AllocationTicket, var type: String = "unknown", var labelled: Boolean = false)
    private data class TypeCounts(var allocations: Long = 0, var cleanups: Long = 0)
    private val lock = Any()
    private var cycle = 0
    private var stage = "none"
    private var allocs = 0L
    private var cleanups = 0L
    private var sequence = 0L
    private var invalidZeroPointers = 0L
    private var duplicateSampledPointers = 0L
    private var droppedSamples = 0L
    private var unmatchedCleanupCallbacks = 0L
    private var matchedSampleCleanupCount = 0L
    private var windowOverflow = false
    private val windows = linkedMapOf<String, Window>()
    private val samples = linkedMapOf<Long, Sample>()
    private val types = linkedMapOf("unknown" to TypeCounts(), "overflow" to TypeCounts())

    fun enter(cycle: Int, stage: String) = synchronized(lock) { this.cycle = cycle; this.stage = stage.take(64) }

    /** Returns a scalar ticket only for stride-selected allocs; no SDK object is retained. */
    fun onAlloc(pointer: Long): AllocationTicket? = synchronized(lock) {
        allocs++
        window(cycle)?.let { it.allocs++ }
        val seq = sequence++
        if (pointer == 0L) invalidZeroPointers++
        // An old free callback can race a newly allocated reused pointer. Mark
        // ambiguity even if the new allocation was not selected by the stride.
        if (samples.containsKey(pointer)) { duplicateSampledPointers++; return@synchronized null }
        if (pointer == 0L || seq % sampleStride != 0L) return@synchronized null
        val ticket = AllocationTicket(pointer, cycle, stage, seq)
        if (samples.size >= capacity) { droppedSamples++; return@synchronized null }
        samples[pointer] = Sample(ticket)
        types.getValue("unknown").allocations++
        ticket
    }

    /** Attach labels out of callback lock; stale tickets cannot label a reused address entry. */
    fun labelSample(ticket: AllocationTicket?, type: String) = synchronized(lock) {
        if (ticket == null) return@synchronized
        val sample = samples[ticket.pointer]?.takeIf { it.ticket == ticket } ?: return@synchronized
        if (sample.labelled) return@synchronized
        val requested = type.take(128)
        val label = if (requested in types || types.size < 64) requested else "overflow"
        types.getValue("unknown").allocations--
        types.getOrPut(label) { TypeCounts() }.allocations++
        sample.type = label
        sample.labelled = true
    }

    fun onCleanup(pointer: Long) = synchronized(lock) {
        cleanups++
        window(cycle)?.let { it.cleanups++ }
        val removed = samples.remove(pointer)
        if (removed == null) unmatchedCleanupCallbacks++ else {
            matchedSampleCleanupCount++
            window(removed.ticket.cycle)?.let { it.matchedCleanups++ }
            types.getValue(removed.type).cleanups++
        }
    }

    private fun window(c: Int): Window? {
        val key = c.toString()
        windows[key]?.let { return it }
        if (windows.size >= 64) { windowOverflow = true; return null }
        return Window(c).also { windows[key] = it }
    }

    fun snapshot(): Map<String, Any?> = synchronized(lock) {
        val byCycle = linkedMapOf<String, Any>()
        // Only bounded aggregates leave the collector, never pointer addresses
        // or a potentially tens-of-thousands-entry per-checkpoint sample list.
        val liveByCycle = samples.values.groupingBy { it.ticket.cycle.toString() }.eachCount()
        val liveByType = samples.values.groupingBy { it.type }.eachCount()
        windows.forEach { (key, w) -> byCycle[key] = mapOf("cycle" to w.cycle,
            "allocCallbacks" to w.allocs, "cleanupCallbacks" to w.cleanups,
            "matchedSampleCleanups" to w.matchedCleanups, "liveSamples" to (liveByCycle[key] ?: 0)) }
        val typeSnapshot = types.mapValues { (type, counts) -> mapOf(
            "sampledAllocations" to counts.allocations, "matchedSampleCleanups" to counts.cleanups,
            "liveSamples" to (liveByType[type] ?: 0)) }
        linkedMapOf(
            "scope" to "sdk-native-pointer-observer;counts-not-bytes;cleanup-after-sdk-free-return;not-all-native-or-gpu-release-evidence",
            "capacity" to capacity, "sampleStride" to sampleStride, "allocCallbacks" to allocs, "cleanupCallbacks" to cleanups,
            "invalidZeroPointers" to invalidZeroPointers, "duplicateSampledPointers" to duplicateSampledPointers,
            "droppedSamples" to droppedSamples, "windowOverflow" to windowOverflow,
            "unmatchedCleanupCallbacks" to unmatchedCleanupCallbacks, "matchedSampleCleanupCount" to matchedSampleCleanupCount,
            "liveSampleCount" to samples.size, "byCycle" to byCycle, "types" to typeSnapshot,
            "pairingEvidenceComplete" to (invalidZeroPointers == 0L && duplicateSampledPointers == 0L &&
                droppedSamples == 0L && !windowOverflow),
        )
    }
}
