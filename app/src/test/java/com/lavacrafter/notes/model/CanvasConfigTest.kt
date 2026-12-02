// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.model

import org.junit.Assert.assertEquals
import org.junit.Test

class CanvasConfigTest {
    @Test
    fun unsetPreferenceDefaultsToA4Portrait() {
        val config = canvasConfigFromPreference(null)

        assertEquals(CanvasFormat.A4, config.format)
        assertEquals(CanvasOrientation.PORTRAIT, config.orientation)
    }

    @Test
    fun explicitlySavedInfinitePreferenceRemainsInfinite() {
        val config = canvasConfigFromPreference(
            CanvasConfig(CanvasFormat.INFINITE, CanvasOrientation.PORTRAIT).toPreferenceValue(),
        )

        assertEquals(CanvasFormat.INFINITE, config.format)
        assertEquals(CanvasOrientation.PORTRAIT, config.orientation)
    }
}
