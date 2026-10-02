package com.lavacrafter.notes

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.lavacrafter.notes.app.AppContainer
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.AdvancedPressureSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import android.os.ParcelFileDescriptor

class AdvancedPressureSettingsComposeUiTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()
    private lateinit var container: AppContainer
    private lateinit var original: AdvancedPressureSettings

    @Before
    fun prepare() = runBlocking {
        container = AppContainer(composeRule.activity.applicationContext)
        original = container.appPreferences.advancedPressureSettings.first()
        container.appPreferences.setAdvancedPressureSettings(AdvancedPressureSettings())
    }

    @After
    fun restore() = runBlocking { container.appPreferences.setAdvancedPressureSettings(original) }

    @Test
    fun entryToolbarBackAndSystemBackReturnToMainSettings() {
        showSettings()
        composeRule.onNodeWithTag("settings-advanced-pressure").performScrollTo().performClick()
        composeRule.onNodeWithTag("advanced-pressure-root").assertIsDisplayed()
        composeRule.onNodeWithTag("advanced-pressure-back").performClick()
        composeRule.onNodeWithTag("settings-advanced-pressure").performScrollTo().performClick()
        waitForPage("advanced-pressure-root")
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
        waitForPage("settings-advanced-pressure")
        composeRule.onNodeWithTag("settings-advanced-pressure").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun draggingSavesOnReleaseAndCloseThumbsHaveSeparateHitAreas() {
        showSettings(advanced = true)
        val min = composeRule.onNodeWithTag("pressure-min-handle").getUnclippedBoundsInRoot()
        val max = composeRule.onNodeWithTag("pressure-max-handle").getUnclippedBoundsInRoot()
        assertTrue(min.bottom <= max.top)
        val node = composeRule.onNodeWithTag("pressure-min-handle")
        var savedDuringDrag = -1f
        node.performTouchInput { down(center); moveBy(Offset(70f, 0f)) }
        composeRule.runOnIdle { savedDuringDrag = runBlocking { container.appPreferences.advancedPressureSettings.first().minPressure } }
        assertEquals(0f, savedDuringDrag, 0f)
        node.performTouchInput { up() }
        composeRule.waitUntil(5_000) { runBlocking { container.appPreferences.advancedPressureSettings.first().minPressure > 0f } }
        setEndpoint("pressure-min-handle", 0.99f)
        assertEquals(0.99f, saved().minPressure, 0.00001f)
        setEndpoint("pressure-max-handle", 0.2f)
        assertEquals(1f, saved().maxPressure, 0.00001f)
        composeRule.onNodeWithTag("pressure-width-min-handle").performScrollTo()
        val wMin = composeRule.onNodeWithTag("pressure-width-min-handle").getUnclippedBoundsInRoot()
        val wMax = composeRule.onNodeWithTag("pressure-width-max-handle").getUnclippedBoundsInRoot()
        assertTrue(wMin.bottom <= wMax.top)
        setEndpoint("pressure-width-min-handle", 1f)
        assertEquals(saved().minWidth, saved().maxWidth, 0f)
        composeRule.onNodeWithTag("pressure-width-max-handle").performScrollTo().performTouchInput {
            swipe(center, center + Offset(60f, 0f), 300)
        }
        composeRule.waitUntil(5_000) { saved().maxWidth > 1f }
        assertEquals(1f, saved().minWidth, 0f)
    }

    @Test
    fun resetAndReentryPreserveTheAtomicConfiguration() {
        showSettings()
        composeRule.onNodeWithTag("settings-advanced-pressure").performScrollTo().performClick()
        setEndpoint("pressure-min-handle", 0.2f)
        setEndpoint("pressure-max-handle", 0.8f)
        setEndpoint("pressure-width-max-handle", 10f)
        setEndpoint("pressure-width-min-handle", 2f)
        assertEquals(AdvancedPressureSettings(0.2f, 0.8f, 2f, 10f), saved())
        composeRule.onNodeWithTag("pressure-live-indicator").performScrollTo()
        capture("pressure-limits")
        composeRule.onNodeWithTag("pressure-width-preview").performScrollTo()
        capture("pressure-width")
        composeRule.onNodeWithTag("advanced-pressure-back").performClick()
        waitForPage("settings-advanced-pressure")
        composeRule.onNodeWithTag("settings-advanced-pressure").performScrollTo().performClick()
        composeRule.onNodeWithTag("pressure-width-preview").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pressure-reset").performScrollTo().performClick()
        composeRule.waitUntil(5_000) { saved() == AdvancedPressureSettings() }
        composeRule.onNodeWithTag("pressure-live-indicator").performScrollTo()
        capture("pressure-defaults")
    }

    @Test
    fun pageWideTipPressureDoesNotConsumeControlsAndResetsOnUpAndBackground() {
        showSettings(advanced = true)
        val point = composeRule.onNodeWithTag("pressure-min-handle").fetchSemanticsNode().boundsInRoot.center
        dispatch(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_STYLUS, 0.37f, point)
        assertPressure(0.37f)
        dispatch(MotionEvent.ACTION_MOVE, MotionEvent.TOOL_TYPE_STYLUS, 1.2f, point)
        assertPressure(1f)
        dispatch(MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_STYLUS, 0f, point)
        assertPressure(0f)
        dispatch(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_FINGER, 0.8f, point)
        assertPressure(0f)
        dispatch(MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_FINGER, 0f, point)
        dispatch(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_ERASER, 0.8f, point)
        assertPressure(0f)
        dispatch(MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_ERASER, 0f, point)
        dispatch(MotionEvent.ACTION_HOVER_MOVE, MotionEvent.TOOL_TYPE_STYLUS, 0.8f, point)
        assertPressure(0f)
        dispatch(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_STYLUS, 0.6f, point)
        assertPressure(0.6f)
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertPressure(0f)
        dispatch(MotionEvent.ACTION_CANCEL, MotionEvent.TOOL_TYPE_STYLUS, 0f, point)
        setEndpoint("pressure-min-handle", 0.2f)
        assertEquals(0.2f, saved().minPressure, 0f)
    }

    private fun showSettings(advanced: Boolean = false) {
        val viewModel = SettingsViewModel(container.appPreferences)
        val backup = container.viewModelFactory.create(BackupViewModel::class.java)
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                if (advanced) AdvancedPressureSettingsScreen({}, viewModel)
                else SettingsScreen({}, viewModel, backup)
            }
        }
        waitForPage(if (advanced) "advanced-pressure-root" else "settings-advanced-pressure")
    }

    private fun waitForPage(tag: String) {
        composeRule.waitUntil(5_000) {
            runCatching { composeRule.onNodeWithTag(tag).fetchSemanticsNode() }.isSuccess
        }
        composeRule.waitForIdle()
    }

    private fun setEndpoint(tag: String, value: Float) {
        composeRule.onNodeWithTag(tag).performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
        composeRule.waitUntil(5_000) {
            val settings = saved()
            val actual = when (tag) {
                "pressure-min-handle" -> settings.minPressure
                "pressure-max-handle" -> settings.maxPressure
                "pressure-width-min-handle" -> settings.minWidth
                else -> settings.maxWidth
            }
            val target = when (tag) {
                "pressure-min-handle" -> value.coerceIn(0f, settings.maxPressure - 0.01f)
                "pressure-max-handle" -> value.coerceIn(settings.minPressure + 0.01f, 1f)
                "pressure-width-min-handle" -> value.coerceIn(0.25f, settings.maxWidth)
                else -> value.coerceIn(settings.minWidth, 40f)
            }
            kotlin.math.abs(actual - target) < 0.00001f
        }
    }

    private fun saved() = runBlocking { container.appPreferences.advancedPressureSettings.first() }

    private fun capture(name: String) {
        composeRule.waitForIdle()
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
            "screencap -p /data/local/tmp/lava-note-$name.png",
        )
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
    }

    private fun assertPressure(expected: Float) {
        composeRule.waitForIdle()
        val info = composeRule.onNodeWithTag("pressure-live-indicator").fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(expected, info.current, 0.00001f)
    }

    private fun dispatch(action: Int, tool: Int, pressure: Float, position: Offset) {
        composeRule.runOnUiThread {
            val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = tool }
            val coordinates = MotionEvent.PointerCoords().apply { x = position.x; y = position.y; this.pressure = pressure }
            val event = MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), action, 1,
                arrayOf(properties), arrayOf(coordinates), 0, 0, 1f, 1f, 0, 0,
                if (tool == MotionEvent.TOOL_TYPE_FINGER) InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_STYLUS, 0)
            try {
                if (action == MotionEvent.ACTION_HOVER_MOVE) composeRule.activity.dispatchGenericMotionEvent(event)
                else composeRule.activity.dispatchTouchEvent(event)
            } finally { event.recycle() }
        }
    }
}
