// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import android.os.Looper
import androidx.lifecycle.ViewModelStore
import com.lavacrafter.notes.references.TargetResolvers
import com.lavacrafter.notes.tasks.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24])
class TaskBatchViewModelTest {
    private class Store : TaskStore {
        val data = MutableStateFlow(TaskDefaults.snapshot())
        override suspend fun snapshot() = data.value
        override fun observe() = data
        override suspend fun <T> transaction(block: suspend (TaskSnapshot) -> Pair<TaskSnapshot, T>): T {
            val (next, result) = block(data.value); data.value = next; return result
        }
    }
    private class Preferences : TaskViewPreferenceStore {
        override val values = MutableStateFlow(TaskViewPreferences())
        override suspend fun selectBoard(boardId: String) = Unit
        override suspend fun setView(boardId: String, value: TaskViewPreference) = Unit
    }
    private suspend fun await(condition: () -> Boolean) = withTimeout(5_000) {
        while (!condition()) { shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS); delay(1) }
    }
    @Test fun batchFailureSurfacesErrorWithoutPartialWriteAndSuccessRefreshesProjection() = runBlocking {
        val backing = Store(); val repo = TaskRepository(backing, targets = TargetResolvers(emptyList()))
        val a = repo.create(NewTask("A")); val b = repo.create(NewTask("B"))
        val vm = TasksViewModel(repo, Preferences()); val owners = ViewModelStore().also { it.put("vm", vm) }
        try {
            await { !vm.state.value.loading }
            val before = repo.snapshot()
            vm.batchTasks(setOf(a, b), listOf(TaskBatchOperation.SetDue(3L), TaskBatchOperation.AddTags(setOf("missing"))))
            await { !vm.state.value.busy && vm.state.value.error != null }
            assertEquals(before, repo.snapshot())
            assertEquals(0L, vm.state.value.batchRevision)
            vm.dismissError()
            vm.batchTasks(setOf(a, b), listOf(TaskBatchOperation.Complete))
            await { !vm.state.value.busy && vm.state.value.snapshot?.isCompleted(a) == true }
            assertTrue(vm.state.value.snapshot!!.isCompleted(b))
            assertEquals(1L, vm.state.value.batchRevision)
            assertEquals(setOf(a, b), vm.state.value.columns.first { it.key == TaskScopes.tag("status-3") }.tasks.map { it.task.id }.toSet())
        } finally { owners.clear() }
    }
    @Test fun newBoardEntersStatusBoardWithManualSort() = runBlocking {
        val repo = TaskRepository(Store(), targets = TargetResolvers(emptyList()))
        val vm = TasksViewModel(repo, Preferences()); val owners = ViewModelStore().also { it.put("vm", vm) }
        try {
            await { !vm.state.value.loading }
            vm.setSearch("old filter")
            vm.createBoard("Project")
            await { !vm.state.value.busy && vm.state.value.board?.name == "Project" }
            assertEquals(TaskSort.MANUAL, vm.state.value.board!!.sort)
            assertEquals(TaskScopes.tags("status"), vm.state.value.board!!.activeScope)
            assertEquals("", vm.state.value.session.search)
            assertEquals((0..3).map { TaskScopes.tag("status-$it") }.toSet() + TaskScopes.FALLBACK, vm.state.value.columns.map { it.key }.toSet())
        } finally { owners.clear() }
    }
    @Test fun staleDropIsReportedAndLeavesSnapshotUnchanged() = runBlocking {
        val backing = Store(); val repo = TaskRepository(backing, targets = TargetResolvers(emptyList()))
        val a = repo.create(NewTask("A"))
        val vm = TasksViewModel(repo, Preferences()); val owners = ViewModelStore().also { it.put("vm", vm) }
        try {
            await { !vm.state.value.loading }
            val before = repo.snapshot()
            vm.dropTask(TaskDrop(a, "global", TaskScopes.DATES, "tag:status-0", "undated"))
            await { !vm.state.value.busy && vm.state.value.error != null }
            assertEquals(before, repo.snapshot())
        } finally { owners.clear() }
    }
}
