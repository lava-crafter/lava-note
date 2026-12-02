// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.performance

import android.graphics.Bitmap
import java.util.IdentityHashMap

/** Independent physical lifetime observation; NOT allocator accounting or a new memory budget. */
internal object RenderAllocationProbe {
    private data class Allocation(val layer: String, val bytes: Long, val ownerId: String?, var retired: Boolean = false)
    private val allocations = IdentityHashMap<Bitmap, Allocation>()
    private var peakBytes = 0L
    private var allocationCount = 0L
    private var releaseCount = 0L
    private val ownerLayerPeaks = linkedMapOf<Pair<String, String?>, Long>()
    private val ownerLayerAllocationCounts = linkedMapOf<Pair<String, String?>, Long>()
    private val ownerLayerLastAllocationPeaks = linkedMapOf<Pair<String, String?>, Long>()

    fun allocated(layer: String, bitmap: Bitmap) {
        StartupStateObservation.observer?.event("output-allocation")
        val recorder = CanvasPerformanceMetrics.measurement ?: return
        val started = android.os.SystemClock.elapsedRealtimeNanos()
        val evidence = synchronized(this) {
            if (bitmap in allocations) return
            val owner = NativeRasterProbe.ownerId()
            val scope = layer to owner
            if (scope !in ownerLayerPeaks && ownerLayerPeaks.size >= 4096) { recorder.noteOverflow(); return }
            val live = allocations.entries.filterNot { it.key.isRecycled }.map { it.value }
            val before = live.sumOf { it.bytes }
            val bytes = bitmap.allocationByteCount.toLong()
            allocations[bitmap] = Allocation(layer, bytes, owner)
            allocationCount++
            peakBytes = maxOf(peakBytes, before + bytes)
            val ownerBytes = live.filter { it.layer == layer && it.ownerId == owner }.sumOf { it.bytes } + bytes
            ownerLayerPeaks[scope] = maxOf(ownerLayerPeaks[scope] ?: 0L, ownerBytes)
            ownerLayerLastAllocationPeaks[scope] = ownerBytes
            ownerLayerAllocationCounts[scope] = (ownerLayerAllocationCounts[scope] ?: 0L) + 1L
            mapOf("allocationOwnerAtRasterStart" to owner, "newOutputBytes" to bytes,
                "outputBytesBeforeAllocation" to before, "outputBytesAfterAllocation" to before + bytes,
                "ownerLayerBytesAfterAllocation" to ownerBytes,
                "retiredOutputBytesAtAllocation" to live.filter { it.retired }.sumOf { it.bytes },
                "allocationScope" to "pdf-and-ink-output-bitmaps;includes-live-old-output;excludes-native-meshes-gpu")
        }
        // Never call a task/coordinator observer while holding the bitmap lifetime lock.
        NativeRasterProbe.event("output-allocated", evidence)
        recorder.cost(android.os.SystemClock.elapsedRealtimeNanos() - started, kind = "allocation-lifetime")
    }
    @Synchronized fun retired(bitmap: Bitmap) { allocations[bitmap]?.retired = true }
    @Synchronized fun released(bitmap: Bitmap) {
        if (allocations.remove(bitmap) != null) releaseCount++
    }
    @Synchronized fun snapshot(layer: String? = null, ownerId: String? = null): Map<String, Any?> {
        val selected = allocations.entries.filter { !it.key.isRecycled && (layer == null || it.value.layer == layer) && (ownerId == null || it.value.ownerId == ownerId) }.map { it.value }
        val ownerScope = layer?.let { it to ownerId }
        return mapOf("scope" to "pdf-and-ink-output-bitmaps", "actualAllocatedBytes" to selected.sumOf { it.bytes },
            "delayedRetirementBytes" to selected.filter { it.retired }.sumOf { it.bytes },
            "observedTwoLayerPeakBytes" to peakBytes, "allocationCount" to allocationCount,
            "physicalReleaseCount" to releaseCount,
            "ownerLayerPeakAllocatedBytes" to (ownerScope?.let(ownerLayerPeaks::get) ?: 0L),
            "ownerLayerLastAllocationPeakBytes" to (ownerScope?.let(ownerLayerLastAllocationPeaks::get) ?: 0L),
            "ownerLayerAllocationCount" to (ownerScope?.let(ownerLayerAllocationCounts::get) ?: 0L),
            "ownerScope" to "owner-bound-at-raster-start;initial-unbound-output-not-reassigned")
    }
}
