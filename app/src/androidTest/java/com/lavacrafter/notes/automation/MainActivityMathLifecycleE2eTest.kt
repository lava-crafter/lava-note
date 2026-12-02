// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.os.SystemClock
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.lifecycle.Lifecycle
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

private const val PLUGIN = "com.lavacrafter.math.plugin.debug"

/**
 * C3-3: lifecycle during editing on the production math page. The app goes to the background (stopped)
 * with an unconfirmed edit open and comes back with it intact; the plugin process is killed and the
 * next edit reconnects and is evaluated exactly.
 */
@LargeTest
class MainActivityMathLifecycleE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-c3-lifecycle")

    @Test fun backgroundWithAnOpenEditKeepsItAndConfirmsExactly() = with(driver) {
        val fixture = DeviceTestFixture()
        val s = seedNoteWithPoint(fixture, "MATH-C3-LIFE-01", "Math lifecycle background", "1/3", "1/2")
        openNote(s.noteId)
        openMathWorkspaceFromCanvasMenu()
        waitSourceX(s, "1/3")
        editPoint(s.a, R.string.math_x, "1/7", confirm = false)
        hideKeyboard()
        screenshot("1-editing.png")

        // Background (stopped, as when another app comes to the front) and back.
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        SystemClock.sleep(2_000)
        // Nothing was confirmed: the source is unchanged while the app is in the background.
        assertEquals("1/3", source(s).pointExact("x"))
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitUntil(10_000) { compose.onAllNodesWithText("1/7").fetchSemanticsNodes().isNotEmpty() }
        screenshot("2-back.png")
        waitEnabled(R.string.math_confirm_changes)
        clickText(R.string.math_confirm_changes)
        waitSourceX(s, "1/7")
        assertEquals("1/2", source(s).pointExact("y"))
    }

    @Test fun killedPluginReconnectsForTheNextEdit() = with(driver) {
        val fixture = DeviceTestFixture()
        val s = seedNoteWithPoint(fixture, "MATH-C3-LIFE-02", "Math lifecycle plugin", "1/3", "1/2")
        openNote(s.noteId)
        openMathWorkspaceFromCanvasMenu()
        waitSourceX(s, "1/3")

        shell("am force-stop $PLUGIN")
        compose.waitUntil(10_000) { shell("pidof $PLUGIN").isBlank() }
        editPoint(s.a, R.string.math_x, "2/9")
        waitSourceX(s, "2/9")
        assertTrue("the plugin was started again", shell("pidof $PLUGIN").isNotBlank())

        // Once more, killed between two edits of the same open page.
        waitKeyboardClosed()
        shell("am force-stop $PLUGIN")
        compose.waitUntil(10_000) { shell("pidof $PLUGIN").isBlank() }
        editPoint(source(s), R.string.math_y, "5/11")
        compose.waitUntil(30_000) { runCatching { source(s).pointExact("y") == "5/11" }.getOrDefault(false) }
        assertEquals("2/9", source(s).pointExact("x"))
        screenshot("reconnected.png")
    }
}
