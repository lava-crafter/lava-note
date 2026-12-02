// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class WorkspaceSidebarWidthTest {
    @Test
    fun `preferred sidebar stays at 280dp when there is enough room`() {
        assertEquals(280.dp, resolveWorkspaceSidebarWidth(360.dp, 0.dp, 0.dp))
    }

    @Test
    fun `sidebar leaves a 48dp dismiss gutter on narrow widths`() {
        assertEquals(272.dp, resolveWorkspaceSidebarWidth(320.dp, 0.dp, 0.dp))
        assertEquals(192.dp, resolveWorkspaceSidebarWidth(240.dp, 0.dp, 0.dp))
    }

    @Test
    fun `reserved chrome is excluded before applying sidebar gutter`() {
        assertEquals(256.dp, resolveWorkspaceSidebarWidth(400.dp, 48.dp, 48.dp))
    }

    @Test
    fun `pathological available width never produces a negative sidebar`() {
        assertEquals(0.dp, resolveWorkspaceSidebarWidth(40.dp, 24.dp, 24.dp))
    }
}
