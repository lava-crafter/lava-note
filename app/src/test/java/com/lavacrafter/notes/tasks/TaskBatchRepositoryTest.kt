// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.references.TargetResolvers
import java.time.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TaskBatchRepositoryTest {
    private val store = MemoryTaskStore()
    private var millis = Instant.parse("2026-10-07T12:00:00Z").toEpochMilli()
    private val clock = object : Clock() {
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant() = Instant.ofEpochMilli(millis)
    }
    private val repository = TaskRepository(store, TaskTime(clock), TargetResolvers(emptyList()), { "batch-${millis++}" })
    private suspend fun add(title: String, tags: Set<String> = emptySet()) = repository.create(NewTask(title, tagIds = tags))
    private suspend fun rejected(ids: Set<String>, ops: List<TaskBatchOperation>) {
        val before = store.value
        assertTrue(runCatching { repository.batch(ids, ops) }.isFailure)
        assertEquals(before, store.value)
    }

    @Test fun oneBatchAppliesEveryOperationCategoryAcrossSelection() = runBlocking {
        val a = add("A", setOf("status-1")); val b = add("B", setOf("status-1"))
        val board = repository.createBoard("Project", TaskScopes.tags("status"))
        val destination = repository.createBoard("Destination", TaskScopes.tags("status"))
        val ops = listOf(TaskBatchOperation.SetGroupTags("status", setOf("status-2")),
            TaskBatchOperation.AddTags(setOf("category-0")), TaskBatchOperation.RemoveTags(setOf("category-0")),
            TaskBatchOperation.SetDue(1234L), TaskBatchOperation.AddToBoard(board), TaskBatchOperation.RemoveFromBoard(board),
            TaskBatchOperation.AddToBoard(board), TaskBatchOperation.TransferBoard(board, destination), TaskBatchOperation.Complete,
            TaskBatchOperation.Reopen)
        repository.batch(setOf(a, b), ops)
        for (id in setOf(a, b)) {
            assertEquals(setOf("status-2"), store.value.tagsFor(id).filter { it.groupId == "status" }.map { it.id }.toSet())
            assertEquals(1234L, store.value.tasks.getValue(id).dueAtUtcMillis)
            assertTrue(BoardMembership(destination, id) in store.value.memberships)
            assertFalse(store.value.isCompleted(id))
        }
    }

    @Test fun protectedGlobalTransferAndStaleSelectionRollbackWholeBatch() = runBlocking {
        val id = add("A"); val board = repository.createBoard("Project", TaskScopes.tags("status"))
        repository.batch(setOf(id), listOf(TaskBatchOperation.AddToBoard(board)))
        rejected(setOf(id), listOf(TaskBatchOperation.SetDue(77L), TaskBatchOperation.RemoveFromBoard("global")))
        rejected(setOf(id), listOf(TaskBatchOperation.SetDue(77L), TaskBatchOperation.TransferBoard("global", board)))
        rejected(setOf(id, "missing"), listOf(TaskBatchOperation.Delete))
        repository.delete(setOf(id))
        rejected(setOf(id), listOf(TaskBatchOperation.AddToBoard(board)))
    }

    @Test fun multiColumnTagSelectionDeduplicatesAndBatchFailuresNeverPartiallyMutate() = runBlocking {
        val a = add("A"); val b = add("B")
        repository.batch(setOf(a), listOf(TaskBatchOperation.AddTags(setOf("category-0", "category-1"))))
        assertEquals(setOf("category-0", "category-1"), store.value.tagsFor(a).filter { it.groupId == "category" }.map { it.id }.toSet())
        rejected(setOf(a, b), listOf(TaskBatchOperation.SetDue(99L), TaskBatchOperation.AddTags(setOf("missing"))))
        rejected(setOf(a, b), listOf(TaskBatchOperation.AddToBoard("unknown")))
        rejected(setOf(a, b), listOf(TaskBatchOperation.Delete, TaskBatchOperation.SetDue(55L)))
    }

    @Test fun membershipAndManualSortDoNotChangeModifiedTime() = runBlocking {
        val id = add("A")
        val modified = store.value.tasks.getValue(id).updatedAtUtcMillis
        val board = repository.createBoard("Project", TaskScopes.tags("status"))
        millis += 10_000
        repository.batch(setOf(id), listOf(TaskBatchOperation.AddToBoard(board)))
        assertEquals(modified, store.value.tasks.getValue(id).updatedAtUtcMillis)
        repository.setSort("global", TaskSort.TITLE)
        val afterMembership = store.value.tasks.getValue(id).updatedAtUtcMillis
        repository.setSort("global", TaskSort.MANUAL)
        assertEquals(afterMembership, store.value.tasks.getValue(id).updatedAtUtcMillis)
    }
}
