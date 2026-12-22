// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasSidebarHostStateTest {
    @Test
    fun `a touch on the page closes without animation and other closes animate`() {
        val state = CanvasSidebarHostState()
        state.open()
        state.close(SidebarCloseReason.PaperTouch)
        assertFalse(state.visible)
        assertTrue(state.closedWithoutAnimation)

        state.open()
        assertTrue(state.visible)
        assertFalse(state.closedWithoutAnimation)

        for (reason in SidebarCloseReason.entries - SidebarCloseReason.PaperTouch - SidebarCloseReason.DragOut) {
            state.open()
            state.close(reason)
            assertFalse(reason.name, state.visible)
            assertFalse(reason.name, state.closedWithoutAnimation)
        }
    }

    @Test
    fun `a note dragged out hides the sidebar at once`() {
        val state = CanvasSidebarHostState()
        state.open()
        state.close(SidebarCloseReason.DragOut)
        assertTrue(state.closedWithoutAnimation)
    }

    @Test
    fun `closing a closed sidebar changes nothing`() {
        val state = CanvasSidebarHostState()
        state.open()
        state.close(SidebarCloseReason.Back)
        state.close(SidebarCloseReason.PaperTouch)
        // The touch found it already closed: the earlier close keeps its exit motion.
        assertFalse(state.closedWithoutAnimation)
    }

    @Test
    fun `toggle opens and closes`() {
        val state = CanvasSidebarHostState()
        state.toggle()
        assertTrue(state.visible)
        state.toggle()
        assertFalse(state.visible)
        assertFalse(state.closedWithoutAnimation)
    }
}
