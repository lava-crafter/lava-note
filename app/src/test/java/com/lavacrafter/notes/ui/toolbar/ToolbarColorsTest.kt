// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.toolbar

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import com.lavacrafter.notes.canvas.ui.CANVAS_DESK_COLOR
import com.lavacrafter.notes.data.ColorFamily
import com.lavacrafter.notes.ui.design.lavaColorScheme
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolbarColorsTest {
    @Test
    fun theToolbarStandsOutFromTheDeskInEveryTheme() {
        for (family in ColorFamily.entries) {
            for (isDark in listOf(false, true)) {
                val container = toolbarContainerColor(lavaColorScheme(isDark, family))
                    .compositeOver(CANVAS_DESK_COLOR)
                val contrast = contrast(container, CANVAS_DESK_COLOR)
                assertTrue(
                    "$family dark=$isDark: toolbar on the desk has contrast $contrast",
                    contrast >= MIN_EDGE_CONTRAST,
                )
            }
        }
    }

    private fun contrast(first: Color, second: Color): Float {
        val lighter = maxOf(first.luminance(), second.luminance()) + 0.05f
        val darker = minOf(first.luminance(), second.luminance()) + 0.05f
        return lighter / darker
    }

    private companion object {
        /** The light toolbar in `surfaceContainerHigh` had 1.0 against the desk: no edge at all. */
        const val MIN_EDGE_CONTRAST = 1.15f
    }
}
