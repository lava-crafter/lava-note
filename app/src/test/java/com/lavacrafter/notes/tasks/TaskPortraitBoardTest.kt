// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.ui.TasksScreen
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w430dp-h800dp")
class TaskPortraitBoardTest {
    @get:Rule val compose = createComposeRule()
    private fun initial(): TaskBrowserState {
        val task = TaskRecord("t", "Visible task", 1, 1)
        val snapshot = TaskDefaults.snapshot().let { it.copy(tasks = mapOf("t" to task),
            boards = it.boards + ("global" to it.boards.getValue("global").copy(name = "A very long board title that must not displace actions"))) }
        return TaskBrowserState(snapshot, TaskBrowserSession("global"), columns = listOf(ProjectedColumn("c", "Column", listOf(ProjectedTask(task, false, emptySet())))), loading = false)
    }
    @Test fun longTitlesAndLargeFontsKeepMostPortraitHeightForBoardContent() {
        var width by mutableStateOf(320)
        var font by mutableStateOf(1f)
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f, font)) {
            MaterialTheme { Box(Modifier.requiredSize(width.dp, 760.dp).testTag("portrait-root")) {
                TasksScreen(initial(), LavaWindowClass.Compact, {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {})
            } }
        } }
        for (w in listOf(320, 360, 430)) for (scale in listOf(1f, 1.8f)) {
            compose.runOnIdle { width = w; font = scale }
            val root = compose.onNodeWithTag("portrait-root").fetchSemanticsNode().boundsInRoot
            val toolbar = compose.onNodeWithTag("task-toolbar").fetchSemanticsNode().boundsInRoot
            val board = compose.onNodeWithTag("task-columns").fetchSemanticsNode().boundsInRoot
            assertTrue("$w/$scale toolbar too tall: ${toolbar.height}", toolbar.height < root.height * .25f)
            assertTrue("$w/$scale board too short: ${board.height}", board.height > root.height * .7f)
            compose.onNodeWithTag("task-more-menu").assertIsDisplayed()
            compose.onNodeWithTag("task-filters").assertIsDisplayed()
            compose.onNodeWithTag("task-new").assertIsDisplayed()
            val new = compose.onNodeWithTag("task-new").fetchSemanticsNode().boundsInRoot
            assertTrue(new.right <= root.right && new.bottom <= root.bottom)
            compose.onNodeWithTag("task-card-t").assertIsDisplayed()
            compose.onNodeWithTag("task-select-mode").assertDoesNotExist()
        }
    }
    @Test fun filtersAreDismissibleAndKeepInputWithoutShrinkingTheBoard() {
        var state by mutableStateOf(initial())
        compose.setContent { MaterialTheme { TasksScreen(state, LavaWindowClass.Compact, {}, {},
            { state = state.copy(session = state.session.copy(search = it)) }, {}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}) } }
        val before = compose.onNodeWithTag("task-columns").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("task-filters").performClick()
        compose.onNodeWithTag("task-filter-search").performTextInput("needle")
        compose.onNodeWithTag("task-filter-search").performImeAction()
        compose.onNodeWithTag("task-filters-done").performClick()
        compose.onNodeWithTag("task-filter-search").assertDoesNotExist()
        assertEquals(before, compose.onNodeWithTag("task-columns").fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithTag("task-filters").performClick()
        compose.onNodeWithTag("task-filter-search").assertTextContains("needle")
    }
    @Test fun selectionReplacesNormalControlsAndExitRestoresThem() {
        compose.setContent { MaterialTheme { TasksScreen(initial(), LavaWindowClass.Compact, {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}) } }
        compose.onNodeWithTag("task-more-menu").performClick()
        compose.onNodeWithTag("lava-menu-item:select-tasks").performClick()
        compose.onNodeWithTag("task-filters").assertDoesNotExist()
        compose.onNodeWithTag("task-new").assertDoesNotExist()
        compose.onNodeWithTag("task-select-all").performClick()
        compose.onNodeWithTag("task-batch-actions").assertIsEnabled()
        compose.onNodeWithTag("task-selection-clear").performClick()
        compose.onNodeWithTag("task-batch-actions").assertIsNotEnabled()
        compose.onNodeWithTag("task-select-mode").performClick()
        compose.onNodeWithTag("task-filters").assertIsDisplayed()
        compose.onNodeWithTag("task-new").assertIsDisplayed()
    }
}
