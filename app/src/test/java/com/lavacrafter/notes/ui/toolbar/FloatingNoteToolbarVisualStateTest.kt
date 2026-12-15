// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.toolbar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingNoteToolbarVisualStateTest {
    @Test
    fun draggingUsesStrongerPrimaryVisualsThanIdle() {
        val idle = resolveToolbarDragVisualState(isDragging = false)
        val dragging = resolveToolbarDragVisualState(isDragging = true)

        assertTrue(dragging.haloAlpha > idle.haloAlpha)
        assertTrue(dragging.haloElevationDp > idle.haloElevationDp)
        assertTrue(dragging.shadowElevationDp > idle.shadowElevationDp)
        assertTrue(dragging.tonalElevationDp > idle.tonalElevationDp)
    }

    @Test
    fun atRestTheToolbarHasNoHaloAndOnlyAMinimalShadow() {
        val idle = resolveToolbarDragVisualState(isDragging = false)

        assertEquals(0f, idle.haloAlpha)
        assertEquals(0f, idle.haloElevationDp)
        assertEquals(0f, idle.tonalElevationDp)
        assertEquals(1f, idle.shadowElevationDp)
    }
}
