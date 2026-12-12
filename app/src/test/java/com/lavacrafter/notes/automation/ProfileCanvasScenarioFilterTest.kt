// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileCanvasScenarioFilterTest {
    @Test
    fun absentBlankOrEveryNameRunsTheWholeWorkload() {
        assertNull(ProfileCanvasScenarioFilter.parse(null))
        assertNull(ProfileCanvasScenarioFilter.parse("  "))
        assertNull(ProfileCanvasScenarioFilter.parse(ProfileCanvasScenarioFilter.RESULT_COUNTS.keys.reversed().joinToString(",")))
        assertEquals(14, ProfileCanvasScenarioFilter.expectedResultCount(null))
    }

    @Test
    fun selectionIsInWorkloadOrderWithoutDuplicates() {
        val filter = ProfileCanvasScenarioFilter.parse(" canvas-mixed,canvas-strokes ,canvas-mixed")
        assertEquals(listOf("canvas-strokes", "canvas-mixed"), filter)
        assertEquals(4, ProfileCanvasScenarioFilter.expectedResultCount(filter))
        assertTrue(ProfileCanvasScenarioFilter.selects(filter, "canvas-strokes"))
        assertFalse(ProfileCanvasScenarioFilter.selects(filter, "canvas-background-idle"))
        assertTrue(ProfileCanvasScenarioFilter.selects(null, "canvas-background-idle"))
    }

    @Test
    fun refusesUnknownEmptyAndDependentSelections() {
        assertThrows(IllegalArgumentException::class.java) { ProfileCanvasScenarioFilter.parse("canvas-stroke") }
        assertThrows(IllegalArgumentException::class.java) { ProfileCanvasScenarioFilter.parse(" , ") }
        assertThrows(IllegalArgumentException::class.java) { ProfileCanvasScenarioFilter.parse("history-handoff") }
        assertEquals(
            listOf("canvas-strokes", "history-handoff"),
            ProfileCanvasScenarioFilter.parse("history-handoff,canvas-strokes"),
        )
        assertThrows(IllegalArgumentException::class.java) { ProfileCanvasScenarioFilter.selects(null, "strokes") }
    }
}
