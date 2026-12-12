// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import com.lavacrafter.notes.ui.design.LavaMotion
import com.lavacrafter.notes.data.ThemeMode
import com.lavacrafter.notes.data.UiShapeProfile
import com.lavacrafter.notes.ui.design.LavaShapes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LavaNoteThemeColorTest {
    @Test
    fun themeModeFollowsTheSystemOnlyWhenAskedTo() {
        assertTrue(ThemeMode.SYSTEM.isDark(systemIsDark = true))
        assertFalse(ThemeMode.SYSTEM.isDark(systemIsDark = false))
        assertFalse(ThemeMode.LIGHT.isDark(systemIsDark = true))
        assertTrue(ThemeMode.DARK.isDark(systemIsDark = false))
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
}
