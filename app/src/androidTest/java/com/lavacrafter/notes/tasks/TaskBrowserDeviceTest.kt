// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.ColorFamily
import com.lavacrafter.notes.data.UiShapeProfile
import com.lavacrafter.notes.references.TargetResolvers
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.ui.TaskManagementDialog
import com.lavacrafter.notes.tasks.ui.TasksScreen
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.design.LavaTheme
import com.lavacrafter.notes.ui.design.lavaColorScheme
import com.lavacrafter.notes.ui.design.lavaThemeProfile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TaskBrowserDeviceTest {
    @org.junit.Before fun prepareOrientation() {
        com.lavacrafter.notes.prepareUiPhase2Orientation()
        com.lavacrafter.notes.assertUiPhase2Orientation()
    }
    private class MemoryTaskStore(var value: TaskSnapshot = TaskDefaults.snapshot()) : TaskStore {
        override suspend fun snapshot() = value
        override suspend fun <T> transaction(block: suspend (TaskSnapshot) -> Pair<TaskSnapshot, T>): T {
            val (after, result) = block(value)
            value = after
            return result
        }
    }
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val task = TaskRecord("t", "Device task", 1, 1)
    private fun state(mode: TaskViewMode = TaskViewMode.BOARD, highlighted: Boolean = false) = TaskBrowserState(
        snapshot = TaskSnapshot(TaskRoles("status", "done", "default", "b"), tasks = mapOf("t" to task), boards = mapOf("b" to TaskBoard("b", "Board", "all"))),
        session = TaskBrowserSession(boardId = "b", highlight = if (highlighted) "today" else null),
        view = TaskViewPreference(mode),
        columns = listOf(ProjectedColumn("c1", "Column one", listOf(ProjectedTask(task, false, emptySet()))), ProjectedColumn("c2", "Column two", emptyList())),
        trash = if (mode == TaskViewMode.TRASH) listOf(task) else emptyList(), loading = false,
    )
    @androidx.compose.runtime.Composable
    private fun themed(content: @androidx.compose.runtime.Composable () -> Unit) = LavaTheme(
        lavaColorScheme(false, ColorFamily.ORANGE), lavaThemeProfile(UiShapeProfile.EXPRESSIVE), content,
    )
    private fun show(mode: TaskViewMode = TaskViewMode.BOARD, highlighted: Boolean = false,
                    edit: () -> Unit = {}) {
        compose.setContent { themed {
            TasksScreen(
                state(mode, highlighted),
                LavaWindowClass.Compact,
                {},
                {},
                {},
                {},
                {},
                {},
                { _, _ -> },
                {},
                {},
                { edit() },
                {},
                {}
            )
        } }
    }

    @Test fun dimmedCardIsClickableAndBoardIsHorizontal() {
        var edits = 0
        show(highlighted = true, edit = { edits++ })
        compose.onNodeWithText("Column one").assertExists()
        compose.onNodeWithTag("task-card-t").performClick()
        assertEquals(1, edits)
        compose.onNodeWithTag("task-columns").performScrollToIndex(1)
        compose.onNodeWithText("Column two").assertExists()
    }

    @Test fun switchingBoardsRestoresHorizontalPosition() {
        val initial = state().copy(columns = (1..5).map { ProjectedColumn("c$it", "Column $it", emptyList()) })
        val current = mutableStateOf(initial)
        compose.setContent { themed { TasksScreen(
            current.value,
            LavaWindowClass.Compact,
            {},
            {},
            {},
            {},
            {},
            {},
            { _, _ -> },
            {},
            {},
            {},
            {},
            {}
        ) } }
        compose.onNodeWithTag("task-columns").performScrollToIndex(2)
        compose.onNodeWithText("Column 3").assertIsDisplayed()
        compose.runOnIdle { current.value = initial.copy(session = initial.session.copy(boardId = "other")) }
        compose.onNodeWithText("Column 1").assertIsDisplayed()
        compose.runOnIdle { current.value = initial }
        compose.onNodeWithText("Column 3").assertIsDisplayed()
    }

    @Test fun groupedViewIsVerticalAndCardsRemainEditable() {
        var edited = false
        compose.setContent { themed { TasksScreen(
            state(TaskViewMode.GROUPED),
            LavaWindowClass.Compact,
            {},
            {},
            {},
            {},
            {},
            {},
            { _, _ -> },
            {},
            {},
            { edited = true },
            {},
            {}
        ) } }
        compose.onNodeWithTag("task-grouped-list").assertExists()
        compose.onNodeWithText("Column two").assertExists()
        compose.onNodeWithTag("task-card-t").performClick()
        assertTrue(edited)
    }

    @Test fun trashCardOpensDetailWithoutInlineDestructiveActions() {
        var opened = 0
        show(TaskViewMode.TRASH, edit = { opened++ })
        compose.onNodeWithTag("task-card-t").performClick()
        assertEquals(1, opened)
        compose.onNodeWithText(compose.activity.getString(R.string.task_browser_restore)).assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.task_browser_permanent_delete)).assertDoesNotExist()
    }

    @Test fun movingColumnUpPreservesDefaultAndTaskSnapshot() = runBlocking {
        val store = MemoryTaskStore()
        val repo = TaskRepository(store, targets = TargetResolvers(emptyList()))
        repo.setDefaultColumn("global", TaskScopes.tags("status"), TaskScopes.tag("status-1"))
        val id = repo.create(NewTask("Task"))
        val before = repo.snapshot().tasks.getValue(id)
        var operation: (suspend TaskRepository.() -> Unit)? = null
        compose.setContent { themed { TaskManagementDialog(TaskBrowserState(snapshot = store.value, session = TaskBrowserSession(boardId = "global"), loading = false), { operation = it }, {}) } }
        compose.onNodeWithTag("column-up-status-1").performScrollTo().performClick()
        requireNotNull(operation).invoke(repo)
        assertEquals("status-1", store.value.columns.minBy { it.position }.tagId)
        assertEquals(TaskScopes.tag("status-1"), store.value.configurations.single().defaultColumnKey)
        assertEquals(before, store.value.tasks.getValue(id))
    }
}
