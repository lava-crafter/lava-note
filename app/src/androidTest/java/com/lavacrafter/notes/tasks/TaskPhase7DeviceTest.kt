// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.lavacrafter.notes.R
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.ui.*
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TaskPhase7DeviceTest {
    @org.junit.Before fun prepareOrientation() {
        com.lavacrafter.notes.prepareUiPhase2Orientation()
        com.lavacrafter.notes.assertUiPhase2Orientation()
    }
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private class Store : TaskStore {
        var value = TaskDefaults.snapshot()
        override suspend fun snapshot() = value
        override suspend fun <T> transaction(block: suspend (TaskSnapshot) -> Pair<TaskSnapshot, T>): T {
            val (next, result) = block(value); value = next; return result
        }
    }
    private fun capture(name: String) {
        compose.waitForIdle()
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val dir = java.io.File(instrumentation.targetContext.getExternalFilesDir(null), "ui-phase7").apply { mkdirs() }
        check(androidx.test.uiautomator.UiDevice.getInstance(instrumentation).takeScreenshot(java.io.File(dir, "$name.png")))
    }
    private fun text(id: Int) = compose.activity.getString(id)
    @Test fun boardCreationAndSortShowCurrentSelection() {
        var snapshot by mutableStateOf(TaskDefaults.snapshot())
        var selected by mutableStateOf("global")
        var creating by mutableStateOf(false)
        var sort by mutableStateOf(TaskSort.MANUAL)
        compose.setContent { MaterialTheme {
            androidx.compose.foundation.layout.Column {
                TaskBoardMenu(snapshot, selected, false, { selected = it }, { creating = true })
                TaskSortMenu(sort, false, { sort = it })
            }
            if (creating) TaskCreateBoardDialog(snapshot, false, null, { name ->
                snapshot = snapshot.copy(boards = snapshot.boards + ("new" to TaskBoard("new", name, TaskScopes.tags("status"))))
                selected = "new"
            }, { creating = false })
        } }
        compose.onNodeWithTag("task-board-menu").performClick()
        compose.onNodeWithTag("lava-menu-item:global").assertIsSelected()
        capture("board-menu")
        compose.onNodeWithTag("lava-menu-item:new-board").performClick()
        compose.onNodeWithTag("task-board-name").performTextInput("Project")
        compose.onNode(hasText(text(R.string.task_board_create)) and hasClickAction() and hasAnyAncestor(hasTestTag("task-create-board-dialog"))).performClick()
        compose.waitUntil { !creating }
        compose.onNodeWithTag("task-board-menu").assertTextContains("Project")
        compose.onNodeWithTag("task-sort-menu").performClick()
        compose.onNodeWithTag("lava-menu-item:MANUAL").assertIsSelected()
        capture("sort-menu")
        compose.onNodeWithTag("lava-menu-item:DUE").performClick()
        compose.onNodeWithTag("task-sort-menu").assertTextContains(text(R.string.task_browser_sort_due), substring = true)
    }
    @Test fun multiSourceMoveIsExplicitAndAddRetainsMemberships() = runBlocking {
        val store = Store(); val repo = TaskRepository(store, targets = com.lavacrafter.notes.references.TargetResolvers(emptyList()))
        val a = repo.createBoard("A", TaskScopes.tags("status")); val b = repo.createBoard("B", TaskScopes.tags("status"))
        val c = repo.createBoard("C", TaskScopes.tags("status")); val id = repo.create(NewTask("Task"))
        repo.batch(setOf(id), listOf(TaskBatchOperation.AddToBoard(a), TaskBatchOperation.AddToBoard(b)))
        var snapshot by mutableStateOf(repo.snapshot())
        compose.setContent { MaterialTheme { TaskMembershipDialog(snapshot, id, "global", false, null,
            { runBlocking { repo.batch(setOf(id), listOf(it)); snapshot = repo.snapshot() } }, {}, {}) } }
        compose.onNode(hasText(text(R.string.task_editor_transfer_board)) and hasClickAction()).assertIsNotEnabled()
        compose.onNodeWithTag("membership-source-$a").performScrollTo().performClick()
        compose.onNodeWithTag("membership-target-$c").performScrollTo().performClick()
        capture("membership")
        compose.onNode(hasText(text(R.string.task_editor_transfer_board)) and hasClickAction()).performClick()
        assertFalse(BoardMembership(a, id) in repo.snapshot().memberships)
        assertTrue(BoardMembership(b, id) in repo.snapshot().memberships)
        assertTrue(BoardMembership(c, id) in repo.snapshot().memberships)
        assertTrue(BoardMembership("global", id) in repo.snapshot().memberships)
        compose.onNodeWithTag("membership-mode-add").performScrollTo().performClick()
        compose.onNodeWithTag("membership-target-$a").performScrollTo().performClick()
        compose.onNode(hasText(text(R.string.task_editor_add_board)) and hasClickAction()).performClick()
        assertEquals(setOf("global", a, b, c), repo.snapshot().memberships.filter { it.taskId == id }.map { it.boardId }.toSet())
        Unit
    }
    @Test fun creatingDestinationFromGlobalWithoutCustomSourceAddsAndKeepsGlobal() = runBlocking {
        val repo = TaskRepository(Store(), targets = com.lavacrafter.notes.references.TargetResolvers(emptyList()))
        val id = repo.create(NewTask("Unassigned"))
        var snapshot by mutableStateOf(repo.snapshot())
        compose.setContent { MaterialTheme { TaskMembershipDialog(snapshot, id, "global", false, null,
            { runBlocking { repo.batch(setOf(id), listOf(it)); snapshot = repo.snapshot() } },
            { name -> runBlocking { repo.createBoard(name, TaskScopes.tags("status")); snapshot = repo.snapshot() } }, {}) } }
        compose.onNodeWithText(text(R.string.task_board_create)).performScrollTo().performClick()
        compose.onNodeWithTag("task-board-name").performTextInput("New destination")
        compose.onNode(hasText(text(R.string.task_board_create)) and hasClickAction() and hasAnyAncestor(hasTestTag("task-create-board-dialog"))).performClick()
        compose.onNodeWithTag("task-board-name").assertDoesNotExist()
        compose.onNodeWithTag("membership-preview").performScrollTo().assertTextContains("New destination", substring = true)
        compose.onNode(hasText(text(R.string.task_editor_add_board)) and hasClickAction()).performClick()
        val destination = repo.snapshot().boards.values.single { it.name == "New destination" }.id
        assertTrue(BoardMembership(destination, id) in repo.snapshot().memberships)
        assertTrue(BoardMembership("global", id) in repo.snapshot().memberships)
        Unit
    }
    @Test fun batchFailureKeepsSelectionAndParametersThenSuccessClearsThem() {
        val snapshot = TaskDefaults.snapshot().let { it.copy(tasks = mapOf("t" to TaskRecord("t", "Selected task", 1, 1))) }
        var state by mutableStateOf(TaskBrowserState(snapshot = snapshot, session = TaskBrowserSession("global"), loading = false,
            columns = listOf(ProjectedColumn("c", "Column", listOf(ProjectedTask(snapshot.tasks.getValue("t"), false, emptySet()))))))
        var attempts = 0
        compose.setContent { MaterialTheme { TasksScreen(state, LavaWindowClass.Compact, {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {},
            onBatch = { ids, ops ->
                assertEquals(setOf("t"), ids); assertEquals(listOf(TaskBatchOperation.Complete), ops)
                attempts++
                state = if (attempts == 1) state.copy(error = "Injected write failure") else state.copy(error = null, batchRevision = 1)
            }) } }
        compose.onNodeWithTag("task-more-menu").performClick()
        compose.onNodeWithTag("lava-menu-item:select-tasks").performClick()
        compose.onNodeWithTag("task-select-all").performClick()
        compose.onNodeWithTag("task-batch-actions").performClick()
        compose.onNodeWithTag("batch-action").performClick()
        compose.onNodeWithText(text(R.string.task_actions_complete)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.task_actions_apply)).performClick()
        compose.onNodeWithTag("batch-failure").assertTextEquals("Injected write failure")
        capture("batch-retry")
        compose.onNodeWithText(text(R.string.task_actions_apply)).performClick()
        compose.onNodeWithTag("batch-action").assertDoesNotExist()
        compose.onNodeWithTag("task-selection-count").assertDoesNotExist()
        assertEquals(2, attempts)
    }
}
