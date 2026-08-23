package com.lavacrafter.notes.ui.toolbar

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
}
