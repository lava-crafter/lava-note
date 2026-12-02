// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import com.lavacrafter.notes.tasks.domain.*
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskProjectionTest {
    private fun projection(zone: String = "UTC") = TaskProjection(TaskTime(
        Clock.fixed(Instant.parse("2024-03-10T07:30:00Z"), ZoneId.of("UTC")), { ZoneId.of(zone) }
    ))
    private fun task(id: String, due: Long? = null, created: Long = 0) = TaskRecord(id, id, created, created, dueAtUtcMillis = due)

    @Test fun globalIncludesUnassignedButOrdinaryBoardRequiresMembership() {
        val base = TaskDefaults.snapshot()
        val snapshot = base.copy(tasks = mapOf("a" to task("a")), boards = base.boards + ("local" to TaskBoard("local", "Local", TaskScopes.tags("status"))))
        assertEquals(listOf("a"), projection().filterTasks(snapshot, "global").map { it.id })
        assertTrue(projection().filterTasks(snapshot, "local").isEmpty())
    }

    @Test fun disabledConfiguredTagFallsBackAndDisabledAssociationIsReported() {
        val base = TaskDefaults.snapshot()
        val snapshot = base.copy(tasks = mapOf("a" to task("a"), "b" to task("b")),
            tags = base.tags + ("status-0" to base.tags.getValue("status-0").copy(enabled = false)),
            assignments = setOf(TaskTagAssignment("a", "status-0")))
        val columns = projection().board(snapshot, "global")
        assertEquals(listOf("a", "b"), columns.last().tasks.map { it.task.id })
        assertEquals(setOf("status-0"), columns.last().tasks.first().disabledTagIds)
    }

    @Test fun datesUseLocalZoneAndAlwaysProjectSelectedAndUndatedColumns() {
        val base = TaskDefaults.snapshot()
        val due = Instant.parse("2024-03-10T08:30:00Z").toEpochMilli()
        val snapshot = base.copy(tasks = mapOf("a" to task("a", due), "b" to task("b")))
        val date = LocalDate.parse("2024-03-10")
        val columns = projection("America/Los_Angeles").board(snapshot.copy(boards = base.boards + ("global" to base.boards.getValue("global").copy(activeScope = TaskScopes.DATES))), "global", highlight = DateHighlight.Selected(date))
        assertEquals(TaskScopes.date(date), columns.first().key)
        assertTrue(columns.first().highlighted)
        assertEquals(listOf("a"), columns.first().tasks.map { it.task.id })
        assertEquals(TaskScopes.UNDATED, columns.last().key)
        assertTrue(columns.last().tasks.any { it.task.id == "b" })
    }

    @Test fun multipleSelectionProjectsOneCardPerMatchingColumnAndFiltersAreAndCombined() {
        val base = TaskDefaults.snapshot()
        val snapshot = base.copy(tasks = mapOf("a" to task("a").copy(description = "needle"), "b" to task("b")),
            assignments = setOf(TaskTagAssignment("a", "category-0"), TaskTagAssignment("a", "category-1"), TaskTagAssignment("b", "category-0")))
        val filtered = projection().grouped(snapshot, "category", filter = TaskFilter(search = "needle", requiredTagIds = setOf("category-0", "category-1")))
        assertEquals(listOf("a"), filtered.first { it.key == TaskScopes.tag("category-0") }.tasks.map { it.task.id })
        assertEquals(listOf("a"), filtered.first { it.key == TaskScopes.tag("category-1") }.tasks.map { it.task.id })
        assertTrue(filtered.last().tasks.isEmpty())
        assertEquals(1, projection().filterTasks(snapshot, "global", TaskFilter(requiredTagIds = setOf("category-0", "category-1"))).size)
        assertEquals(base.boards, snapshot.boards)
    }

    @Test fun dateHighlightIncludesCompletedFutureOverdueAndUndatedAndEmptySelectedDay() {
        val base = TaskDefaults.snapshot()
        val now = Instant.parse("2024-03-10T07:30:00Z").toEpochMilli()
        val snapshot = base.copy(tasks = mapOf("done" to task("done", now), "past" to task("past", now - 86400000),
            "future" to task("future", now + 86400000), "none" to task("none")), assignments = setOf(TaskTagAssignment("done", "status-3")),
            boards = base.boards + ("global" to base.boards.getValue("global").copy(activeScope = TaskScopes.DATES)))
        val selected = DateHighlight.Selected(LocalDate.parse("2024-03-20"))
        val columns = projection().board(snapshot, "global", highlight = selected)
        assertEquals(TaskScopes.date(selected.date), columns.first().key)
        assertTrue(columns.first().tasks.isEmpty())
        assertEquals(setOf("done", "past", "future", "none"), columns.flatMap { it.tasks }.map { it.task.id }.toSet())
        assertFalse(projection().filterTasks(snapshot, "global", TaskFilter(completed = false)).any { it.id == "done" })
    }

    @Test fun allSortModesUseDeterministicOrderAndDoNotWriteManualPositions() {
        val base = TaskDefaults.snapshot()
        val a = task("a", 30, 10).copy(title = "Zulu", updatedAtUtcMillis = 200)
        val b = task("b", 20, 20).copy(title = "Alpha", updatedAtUtcMillis = 100)
        val c = task("c", null, 30).copy(title = "beta", updatedAtUtcMillis = 300)
        val snapshot = base.copy(tasks = listOf(a, b, c).associateBy { it.id },
            orders = setOf(TaskOrder("global", TaskScopes.tags("status"), TaskScopes.FALLBACK, "b", 0),
                TaskOrder("global", TaskScopes.tags("status"), TaskScopes.FALLBACK, "a", 1)))
        fun sorted(sort: TaskSort) = projection().board(snapshot.copy(boards = base.boards + ("global" to base.boards.getValue("global").copy(sort = sort))), "global").last().tasks.map { it.task.id }
        assertEquals(listOf("b", "a", "c"), sorted(TaskSort.MANUAL))
        assertEquals(listOf("b", "a", "c"), sorted(TaskSort.DUE))
        assertEquals(listOf("c", "b", "a"), sorted(TaskSort.CREATED))
        assertEquals(listOf("c", "a", "b"), sorted(TaskSort.MODIFIED))
        assertEquals(listOf("b", "c", "a"), sorted(TaskSort.TITLE))
        assertEquals(2, snapshot.orders.size)
    }

    @Test fun titleSortOrdersNumbersByValue() {
        val base = TaskDefaults.snapshot()
        val tasks = listOf("Step 10", "step 2", "Step 1", "Step 11").mapIndexed { index, title ->
            task("t$index").copy(title = title)
        }
        val snapshot = base.copy(tasks = tasks.associateBy { it.id },
            boards = base.boards + ("global" to base.boards.getValue("global").copy(sort = TaskSort.TITLE)))
        val titles = projection().board(snapshot, "global").flatMap { column -> column.tasks.map { it.task.title } }
        assertEquals(listOf("Step 1", "step 2", "Step 10", "Step 11"), titles)
    }

    @Test fun singleSelectAndFallbackHighlightAreBothStableAndTransient() {
        val base = TaskDefaults.snapshot()
        val due = Instant.parse("2024-03-10T07:30:00Z").toEpochMilli()
        val snapshot = base.copy(tasks = listOf(task("a"), task("b", due), task("c"), task("d", due)).associateBy { it.id },
            assignments = setOf(TaskTagAssignment("a", "status-0"), TaskTagAssignment("b", "status-0")))
        val columns = projection().board(snapshot, "global", highlight = DateHighlight.Today)
        assertEquals(listOf("b", "a"), columns.first().tasks.map { it.task.id })
        assertEquals(listOf("d", "c"), columns.last().tasks.map { it.task.id })
        assertEquals(listOf("a", "b"), projection().board(snapshot, "global").first().tasks.map { it.task.id })
        assertTrue(snapshot.orders.isEmpty())
    }
}
