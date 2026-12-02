// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.tools

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FountainPenVisualsTest {
    @Test
    fun statusStrokeWidthIsMonotonicAndClampedToCompactVisualRange() {
        val thin = fountainPenStatusStrokeWidth(1f)
        val normal = fountainPenStatusStrokeWidth(5f)
        val thick = fountainPenStatusStrokeWidth(30f)

        assertEquals(1.5.dp, thin)
        assertEquals(5.dp, thick)
        assertTrue(thin < normal)
        assertTrue(normal < thick)
        assertEquals(thin, fountainPenStatusStrokeWidth(-10f))
        assertEquals(thick, fountainPenStatusStrokeWidth(100f))
    }
}
