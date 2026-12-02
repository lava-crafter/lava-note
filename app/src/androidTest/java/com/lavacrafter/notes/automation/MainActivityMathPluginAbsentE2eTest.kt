// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.content.pm.PackageManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test

private val RED = android.graphics.Color.parseColor("#C62828")

/**
 * C3-3: with the math plugin uninstalled (run in group :absent), the production entry still opens
 * the note and its math page, a point's colour (style) is edited and saved, ink is drawn and saved on the
 * canvas, and both survive an activity recreation. Nothing is computed; nothing waits for the plugin.
 */
@LargeTest
class MainActivityMathPluginAbsentE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-c3-absent")

    @Test fun withoutThePluginTheMathPageAndCanvasStillEditAndSave() = with(driver) {
        assertThrows(PackageManager.NameNotFoundException::class.java) {
            context.packageManager.getPackageInfo("com.lavacrafter.math.plugin.debug", 0)
        }
        val fixture = DeviceTestFixture()
        val s = seedNoteWithPoint(fixture, "MATH-C3-ABSENT-01", "Math without plugin", "0.5", "1.5", typed = false)
        fun point() = source(s).geoObjects.single() as com.lavacrafter.notes.math.GeoObject.Point
        openNote(s.noteId)
        openMathWorkspaceFromCanvasMenu()
        tap(settledScreenOf(s.a))
        waitText(R.string.math_confirm_changes)
        type(R.string.math_custom_color_hex, "#C62828")
        waitEnabled(R.string.math_confirm_changes)
        clickText(R.string.math_confirm_changes)
        compose.waitUntil(15_000) { runCatching { point().color == RED }.getOrDefault(false) }
        waitKeyboardClosed()
        screenshot("1-recoloured.png")
        tapNode(compose.onNodeWithContentDescription(label(R.string.math_back)))
        waitCanvas()

        // Ink on the canvas saves as usual.
        drag(listOf(Offset(300f, 1500f), Offset(700f, 1600f), Offset(1000f, 1500f)))
        compose.waitUntil(15_000) { fixture.strokeCount(s.noteId) == 1 }
        screenshot("2-ink.png")

        compose.activityRule.scenario.recreate()
        waitCanvas()
        assertEquals(1, fixture.strokeCount(s.noteId))
        assertEquals(RED, point().color)
        assertEquals(0.5, point().x, 0.0)
    }
}
