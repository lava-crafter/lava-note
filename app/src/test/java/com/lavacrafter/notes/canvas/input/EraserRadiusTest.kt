// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import org.junit.Assert.assertEquals
import org.junit.Test

class EraserRadiusTest {
    @Test
    fun documentRadiusKeepsScreenSpaceSizeStableAcrossZoom() {
        assertEquals(20f, EraserRadius.documentRadius(eraserSize = 40f, viewportScale = 1f), 0.0001f)
        assertEquals(40f, EraserRadius.documentRadius(eraserSize = 40f, viewportScale = 0.5f), 0.0001f)
        assertEquals(10f, EraserRadius.documentRadius(eraserSize = 40f, viewportScale = 2f), 0.0001f)
        assertEquals(5f, EraserRadius.documentRadius(eraserSize = 40f, viewportScale = 4f), 0.0001f)
    }

    @Test
    fun screenRadiusUsesHalfOfConfiguredDiameter() {
        assertEquals(30f, EraserRadius.screenRadiusPx(60f), 0.0001f)
    }
}
