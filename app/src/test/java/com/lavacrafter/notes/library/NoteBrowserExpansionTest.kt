// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import com.lavacrafter.notes.library.ui.NoteBrowserExpansionState
import org.junit.Assert.*
import org.junit.Test

class NoteBrowserExpansionTest {
    @Test fun allOpenPathsExpandWithoutAccumulatingClosedTabs() {
        val state = NoteBrowserExpansionState()
        state.update(mapOf("a" to listOf(1, 2), "b" to listOf(3, 4)), "a")
        assertTrue((1L..4L).all(state::isExpanded))
        assertFalse(state.isExpanded(5))
        state.update(mapOf("a" to listOf(1, 2)), "a")
        assertFalse(state.isExpanded(3))
        assertFalse(state.isExpanded(4))
    }

    @Test fun manualCollapseSurvivesUpdatesUntilActivationOrPathChange() {
        val state = NoteBrowserExpansionState()
        val paths = mapOf("a" to listOf(1L, 2L), "b" to listOf(3L))
        state.update(paths, "a")
        state.toggle(1)
        state.update(paths, "a")
        assertFalse(state.isExpanded(1))
        state.update(paths, "b")
        assertFalse(state.isExpanded(1))
        state.update(paths, "a")
        assertTrue(state.isExpanded(1))
        state.toggle(3)
        state.update(paths + ("b" to listOf(3, 5)), "a")
        assertTrue(state.isExpanded(3))
        assertTrue(state.isExpanded(5))
    }

    @Test fun manualOpenSurvivesTabClosureAndStatesAreIndependent() {
        val first = NoteBrowserExpansionState()
        val second = NoteBrowserExpansionState()
        first.toggle(7)
        first.update(mapOf("a" to listOf(7)), "a")
        first.update(emptyMap(), null)
        assertTrue(first.isExpanded(7))
        assertFalse(second.isExpanded(7))
    }
}
