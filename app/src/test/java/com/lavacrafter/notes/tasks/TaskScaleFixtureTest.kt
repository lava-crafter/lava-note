// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import com.lavacrafter.notes.data.backup.toArchive
import com.lavacrafter.notes.data.backup.toSnapshot
import com.lavacrafter.notes.automation.TaskScaleFixture
import com.lavacrafter.notes.references.ObjectKinds
import com.lavacrafter.notes.references.TargetResolvers
import com.lavacrafter.notes.tasks.domain.*
import kotlinx.coroutines.runBlocking
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class TaskScaleFixtureTest {
    @Test fun deterministicScaleSnapshotAndCoreQueries() {
        val snapshot = TaskScaleFixture.snapshot()
        assertEquals(snapshot, TaskScaleFixture.snapshot())
        assertEquals(1000, snapshot.tasks.size)
        assertEquals(20, snapshot.boards.size)
        assertEquals(100, snapshot.tags.size)
        TaskRepository.validate(snapshot)

        val projection = TaskProjection(TaskTime(Clock.fixed(Instant.parse("2026-10-12T12:00:00Z"), ZoneId.of("UTC")), { ZoneId.of("UTC") }))
        val global = projection.filterTasks(snapshot, "global")
        assertEquals(global.size, global.map { it.id }.toSet().size)
        assertEquals(990, global.size)
        assertTrue(projection.filterTasks(snapshot, "global", TaskFilter(search = "needle")).isNotEmpty())
        assertTrue(projection.filterTasks(snapshot, "global", TaskFilter(
            requiredTagIds = setOf("category-1", "category-2"),
        )).any { it.id == "scale-task-0002" })
        assertTrue(projection.board(snapshot, "global", highlight = DateHighlight.Today).any { column -> column.tasks.any { it.highlighted } })
        val multiColumnTask = "scale-task-0002"
        assertEquals(2, projection.grouped(snapshot, "category")
            .count { column -> column.tasks.any { it.task.id == multiColumnTask } })
        assertEquals(TaskSort.values().toSet(), snapshot.boards.values.map { it.sort }.toSet())
        val beforeOrders = snapshot.orders
        projection.board(snapshot, "global", highlight = DateHighlight.Today)
        assertEquals(beforeOrders, snapshot.orders)
    }

    @Test fun archiveProtocolRoundTripsOptionalLinks() {
        val snapshot = TaskScaleFixture.snapshot(noteUuid = "note-uuid", folderUuid = "folder-uuid")
        assertEquals(snapshot, snapshot.toArchive().toSnapshot())
        val firstTask = snapshot.references.filter { it.source.id == "scale-task-0002" }
        assertEquals(2, firstTask.count { it.target.kind == ObjectKinds.NOTE })
        assertTrue(firstTask.any { it.target.kind == ObjectKinds.FOLDER })
    }

    @Test fun repositoryBatchIsAtomicAndAppliesValidChanges() = runBlocking {
        val initial = TaskScaleFixture.snapshot()
        val store = MemoryTaskStore(initial)
        val repository = TaskRepository(store, targets = TargetResolvers(emptyList()))
        try {
            repository.batch(setOf("scale-task-0002", "missing-task"), listOf(TaskBatchOperation.Complete))
            fail("Expected whole batch validation to reject the missing task")
        } catch (_: IllegalArgumentException) { }
        assertEquals(initial, store.value)
        repository.batch(setOf("scale-task-0002"), listOf(TaskBatchOperation.Complete))
        assertTrue(store.value.isCompleted("scale-task-0002"))
        assertEquals(initial.tasks.getValue("scale-task-0002").title,
            store.value.tasks.getValue("scale-task-0002").title)
    }
}
