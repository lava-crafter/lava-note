// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.toolbar

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingNoteToolbarVisualStateTest {
    @Test
    fun draggingUsesStrongerPrimaryVisualsThanIdle() {
        val idle = resolveToolbarDragVisualState(isDragging = false, isDocked = false)
        val dragging = resolveToolbarDragVisualState(isDragging = true, isDocked = false)

        assertTrue(dragging.haloAlpha > idle.haloAlpha)
        assertTrue(dragging.haloElevationDp > idle.haloElevationDp)
        assertTrue(dragging.shadowElevationDp > idle.shadowElevationDp)
        assertTrue(dragging.tonalElevationDp > idle.tonalElevationDp)
    }

    @Test
    fun idleVisualsAreRestoredAfterDragEndForDockedToolbar() {
        val idle = resolveToolbarDragVisualState(isDragging = false, isDocked = true)
        val restored = resolveToolbarDragVisualState(isDragging = false, isDocked = true)

        assertEquals(idle, restored)
        assertEquals(0f, restored.haloAlpha)
        assertEquals(0f, restored.shadowElevationDp)
    }

    @Test
    fun cornerRadiusResolvesToZeroForDockingAndKeepsSquareThemeSquare() {
        val expressive = RoundedCornerShape(16.dp)
        val square = RoundedCornerShape(0.dp)

        assertEquals(0f, resolveToolbarCornerRadiusProgress(isDocked = true))
        assertEquals(1f, resolveToolbarCornerRadiusProgress(isDocked = false))
        assertEquals(
            RoundedCornerShape(0.dp),
            resolveToolbarCornerShape(expressive, cornerRadiusProgress = 0f),
        )
        assertEquals(
            expressive,
            resolveToolbarCornerShape(expressive, cornerRadiusProgress = 1f),
        )
        assertEquals(
            square,
            resolveToolbarCornerShape(square, cornerRadiusProgress = 0.5f),
        )
    }
}
