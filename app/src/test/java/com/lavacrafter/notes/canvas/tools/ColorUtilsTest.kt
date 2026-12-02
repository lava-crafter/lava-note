// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.tools

import android.graphics.Color
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ColorUtilsTest {
    @Test
    fun formatsAndParsesSixDigitRgbHex() {
        val color = ComposeColor(0x663F7AD8)
        assertEquals("#3F7AD8", formatRgbHex(color))
        listOf("3f7ad8", "3F7AD8", "#3f7ad8", "#3F7AD8").forEach { input ->
            assertEquals(0xFF3F7AD8.toInt(), parseRgbHex(input)?.toArgb())
        }
    }

    @Test
    fun rejectsInvalidHexFormats() {
        listOf("#FFF", "#AARRGGBB", "#ARGB", "3F7AD", "ZZ22AA").forEach { input ->
            assertNull(parseRgbHex(input))
        }
    }

    @Test
    fun brightnessPreservesHueAndSaturation() {
        val initial = ComposeColor(0xFF3F7AD8)
        val changed = changeBrightness(initial, 0.4f)

        val initialHsv = hsv(initial)
        val changedHsv = hsv(changed)
        assertEquals(initialHsv[0], changedHsv[0], 2f)
        assertEquals(initialHsv[1], changedHsv[1], 0.02f)
        assertEquals(0.4f, changedHsv[2], 0.01f)
    }

    @Test
    fun hueSaturationEditPreservesBrightness() {
        val initial = ComposeColor(0xFF3F7AD8)
        val changed = changeHueSaturation(initial, 120f, 0.25f)

        val initialHsv = hsv(initial)
        val changedHsv = hsv(changed)
        assertEquals(120f, changedHsv[0], 0.01f)
        assertEquals(0.25f, changedHsv[1], 0.01f)
        assertEquals(initialHsv[2], changedHsv[2], 0.01f)
    }

    private fun hsv(color: ComposeColor): FloatArray = FloatArray(3).also {
        Color.colorToHSV(color.toArgb(), it)
    }
}
