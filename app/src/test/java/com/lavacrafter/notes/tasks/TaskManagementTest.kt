// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.ui.TaskManagementDialog
import com.lavacrafter.notes.references.TargetResolvers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TaskManagementTest {
    @get:Rule val compose = createComposeRule()
    @Test fun nonDragColumnReorderPreservesDefaultAndDoesNotModifyTaskTime() = runBlocking {
        val store = MemoryTaskStore()
        val repo = TaskRepository(store, targets = TargetResolvers(emptyList()))
        repo.setDefaultColumn("global", TaskScopes.tags("status"), TaskScopes.tag("status-1"))
        val task = repo.create(NewTask("Task"))
        val before = repo.snapshot().tasks.getValue(task)
        var operation: (suspend TaskRepository.() -> Unit)? = null
        compose.setContent { TaskManagementDialog(TaskBrowserState(snapshot = store.value, session = TaskBrowserSession(boardId = "global"), loading = false), { operation = it }, {}) }
        compose.onNodeWithTag("column-up-status-1").performScrollTo().performClick()
        repo.requireOperation(operation)
        assertEquals("status-1", store.value.columns.minBy { it.position }.tagId)
        assertEquals(TaskScopes.tag("status-1"), store.value.configurations.single().defaultColumnKey)
        assertEquals(before, store.value.tasks.getValue(task))
    }
    @Test fun boardDeleteRequiresExplicitConfirmation() = runBlocking {
        val store = MemoryTaskStore()
        val repo = TaskRepository(store, targets = TargetResolvers(emptyList()))
        val board = repo.createBoard("Ordinary board", TaskScopes.DATES)
        var operations = 0
        compose.setContent { TaskManagementDialog(TaskBrowserState(snapshot = store.value, session = TaskBrowserSession(boardId = board), loading = false), { operations++ }, {}) }
        compose.onNodeWithText("Delete").performClick()
        assertEquals(0, operations)
        compose.onAllNodesWithText("Delete").onLast().performClick()
        assertEquals(1, operations)
    }
    private suspend fun TaskRepository.requireOperation(block: (suspend TaskRepository.() -> Unit)?) { requireNotNull(block).invoke(this) }
}
