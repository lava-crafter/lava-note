// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import androidx.compose.ui.graphics.Color
import com.lavacrafter.notes.ui.design.LavaMotion
import com.lavacrafter.notes.data.UiShapeProfile
import com.lavacrafter.notes.ui.design.LavaShapes
import com.lavacrafter.notes.ui.design.buildLavaDarkColorScheme
import com.lavacrafter.notes.ui.design.buildLavaLightColorScheme
import com.lavacrafter.notes.ui.design.normalizeAccent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LavaNoteThemeColorTest {
    @Test
    fun lightContainerColors_followAccentAndIncreaseInTintStrength() {
        val lightBlue = buildLavaLightColorScheme(Color(0xFF42A5F5))
        val deepBlue = buildLavaLightColorScheme(Color(0xFF0D47A1))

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
        val cyan = buildLavaDarkColorScheme(Color(0xFF0097A7))
        val indigo = buildLavaDarkColorScheme(Color(0xFF3F51B5))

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
        val first = buildLavaLightColorScheme(Color(0xFF1976D2))
        val second = buildLavaLightColorScheme(Color(0xFF0097A7))

        assertNotEquals(first.primaryContainer, second.primaryContainer)
        assertNotEquals(first.secondary, second.secondary)
        assertNotEquals(first.secondaryContainer, second.secondaryContainer)
        assertNotEquals(first.outlineVariant, second.outlineVariant)
    }

    @Test
    fun invalidAccentFallsBackWhileValidCustomAccentIsPreserved() {
        assertEquals("#1976D2", normalizeAccent("invalid"))
        assertEquals("#FF00FF", normalizeAccent("#FF00FF"))
    }

    @Test
    fun shapeProfilesExposeDistinctMaterialShapeScales() {
        assertNotEquals(
            LavaShapes.forProfile(UiShapeProfile.EXPRESSIVE).medium,
            LavaShapes.forProfile(UiShapeProfile.SQUARE).medium,
        )
    }

    @Test
    fun shapeProfilesExposeMaterialMotionSchemesThroughLavaFacade() {
        assertNotEquals(
            LavaMotion.materialSchemeFor(UiShapeProfile.EXPRESSIVE),
            LavaMotion.materialSchemeFor(UiShapeProfile.SQUARE),
        )
    }

    private fun colorDistance(first: Color, second: Color): Float =
        kotlin.math.abs(first.red - second.red) +
            kotlin.math.abs(first.green - second.green) +
            kotlin.math.abs(first.blue - second.blue)
}
