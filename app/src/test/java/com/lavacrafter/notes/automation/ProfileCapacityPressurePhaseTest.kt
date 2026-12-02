// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import com.lavacrafter.notes.ink.RenderMemoryAllocator
import com.lavacrafter.notes.ink.RenderMemoryAllocator.Priority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProfileCapacityPressurePhaseTest {
    private fun owner(id: String, workingSet: Int, vararg bytes: Pair<Priority, Long>) = RenderMemoryAllocator.OwnerUsage(
        ownerId = id, visibleExactWorkingSetBytes = 0L, workingSetSize = workingSet, bytesByPriority = mapOf(*bytes),
        bytesByResidency = emptyMap(), leaseCount = bytes.size)

    @Test
    fun ownersWithoutWorkingSetAreHiddenPanesAndPrioritiesSplitTheRest() {
        val totals = ProfileCapacityPressurePhase.categories(listOf(
            owner("pdf-1", 4, Priority.VISIBLE_EXACT_HIGH to 100L, Priority.GUARD to 20L, Priority.OLD_BUCKET to 30L),
            owner("history-1", 2, Priority.VISIBLE_FALLBACK_BASE to 5L, Priority.ADJACENT_BASE to 7L,
                Priority.TRANSITION_HEADROOM to 3L, Priority.SPECULATIVE to 1L),
            owner("pdf-2", 0, Priority.VISIBLE_EXACT_HIGH to 50L, Priority.OLD_BUCKET to 9L),
        ))
        assertEquals(mapOf("visible" to 108L, "prefetchGuard" to 28L, "otherScale" to 30L, "hiddenPane" to 59L), totals)
    }

    @Test
    fun onlyTheExactRequestedLevelAfterTheStepCounts() {
        val phase = ProfileCapacityPressurePhase()
        phase.onTrimMemory(10, 50L)
        phase.onTrimMemory(15, 90L)
        phase.onTrimMemory(10, 120L)
        assertEquals(10 to 120L, phase.firstCallbackAfter(100L, 10))
        assertNull(phase.firstCallbackAfter(100L, 5))
        assertEquals(3L, phase.callbackSnapshot()["count"])
        assertEquals(1L, phase.callbackSnapshot(100L)["count"])
        assertEquals(listOf(mapOf<String, Any?>("level" to 10, "atNanos" to 120L)), phase.callbackSnapshot(100L)["callbacks"])
    }
}
