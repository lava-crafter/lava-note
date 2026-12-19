// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.compose.ui.test.hasContentDescription
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
import com.lavacrafter.notes.data.BrushSettingsSnapshot
import com.lavacrafter.notes.canvas.tools.CanvasBrushState
import com.lavacrafter.notes.canvas.tools.BrushPresetId
import com.lavacrafter.notes.canvas.ui.BrushPanelWithPenPage
import com.lavacrafter.notes.canvas.ui.openPenPage
import com.lavacrafter.notes.model.ToolType
import androidx.compose.runtime.mutableStateOf
import com.lavacrafter.notes.canvas.tools.CanvasBrushController
import com.lavacrafter.notes.canvas.tools.CanvasBrushSettingsEffect
import com.lavacrafter.notes.data.BrushKind
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.toPixelMap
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
    private lateinit var original: BrushSettingsSnapshot
    private lateinit var brushState: CanvasBrushState
    private lateinit var controller: CanvasBrushController
    private val settingsVisible = mutableStateOf(true)
    private var editedId = BrushPresetId.DefaultPen1

    @Before
    fun prepare() = runBlocking {
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).wakeUp()
        composeRule.runOnUiThread {
            composeRule.activity.setShowWhenLocked(true)
            composeRule.activity.setTurnScreenOn(true)
            composeRule.activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        container = AppContainer(composeRule.activity.applicationContext)
        original = container.appPreferences.brushSettings.first()
        brushState = CanvasBrushState()
        controller = CanvasBrushController(brushState, container.appPreferences)
        container.appPreferences.setBrushSettings(brushState.snapshot())
        controller.load()
    }

    @After
    fun restore() {
        composeRule.runOnIdle { settingsVisible.value = false }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        runBlocking {
            container.appPreferences.loadBrushSettings()
            container.appPreferences.setBrushSettings(original)
        }
    }

    @Test
    fun mainSettingsHasNoAdvancedPressureEntry() {
        val viewModel = SettingsViewModel(container.appPreferences)
        val backup = container.viewModelFactory.create(BackupViewModel::class.java)
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) { SettingsScreen({}, viewModel, backup) }
        }
        waitForPage(com.lavacrafter.notes.automation.AutomationTags.settingsStylusOnly)
        composeRule.onNodeWithTag("settings-advanced-pressure").assertDoesNotExist()
    }

    @Test
    fun eachPenHasItsOwnEntryAndBackReturnsToThePenPanel() {
        showSettings()
        editedId = BrushPresetId.DefaultPen2
        capture("pen-presets")
        openPressure(editedId)
        setEndpoint("pressure-min-handle", 0.2f)
        assertEquals(0.2f, saved().minPressure, 0f)
        assertEquals(AdvancedPressureSettings(), brushState.penPresets[0].pressureSettings)
        // A pen's page opens from the selected pen, so opening it selects the pen.
        assertEquals(BrushPresetId.DefaultPen2, brushState.selectedPenPresetId)
        // A default 0.68..1 dp preview can be subpixel at its midpoint; its RGB is
        // then coverage-composited with the background, not the opaque pen color.
        // Exercise real width controls and make an interior color sample unambiguous.
        setEndpoint("pressure-width-max-handle", 8f)
        setEndpoint("pressure-width-min-handle", 4f)
        assertEquals(4f, saved().minWidth, 0f)
        assertEquals(8f, saved().maxWidth, 0f)
        assertEquals(AdvancedPressureSettings(), brushState.penPresets[0].pressureSettings)
        composeRule.onNodeWithTag("pressure-width-preview").performScrollTo()
        capture("pen-blue-width")
        val preview = composeRule.onNodeWithTag("pressure-width-preview").captureToImage().toPixelMap()
        val pixel = preview[preview.width / 2, preview.height / 2]
        val color = brushState.penPresets[1].effectiveColor
        assertEquals(color.red, pixel.red, 0.01f)
        assertEquals(color.green, pixel.green, 0.01f)
        assertEquals(color.blue, pixel.blue, 0.01f)
        closePressure()
        backToPresets()
        openPressure(editedId)
        assertEquals(0.2f, saved().minPressure, 0f)
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
        waitForPage("pen-pressure-${editedId.value}")
        composeRule.onNodeWithTag("advanced-pressure-root").assertDoesNotExist()
        backToPresets()
        composeRule.onNodeWithTag("pen-preset-add").performClick()
        composeRule.waitUntil(5_000) { brushState.penPresets.size == 4 }
        val added = brushState.penPresets.last()
        assertEquals(color, added.effectiveColor)
        assertEquals(brushState.penPresets[1].pressureSettings, added.pressureSettings)
        composeRule.onNodeWithTag("pen-preset-${added.id.value}").performScrollTo().assertIsDisplayed()
        capture("pen-added")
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
        composeRule.runOnIdle { savedDuringDrag = runBlocking { saved().minPressure } }
        assertEquals(0f, savedDuringDrag, 0f)
        node.performTouchInput { up() }
        composeRule.waitUntil(5_000) { runBlocking { saved().minPressure > 0f } }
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
        openPressure(editedId)
        setEndpoint("pressure-min-handle", 0.2f)
        setEndpoint("pressure-max-handle", 0.8f)
        setEndpoint("pressure-width-max-handle", 10f)
        setEndpoint("pressure-width-min-handle", 2f)
        assertEquals(AdvancedPressureSettings(0.2f, 0.8f, 2f, 10f), saved())
        composeRule.onNodeWithTag("pressure-live-indicator").performScrollTo()
        capture("pressure-limits")
        composeRule.onNodeWithTag("pressure-width-preview").performScrollTo()
        capture("pressure-width")
        closePressure()
        openPressure(editedId)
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

    @Test
    fun longPressDragReordersAndPersistsWithoutChangingSelectionOrPenSettings() {
        val original = brushState.penPresets.map { it.snapshot() }
        showSettings()
        val slot = with(composeRule.density) { 184.dp.toPx() }
        composeRule.onNodeWithTag("pen-preset-${BrushPresetId.DefaultPen2.value}").performScrollTo().performTouchInput {
            down(Offset(width * 0.3f, centerY))
            advanceEventTime(700)
            moveBy(Offset(-slot, 0f), delayMillis = 150)
            up()
        }
        val expected = listOf(original[1], original[0], original[2])
        composeRule.runOnIdle {
            assertEquals(expected, brushState.penPresets.map { it.snapshot() })
            assertEquals(BrushPresetId.DefaultPen1, brushState.selectedPenPresetId)
        }
        composeRule.waitUntil(5_000) { runBlocking { container.appPreferences.brushSettings.first().penPresets } == expected }
        val restored = CanvasBrushState().apply { restore(runBlocking { container.appPreferences.brushSettings.first() }) }
        assertEquals(expected, restored.penPresets.map { it.snapshot() })
        capture("pen-reordered")
    }

    @Test
    fun canceledLongPressDragKeepsTheOriginalOrder() {
        val original = brushState.snapshot()
        showSettings()
        val node = composeRule.onNodeWithTag("pen-preset-${BrushPresetId.DefaultPen1.value}")
        val neighbor = composeRule.onNodeWithTag("pen-preset-${BrushPresetId.DefaultPen2.value}")
        val neighborLeft = neighbor.getUnclippedBoundsInRoot().left
        val slot = with(composeRule.density) { 184.dp.toPx() }
        node.performTouchInput {
            down(Offset(width * 0.3f, centerY))
            advanceEventTime(700)
            moveBy(Offset(slot * 0.75f, 0f), delayMillis = 150)
        }
        assertTrue(neighbor.getUnclippedBoundsInRoot().left < neighborLeft)
        composeRule.runOnIdle { assertEquals(original, brushState.snapshot()) }
        node.performTouchInput { cancel() }
        composeRule.runOnIdle { assertEquals(original, brushState.snapshot()) }
    }

    @Test
    fun ordinaryHorizontalSwipeScrollsWithoutReorderingOrSelectingAPen() {
        // At the floating panel's width, seven pens overflow the shelf.
        repeat(4) { brushState.addPenPreset() }
        brushState.selectedPenPresetId = BrushPresetId.DefaultPen1
        val original = brushState.snapshot()
        showSettings(width = 360.dp)
        val first = composeRule.onNodeWithTag("pen-preset-${BrushPresetId.DefaultPen1.value}")
        val initialLeft = first.getUnclippedBoundsInRoot().left
        // Start on the fifth pen, which is in view: the scrolling row's own bounds are its full content.
        first.performTouchInput {
            swipe(center + Offset(width * 4f, 0f), center, 200)
        }
        val left = first.getUnclippedBoundsInRoot().left
        assertTrue("first pen at $left, was $initialLeft", left < initialLeft)
        composeRule.runOnIdle { assertEquals(original, brushState.snapshot()) }
    }

    @Test
    fun draggingAtRightEdgeScrollsToOffscreenPensAndKeepsNewPenLast() {
        repeat(4) { brushState.addPenPreset() }
        brushState.selectedPenPresetId = BrushPresetId.DefaultPen1
        val original = brushState.penPresets.map { it.id }
        showSettings()
        val row = composeRule.onNodeWithTag("pen-preset-options").fetchSemanticsNode().boundsInRoot
        val node = composeRule.onNodeWithTag("pen-preset-${BrushPresetId.DefaultPen1.value}")
        val bounds = node.fetchSemanticsNode().boundsInRoot
        val edge = with(composeRule.density) { 8.dp.toPx() }
        node.performTouchInput {
            down(Offset(width * 0.3f, centerY))
            advanceEventTime(700)
            moveTo(Offset(row.right - bounds.left - edge, centerY), delayMillis = 150)
        }
        composeRule.waitUntil(8_000) {
            // The add slot stays in view; the shelf has scrolled once its last pen is in view.
            val last = composeRule.onNodeWithTag("pen-preset-${brushState.penPresets.last().id.value}").fetchSemanticsNode().boundsInRoot
            last.width > 0f && last.right <= row.right + 1f && last.left >= row.left
        }
        node.performTouchInput { up() }
        composeRule.runOnIdle { assertEquals(original.drop(1) + original.first(), brushState.penPresets.map { it.id }) }
        composeRule.onNodeWithTag("pen-preset-add").assertIsDisplayed()
    }

    @Test
    fun deleteFromPenSettingsPersistsAndLastPenCannotBeDeleted() {
        showSettings()
        openPen(BrushPresetId.DefaultPen2)
        composeRule.onNodeWithTag("pen-preset-delete").performScrollTo()
        capture("pen-delete")
        composeRule.onNodeWithTag("pen-preset-delete").performClick()
        waitForPage("pen-preset-options")
        composeRule.onNodeWithTag("advanced-pressure-root").assertDoesNotExist()
        // Pen 2 was selected to open its page; the next pen takes its place.
        assertEquals(BrushPresetId.DefaultPencil, brushState.selectedPenPresetId)
        composeRule.waitUntil(5_000) { runBlocking { container.appPreferences.brushSettings.first().penPresets.size } == 2 }
        openPen(BrushPresetId.DefaultPen1)
        composeRule.onNodeWithTag("pen-preset-delete").performScrollTo().performClick()
        waitForPage("pen-preset-options")
        assertEquals(BrushPresetId.DefaultPencil, brushState.selectedPenPresetId)
        composeRule.waitUntil(5_000) { runBlocking { container.appPreferences.brushSettings.first().penPresets.size } == 1 }
        val restored = CanvasBrushState().apply { restore(runBlocking { container.appPreferences.brushSettings.first() }) }
        assertEquals(listOf(BrushPresetId.DefaultPencil), restored.penPresets.map { it.id })
        openPen(BrushPresetId.DefaultPencil)
        composeRule.onNodeWithTag("pen-preset-delete").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.canvas_keep_one_pen)).performScrollTo().assertIsDisplayed()
        capture("pen-last-delete-disabled")
    }

    @Test
    fun deletedPencilAndBallpointCanBeRecreatedAfterLeavingAndReloading() {
        val defaults = brushState.penPresets.map { it.snapshot() }
        showSettings()
        for (id in listOf(BrushPresetId.DefaultPencil, BrushPresetId.DefaultPen2)) {
            openPen(id)
            composeRule.onNodeWithTag("pen-preset-delete").performScrollTo().performClick()
            waitForPage("pen-preset-options")
        }
        composeRule.runOnIdle { settingsVisible.value = false }
        composeRule.waitForIdle()
        val saved = runBlocking { container.appPreferences.loadBrushSettings() }
        assertEquals(1, saved.penPresets.size)
        composeRule.runOnIdle {
            brushState.restore(saved)
            settingsVisible.value = true
        }
        waitForPage("pen-preset-options")
        for (kind in listOf(BrushKind.PENCIL, BrushKind.BALLPOINT_PEN, BrushKind.FOUNTAIN_PEN)) {
            // A new pen copies the last one edited; its page gives it a kind.
            composeRule.onNodeWithTag("pen-preset-add").performClick()
            openPen(brushState.selectedPenPresetId)
            composeRule.onNodeWithTag("pen-kind-${kind.name}").performClick()
            composeRule.runOnIdle { assertEquals(kind, brushState.selectedPenPreset().kind) }
            backToPresets()
        }
        capture("pen-type-picker-result")
    }

    @Test
    fun penNamesEnforceTheLimitsAndStayIndependentAfterReopening() {
        showSettings()
        openPen(BrushPresetId.DefaultPen1)
        val field = composeRule.onNodeWithTag("pen-preset-name")
        field.performTextReplacement("写")
        composeRule.runOnIdle { assertEquals("写", brushState.penPresets[0].name) }
        field.performTextReplacement("")
        composeRule.runOnIdle { assertEquals("写", brushState.penPresets[0].name) }
        val ten = "一二三四五六七八九十"
        field.performTextReplacement(ten)
        field.performTextReplacement(ten + "一")
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(ten)))
        backToPresets()
        composeRule.onNodeWithTag("pen-preset-${BrushPresetId.DefaultPen1.value}").assert(hasContentDescription(ten))
        openPen(BrushPresetId.DefaultPen2)
        composeRule.onNodeWithTag("pen-preset-name").performTextReplacement("批注")
        composeRule.runOnIdle {
            assertEquals(ten, brushState.penPresets[0].name)
            assertEquals("批注", brushState.penPresets[1].name)
        }
        backToPresets()
        openPen(BrushPresetId.DefaultPen1)
        composeRule.onNodeWithTag("pen-preset-name").assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(ten)))
        capture("pen-name")
    }

    @Test
    fun pressureAndNameSurviveImmediateCanvasExit() {
        showSettings()
        openPen(BrushPresetId.DefaultPen1)
        composeRule.onNodeWithTag("pen-preset-name").performTextReplacement("速记")
        openPressure(BrushPresetId.DefaultPen1)
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("pressure-min-handle")
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0.2f)) }
        composeRule.runOnIdle { settingsVisible.value = false }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.autoAdvance = true
        composeRule.onNodeWithTag("advanced-pressure-root").assertDoesNotExist()
        val restored = CanvasBrushState()
        runBlocking { CanvasBrushController(restored, container.appPreferences).load() }
        assertEquals("速记", restored.penPresets[0].name)
        assertEquals(0.2f, restored.penPresets[0].pressureSettings.minPressure, 0f)
    }

    /** [width] limits the panel as the floating panel does; by default it is as wide as the screen. */
    private fun showSettings(advanced: Boolean = false, width: Dp = Dp.Unspecified) {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                if (!settingsVisible.value) return@LavaNoteTheme
                CanvasBrushSettingsEffect(controller)
                Box(Modifier.width(width)) {
                if (advanced) AdvancedPressureSettingsScreen(
                    settings = brushState.selectedPenPreset().pressureSettings,
                    color = brushState.selectedPenPreset().effectiveColor,
                    onSettingsChange = {
                        brushState.selectedPenPreset().pressureSettings = it
                        brushState.markPenEdited(brushState.selectedPenPresetId)
                    },
                    onNavigateBack = {},
                ) else BrushPanelWithPenPage(brushState)
                }
            }
        }
        waitForPage(if (advanced) "advanced-pressure-root" else "pen-preset-options")
    }

    /** Opens the page of pen [id], where its name, pressure settings and delete are. */
    private fun openPen(id: BrushPresetId) {
        composeRule.openPenPage(id)
        waitForPage("pen-pressure-${id.value}")
    }

    private fun openPressure(id: BrushPresetId) {
        openPen(id)
        composeRule.onNodeWithTag("pen-pressure-${id.value}").performScrollTo().performClick()
        waitForPage("advanced-pressure-root")
    }

    private fun closePressure() {
        composeRule.onNodeWithTag("advanced-pressure-back").performClick()
        composeRule.waitUntil(5_000) {
            runCatching { composeRule.onNodeWithTag("advanced-pressure-root").fetchSemanticsNode() }.isFailure
        }
    }

    private fun backToPresets() {
        composeRule.onNodeWithTag("panel-page-back").performClick()
        waitForPage("pen-preset-options")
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

    private fun saved() = runBlocking {
        container.appPreferences.brushSettings.first().penPresets.first { it.id == editedId.value }.pressureSettings
    }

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
