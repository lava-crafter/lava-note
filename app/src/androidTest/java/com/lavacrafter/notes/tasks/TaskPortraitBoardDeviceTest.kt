// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.ColorFamily
import com.lavacrafter.notes.data.UiShapeProfile
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.ui.TasksScreen
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.design.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File

class TaskPortraitBoardDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private fun initial(): TaskBrowserState {
        val tasks = (0..11).map { TaskRecord("portrait-$it", "Task $it", 1, 1) }
        val snapshot = TaskDefaults.snapshot().let { it.copy(tasks = tasks.associateBy { it.id },
            boards = it.boards + ("global" to it.boards.getValue("global").copy(name = "A very long board title for portrait accessibility"))) }
        return TaskBrowserState(snapshot, TaskBrowserSession("global"), columns = listOf(ProjectedColumn("portrait", "Column",
            tasks.map { ProjectedTask(it, false, emptySet()) })), loading = false)
    }
    @Before fun prepare() {
        com.lavacrafter.notes.prepareUiPhase2Orientation()
        com.lavacrafter.notes.assertUiPhase2Orientation()
        InstrumentationRegistry.getArguments().getString("taskSystemFontScale")?.toFloat()?.let { expected ->
            assertEquals("Actual system font scale", expected, instrumentation.targetContext.resources.configuration.fontScale, .01f)
        }
        compose.runOnUiThread { compose.activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    private fun capture(name: String) {
        compose.waitForIdle()
        val dir = File(instrumentation.targetContext.getExternalFilesDir(null), "ui-phase10").apply { mkdirs() }
        check(device.takeScreenshot(File(dir, "$name.png")))
    }
    @Test fun logicalPortraitWidthFontAndThemeMatrixKeepsContentAndLastCardReachable() {
        var width by mutableStateOf(320)
        var font by mutableStateOf(1f)
        var dark by mutableStateOf(false)
        compose.setContent {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val density = LocalDensity.current.density * minOf(1f, maxWidth.value / 430f)
                CompositionLocalProvider(LocalDensity provides Density(density, font)) {
                    LavaTheme(lavaColorScheme(dark, ColorFamily.ORANGE), lavaThemeProfile(UiShapeProfile.EXPRESSIVE)) {
                        Surface(Modifier.requiredSize(width.dp, 720.dp).testTag("portrait-root")) {
                            TasksScreen(initial(), LavaWindowClass.Compact, {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {})
                        }
                    }
                }
            }
        }
        for (w in listOf(320, 360, 430)) for (scale in listOf(1f, 1.8f)) for (night in listOf(false, true)) {
            compose.runOnIdle { width = w; font = scale; dark = night }
            val root = compose.onNodeWithTag("portrait-root").fetchSemanticsNode().boundsInRoot
            val toolbar = compose.onNodeWithTag("task-toolbar").fetchSemanticsNode().boundsInRoot
            val board = compose.onNodeWithTag("task-columns").fetchSemanticsNode().boundsInRoot
            assertTrue("$w/$scale/$night: toolbar consumes content", toolbar.height < root.height * .25f)
            assertTrue("$w/$scale/$night: board too short", board.height > root.height * .7f)
            for (tag in listOf("task-back", "task-board-menu", "task-more-menu", "task-view-menu", "task-sort-menu", "task-filters", "task-new")) {
                val node = compose.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                assertTrue("$tag outside $w/$scale/$night", node.left >= root.left && node.right <= root.right && node.bottom <= root.bottom)
            }
            compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("task-column-portrait"))).performScrollToIndex(11)
            val last = compose.onNodeWithTag("task-card-portrait-11").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val create = compose.onNodeWithTag("task-new").fetchSemanticsNode().boundsInRoot
            assertTrue("Last card obscured by create action", last.bottom <= create.top)
            capture("width-$w-font-$scale-dark-$night")
        }
    }
    @Test fun actualPortraitKeyboardFiltersSelectionSortAndViewRemainReachable() {
        var state by mutableStateOf(initial())
        var font by mutableStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, font)) {
                LavaTheme(lavaColorScheme(false, ColorFamily.ORANGE), lavaThemeProfile(UiShapeProfile.EXPRESSIVE)) {
                    TasksScreen(state, LavaWindowClass.Compact, {}, {},
                        { state = state.copy(session = state.session.copy(search = it)) }, {}, {}, {},
                        { mode, group -> state = state.copy(view = TaskViewPreference(mode, group)) },
                        { sort -> state = state.copy(snapshot = state.snapshot!!.let { it.copy(boards = it.boards + ("global" to it.boards.getValue("global").copy(sort = sort))) }) }, {}, {}, {}, {})
                }
            }
        }
        for (scale in listOf(1f, 1.8f)) {
            compose.runOnIdle { font = scale; state = initial() }
            capture("actual-portrait-default-long-name-font-$scale")
            val before = compose.onNodeWithTag("task-columns").fetchSemanticsNode().boundsInRoot
            compose.onNodeWithTag("task-filters").performClick()
            compose.onNodeWithTag("task-filter-search").performClick().performTextInput("retained query")
            val ime = android.provider.Settings.Secure.getString(instrumentation.targetContext.contentResolver,
                android.provider.Settings.Secure.DEFAULT_INPUT_METHOD).substringBefore('/')
            assertTrue("Actual keyboard did not open", device.wait(Until.hasObject(By.pkg(ime)), 10000))
            compose.onNodeWithTag("task-filters-done").assertIsDisplayed()
            capture("actual-portrait-filters-keyboard-font-$scale")
            compose.onNodeWithTag("task-filters-done").performClick()
            compose.onNodeWithTag("task-filter-search").assertDoesNotExist()
            assertEquals(before, compose.onNodeWithTag("task-columns").fetchSemanticsNode().boundsInRoot)
            compose.onNodeWithTag("task-filters").performClick()
            compose.onNodeWithTag("task-filter-search").assertTextContains("retained query")
            compose.onNodeWithTag("task-filter-search").performImeAction()
            compose.onNodeWithTag("task-filters-done").performClick()
            compose.onNodeWithTag("task-more-menu").performClick()
            compose.onNodeWithTag("lava-menu-item:select-tasks").performClick()
            compose.onNodeWithTag("task-select-all").performClick()
            compose.onNodeWithTag("task-batch-actions").assertIsEnabled()
            compose.onNodeWithTag("task-new").assertDoesNotExist()
            compose.onNodeWithTag("task-filters").assertDoesNotExist()
            capture("actual-portrait-selection-font-$scale")
            compose.onNodeWithTag("task-selection-clear").performClick()
            compose.onNodeWithTag("task-batch-actions").assertIsNotEnabled()
            compose.onNodeWithTag("task-select-mode").performClick()
            compose.onNodeWithTag("task-sort-menu").performClick()
            compose.onNodeWithTag("lava-menu-item:MANUAL").assertIsSelected()
            compose.onNodeWithTag("lava-menu-item:DUE").performClick()
            compose.onNodeWithTag("task-sort-menu").assertTextContains(compose.activity.getString(R.string.task_browser_sort_due), substring = true)
            compose.onNodeWithTag("task-view-menu").performClick()
            compose.onNodeWithTag("lava-menu-item:TRASH").performClick()
            compose.onNodeWithTag("task-new").assertDoesNotExist()
            capture("actual-portrait-empty-trash-font-$scale")
            compose.onNodeWithTag("task-view-menu").performClick()
            compose.onNodeWithTag("lava-menu-item:BOARD").performClick()
            compose.onNodeWithTag("task-new").assertIsDisplayed()
        }
    }
}
