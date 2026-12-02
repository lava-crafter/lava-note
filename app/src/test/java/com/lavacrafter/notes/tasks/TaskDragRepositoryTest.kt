// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.references.TargetResolvers
import java.time.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TaskDragRepositoryTest {
    private val store = MemoryTaskStore()
    private var millis = Instant.parse("2026-10-07T12:00:00Z").toEpochMilli()
    private var zone = ZoneId.of("UTC")
    private val clock = object : Clock() {
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant() = Instant.ofEpochMilli(millis)
    }
    private val time = TaskTime(clock) { zone }
    private var nextId = 0
    private val repository = TaskRepository(store, time, TargetResolvers(emptyList()), { "drag-${nextId++}" })
    private suspend fun add(title: String, tags: Set<String> = emptySet()) = repository.create(NewTask(title, tagIds = tags))
    private suspend fun rejected(drop: TaskDrop) {
        val before = store.value
        assertTrue(runCatching { repository.drop(drop) }.isFailure)
        assertEquals(before, store.value)
    }

    @Test fun staleBoardSortColumnsAndTimeConfigurationRejectAtomically() = runBlocking {
        val id = add("A")
        val valid = TaskDrop(id, "global", TaskScopes.tags("status"), TaskScopes.tag("status-0"), TaskScopes.tag("status-1"), expectedSort = TaskSort.MANUAL)
        repository.setSort("global", TaskSort.TITLE)
        rejected(valid)
        repository.setSort("global", TaskSort.MANUAL)
        val columns = store.value.columns.filter { it.boardId == "global" && it.groupId == "status" }.toSet()
        rejected(valid.copy(expectedColumns = columns - columns.first()))
        rejected(valid.copy(expectedZoneId = "America/New_York"))
        rejected(valid.copy(highlight = DateHighlight.Today, expectedHighlightDate = LocalDate.parse("2026-10-08")))
        repository.classifyBoard("global", TaskScopes.DATES)
        rejected(valid)
    }

    @Test fun sourceMustBeVisibleActiveAndInTheClaimedColumn() = runBlocking {
        val id = add("needle")
        val base = TaskDrop(id, "global", TaskScopes.tags("status"), TaskScopes.tag("status-0"), TaskScopes.tag("status-1"))
        rejected(base.copy(filter = TaskFilter(search = "absent")))
        rejected(base.copy(sourceColumn = TaskScopes.tag("status-1")))
        repository.delete(setOf(id))
        rejected(base)
    }

    @Test fun dragToCompletedThenReopenRestoresOriginalStatus() = runBlocking {
        val id = add("A", setOf("status-1"))
        repository.drop(TaskDrop(id, "global", TaskScopes.tags("status"), TaskScopes.tag("status-1"), TaskScopes.tag("status-3")))
        assertTrue(store.value.isCompleted(id))
        repository.reopen(id)
        assertEquals(setOf("status-1"), store.value.tagsFor(id).filter { it.groupId == "status" }.map { it.id }.toSet())
    }

    @Test fun filteredReorderPreservesHiddenRelativeOrderAndRejectsHiddenNeighbour() = runBlocking {
        val a = add("Visible A"); val hidden = add("Hidden"); val b = add("Visible B"); val hidden2 = add("Hidden 2")
        val filter = TaskFilter(search = "Visible")
        repository.drop(TaskDrop(b, "global", TaskScopes.tags("status"), TaskScopes.tag("status-0"), TaskScopes.tag("status-0"), a, filter = filter))
        assertEquals(listOf(b, a, hidden, hidden2), repository.project("global").first { it.key == TaskScopes.tag("status-0") }.tasks.map { it.task.id })
        rejected(TaskDrop(a, "global", TaskScopes.tags("status"), TaskScopes.tag("status-0"), TaskScopes.tag("status-0"), hidden,
            filter = filter))
    }

    @Test fun duplicateCategoryDropPreservesUnrelatedColumnsAndBoards() = runBlocking {
        repository.classifyBoard("global", TaskScopes.tags("category"))
        val a = add("A", setOf("category-0", "category-1", "category-2")); val b = add("B", setOf("category-1"))
        val other = repository.createBoard("Other", TaskScopes.tags("category"))
        repository.batch(setOf(a), listOf(TaskBatchOperation.AddToBoard(other)))
        val unrelated = store.value.orders.filter { it.columnKey == TaskScopes.tag("category-2") || it.boardId == other }.toSet()
        repository.drop(TaskDrop(a, "global", TaskScopes.tags("category"), TaskScopes.tag("category-0"), TaskScopes.tag("category-1"), b))
        assertEquals(setOf("category-1", "category-2"), store.value.tagsFor(a).filter { it.groupId == "category" }.map { it.id }.toSet())
        assertEquals(unrelated, store.value.orders.filter { it.columnKey == TaskScopes.tag("category-2") || it.boardId == other }.toSet())
    }

    @Test fun emptyHighlightedDateTargetPreservesClock() = runBlocking {
        zone = ZoneId.of("America/New_York")
        repository.classifyBoard("global", TaskScopes.DATES)
        val start = LocalDate.parse("2026-03-07"); val target = start.plusDays(1)
        val id = repository.create(NewTask("Timed", dueAtUtcMillis = time.input(start, LocalTime.of(9, 15))))
        val highlight = DateHighlight.Selected(target)
        assertTrue(repository.project("global", highlight = highlight).first().tasks.isEmpty())
        repository.drop(TaskDrop(id, "global", TaskScopes.DATES, TaskScopes.date(start), TaskScopes.date(target), highlight = highlight))
        assertEquals(time.input(target, LocalTime.of(9, 15)), store.value.tasks.getValue(id).dueAtUtcMillis)
    }
}
