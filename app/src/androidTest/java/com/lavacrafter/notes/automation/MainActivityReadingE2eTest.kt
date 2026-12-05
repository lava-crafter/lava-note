// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.view.WindowManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.canvas.ui.ReadingPowerEnvironment
import com.lavacrafter.notes.canvas.ui.ReadingScreenOnPolicy
import com.lavacrafter.notes.canvas.ui.ReadingScreenOnStatus
import com.lavacrafter.notes.data.AppPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@LargeTest
class MainActivityReadingE2eTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()
    private var originalReadingKeepScreenOn: Boolean? = null
    private var originalReadingTimeoutMinutes: Int? = null

    @After
    fun restoreReadingPreference() {
        originalReadingKeepScreenOn?.let { original ->
            runBlocking { AppPreferences(composeRule.activity).setReadingKeepScreenOnEnabled(original) }
        }
        originalReadingTimeoutMinutes?.let { original ->
            runBlocking { AppPreferences(composeRule.activity).setReadingScreenOnTimeoutMinutes(original) }
        }
    }

    @Test
    fun seededNoteEntersAndExitsReadingModeWithoutWorkspaceChrome() {
        val fixture = DeviceTestFixture()
        val testId = "READING-E2E-01"
        fixture.reset(TestRun.runId, testId)
        val preferences = AppPreferences(fixture.context)
        originalReadingKeepScreenOn = runBlocking { preferences.readingKeepScreenOnEnabled.first() }
        originalReadingTimeoutMinutes = runBlocking { preferences.readingScreenOnTimeoutMinutes.first() }
        val verifyInteractionTimeout = InstrumentationRegistry.getArguments()
            .getString("readingTimeoutCheck")
            ?.toBoolean() == true
        runBlocking {
            preferences.setReadingKeepScreenOnEnabled(true)
            if (verifyInteractionTimeout) preferences.setReadingScreenOnTimeoutMinutes(1)
        }
        val noteId = fixture.seedMultiPageNote(TestRun.runId, testId, "Reading automation note", pageCount = 3)

        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("canvas-action-more").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("canvas-action-more").performClick()
        listOf(
            "lava-menu-item:add",
            "lava-menu-item:export-pdf",
            "lava-menu-item:reading-mode",
            "lava-menu-item:math-workspace",
        ).forEach { actionTag ->
            composeRule.onNodeWithTag(actionTag).assertIsDisplayed()
        }
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("lava-menu-item:reading-mode").fetchSemanticsNodes().isNotEmpty()
        }

        DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "reading", "enter-requested")
        composeRule.onNodeWithTag("lava-menu-item:reading-mode").performClick()
        composeRule.onNodeWithTag("reading-surface").assertIsDisplayed()
        val expectedScreenOnStatus = currentScreenOnStatus()
        if (expectedScreenOnStatus == ReadingScreenOnStatus.Active) {
            composeRule.waitUntil(timeoutMillis = 5_000L) { keepScreenOnFlagIsSet() }
            assertTrue("reading mode should keep the screen on when policy is active", keepScreenOnFlagIsSet())
        } else {
            assertFalse("power policy should suppress the keep-screen-on flag", keepScreenOnFlagIsSet())
        }
        composeRule.onAllNodesWithTag("canvas-action-more").assertCountEquals(0)
        composeRule.onAllNodesWithTag("canvas-action-toggle-sidebar").assertCountEquals(0)
        composeRule.onAllNodesWithTag("fast-scroll-thumb").assertCountEquals(0)
        // Controls start hidden so the whole page is readable.
        composeRule.onAllNodesWithTag("reading-action-exit").assertCountEquals(0)
        assertReadingPage(1)

        val surface = composeRule.onNodeWithTag("reading-surface")
        surface.performTouchInput { swipeLeft() }
        assertReadingPage(2)
        surface.performTouchInput { click(Offset(width * 0.9f, centerY)) }
        assertReadingPage(3)
        // Past the last page the swipe springs back.
        surface.performTouchInput { swipeLeft() }
        assertReadingPage(3)
        surface.performTouchInput { swipeRight() }
        assertReadingPage(2)
        surface.performTouchInput { click(Offset(width * 0.1f, centerY)) }
        assertReadingPage(1)
        // A vertical drag never turns the page.
        surface.performTouchInput { swipeUp() }
        assertReadingPage(1)
        surface.performTouchInput { click(Offset(width * 0.9f, centerY)) }
        assertReadingPage(2)
        // Accessibility services turn pages through the surface's custom actions.
        performReadingSurfaceAction(R.string.canvas_reading_next_page)
        assertReadingPage(3)
        assertFalse(
            "the last page offers no next page action",
            readingSurfaceActionLabels().contains(composeRule.activity.getString(R.string.canvas_reading_next_page)),
        )
        performReadingSurfaceAction(R.string.canvas_reading_previous_page)
        assertReadingPage(2)

        showReadingControls()
        composeRule.onNodeWithTag("reading-page-indicator").assertTextEquals("2 / 3")
        composeRule.onNodeWithTag("reading-screen-on-status").assertTextEquals(statusText(expectedScreenOnStatus))
        composeRule.onNodeWithTag("reading-action-fit-page")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertIsEnabled()
            .performClick()
        surface.performTouchInput { click(center) }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("reading-action-exit").fetchSemanticsNodes().isEmpty()
        }
        if (verifyInteractionTimeout && expectedScreenOnStatus == ReadingScreenOnStatus.Active) {
            composeRule.waitUntil(timeoutMillis = 70_000L) { !keepScreenOnFlagIsSet() }
            assertFalse("reading inactivity should clear the keep-screen-on flag", keepScreenOnFlagIsSet())
        }
        showReadingControls()
        composeRule.onNodeWithTag("reading-action-exit").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { !keepScreenOnFlagIsSet() }
        assertFalse("leaving reading mode should clear the keep-screen-on flag", keepScreenOnFlagIsSet())
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("canvas-action-more").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("canvas-action-more").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("lava-menu-item:reading-mode").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lava-menu-item:reading-mode").assertIsDisplayed()
        DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "reading", "exit-confirmed")
        fixture.writeStateSnapshot(TestRun.runId, testId, "reading-e2e")
    }

    private fun keepScreenOnFlagIsSet(): Boolean =
        composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0

    private fun currentScreenOnStatus(): ReadingScreenOnStatus {
        val battery = composeRule.activity.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val environment = ReadingPowerEnvironment(
            powerSaveMode = (composeRule.activity.getSystemService(PowerManager::class.java))?.isPowerSaveMode == true,
            batteryPercent = if (level >= 0 && scale > 0) level * 100 / scale else null,
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL,
        )
        return ReadingScreenOnPolicy.resolve(
            enabledByUser = true,
            environment = environment,
            interactionTimedOut = false,
        )
    }

    private fun statusText(status: ReadingScreenOnStatus): String = composeRule.activity.getString(
        when (status) {
            ReadingScreenOnStatus.Active -> R.string.canvas_reading_screen_on_active
            ReadingScreenOnStatus.DisabledByUser -> R.string.canvas_reading_screen_on_disabled
            ReadingScreenOnStatus.DisabledByPowerSaver -> R.string.canvas_reading_screen_on_power_saver
            ReadingScreenOnStatus.DisabledByLowBattery -> R.string.canvas_reading_screen_on_low_battery
            ReadingScreenOnStatus.InteractionTimedOut -> R.string.canvas_reading_screen_on_timed_out
        }
    )

    /** A centre tap waits out the double tap timeout before it toggles the controls. */
    private fun showReadingControls() {
        composeRule.onNodeWithTag("reading-surface").performTouchInput { click(center) }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("reading-action-exit").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("reading-action-exit").assertIsDisplayed()
    }

    private fun readingSurfaceActionLabels(): List<String> =
        composeRule.onNodeWithTag("reading-surface").fetchSemanticsNode()
            .config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }

    private fun performReadingSurfaceAction(labelRes: Int) {
        val label = composeRule.activity.getString(labelRes)
        val action = composeRule.onNodeWithTag("reading-surface").fetchSemanticsNode()
            .config[SemanticsActions.CustomActions].single { it.label == label }
        composeRule.runOnUiThread { action.action() }
    }

    private fun assertReadingPage(page: Int) {
        val expected = "$page / 3"
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("reading-surface").fetchSemanticsNodes().singleOrNull()
                ?.config?.getOrNull(SemanticsProperties.StateDescription) == expected
        }
        composeRule.onNodeWithTag("reading-surface")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expected))
    }
}
