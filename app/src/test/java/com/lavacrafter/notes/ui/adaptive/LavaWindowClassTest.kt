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
    fun settingsPresentationUsesAvailableWidthOnlyForMedium() {
        assertEquals(
            LavaSettingsLayout.SINGLE_PANE,
            LavaWindowClass(LavaWindowWidthClass.COMPACT).settingsLayout(900.dp),
        )
        assertEquals(
            LavaSettingsLayout.SINGLE_PANE,
            LavaWindowClass(LavaWindowWidthClass.MEDIUM).settingsLayout(719.dp),
        )
        assertEquals(
            LavaSettingsLayout.TWO_PANE,
            LavaWindowClass(LavaWindowWidthClass.MEDIUM).settingsLayout(720.dp),
        )
        assertEquals(
            LavaSettingsLayout.TWO_PANE,
            LavaWindowClass(LavaWindowWidthClass.EXPANDED).settingsLayout(500.dp),
        )
    }
}
