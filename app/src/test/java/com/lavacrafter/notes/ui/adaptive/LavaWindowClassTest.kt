// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.adaptive

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class LavaWindowClassTest {
    @Test
    fun widthThresholdsProduceAllThreeAppClasses() {
        assertEquals(LavaWindowWidthClass.COMPACT, LavaWindowWidthClass.fromWidth(599.dp))
        assertEquals(LavaWindowWidthClass.MEDIUM, LavaWindowWidthClass.fromWidth(600.dp))
        assertEquals(LavaWindowWidthClass.EXPANDED, LavaWindowWidthClass.fromWidth(840.dp))
    }

    @Test
    fun navigationPresentationMatchesEachWindowClass() {
        assertEquals(
            LavaNavigationLayout.MODAL,
            LavaWindowClass(LavaWindowWidthClass.COMPACT).navigation,
        )
        assertEquals(
            LavaNavigationLayout.RAIL,
            LavaWindowClass(LavaWindowWidthClass.MEDIUM).navigation,
        )
        assertEquals(
            LavaNavigationLayout.PERMANENT,
            LavaWindowClass(LavaWindowWidthClass.EXPANDED).navigation,
        )
    }

    @Test
    fun settingsPresentationUsesAvailableWidthForEveryWindowClass() {
        val expectedByWidth = mapOf(
            500 to LavaSettingsLayout.SINGLE_PANE,
            719 to LavaSettingsLayout.SINGLE_PANE,
            720 to LavaSettingsLayout.TWO_PANE,
            900 to LavaSettingsLayout.TWO_PANE,
        )

        LavaWindowWidthClass.entries.forEach { windowWidthClass ->
            expectedByWidth.forEach { (availableWidth, expectedLayout) ->
                assertEquals(
                    "$windowWidthClass at ${availableWidth}dp",
                    expectedLayout,
                    LavaWindowClass(windowWidthClass).settingsLayout(availableWidth.dp),
                )
            }
        }
    }
}
