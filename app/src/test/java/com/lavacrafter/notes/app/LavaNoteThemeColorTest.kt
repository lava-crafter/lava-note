package com.lavacrafter.notes.app

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LavaNoteThemeColorTest {
    @Test
    fun lightContainerColors_followAccentAndIncreaseInTintStrength() {
        val lightBlue = buildLavaNoteLightColorScheme(Color(0xFF42A5F5))
        val deepBlue = buildLavaNoteLightColorScheme(Color(0xFF0D47A1))

        assertNotEquals(lightBlue.surfaceContainer, deepBlue.surfaceContainer)
        assertTrue(
            colorDistance(lightBlue.surfaceContainerLow, lightBlue.surface) <
                colorDistance(lightBlue.surfaceContainerHigh, lightBlue.surface),
        )
        assertTrue(
            colorDistance(lightBlue.surfaceContainerHigh, lightBlue.surface) <
                colorDistance(lightBlue.surfaceContainerHighest, lightBlue.surface),
        )
    }

    @Test
    fun darkContainerColors_followAccentAndIncreaseInTintStrength() {
        val cyan = buildLavaNoteDarkColorScheme(Color(0xFF0097A7))
        val indigo = buildLavaNoteDarkColorScheme(Color(0xFF3F51B5))

        assertNotEquals(cyan.surfaceContainer, indigo.surfaceContainer)
        assertTrue(
            colorDistance(cyan.surfaceContainerLow, cyan.surface) <
                colorDistance(cyan.surfaceContainerHigh, cyan.surface),
        )
        assertTrue(
            colorDistance(cyan.surfaceContainerHigh, cyan.surface) <
                colorDistance(cyan.surfaceContainerHighest, cyan.surface),
        )
    }

    @Test
    fun accentDependentRoles_changeWithAccent() {
        val first = buildLavaNoteLightColorScheme(Color(0xFF1976D2))
        val second = buildLavaNoteLightColorScheme(Color(0xFF0097A7))

        assertNotEquals(first.primaryContainer, second.primaryContainer)
        assertNotEquals(first.secondary, second.secondary)
        assertNotEquals(first.secondaryContainer, second.secondaryContainer)
        assertNotEquals(first.outlineVariant, second.outlineVariant)
    }

    @Test
    fun unsupportedAccentFallsBackToDefaultBlue() {
        assertEquals("#1976D2", normalizeBlueAccent("#FF00FF"))
        assertEquals("#42a5f5", normalizeBlueAccent("#42a5f5"))
    }

    private fun colorDistance(first: Color, second: Color): Float =
        kotlin.math.abs(first.red - second.red) +
            kotlin.math.abs(first.green - second.green) +
            kotlin.math.abs(first.blue - second.blue)
}
