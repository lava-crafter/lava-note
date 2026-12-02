// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.domain

import java.time.LocalDate
import com.lavacrafter.notes.library.NaturalNameOrder

/** Pure, snapshot-based projection of stored tasks into board columns. */
class TaskProjection(private val time: TaskTime) {
    /** Same classification and filter rules for the independent tag-group list. No saved board config is changed. */
    fun grouped(snapshot: TaskSnapshot, groupId: String, boardId: String = snapshot.roles.globalBoardId,
        filter: TaskFilter = TaskFilter(), highlight: DateHighlight = DateHighlight.None): List<ProjectedColumn> {
        require(groupId in snapshot.groups)
        val original = requireNotNull(snapshot.boards[boardId])
        val scope = TaskScopes.tags(groupId)
        val temporary = snapshot.copy(
            boards = snapshot.boards + (boardId to original.copy(activeScope = scope)),
            configurations = snapshot.configurations.filterNot { it.boardId == boardId && it.scope == scope }.toSet() + BoardConfiguration(boardId, scope),
            columns = snapshot.columns.filterNot { it.boardId == boardId && it.groupId == groupId }.toSet() +
                snapshot.tags.values.filter { it.groupId == groupId }.mapIndexed { index, tag -> TagColumn(boardId, groupId, tag.id, null, index.toLong()) },
        )
        return board(temporary, boardId, filter, highlight)
    }

    fun filterTasks(snapshot: TaskSnapshot, boardId: String, filter: TaskFilter = TaskFilter()): List<TaskRecord> {
        if (boardId !in snapshot.boards) return emptyList()
        val ids = snapshot.tasks.values.asSequence()
            .filter { it.deletedAtUtcMillis == null }
            .filter { boardId == snapshot.roles.globalBoardId || BoardMembership(boardId, it.id) in snapshot.memberships }
            .filter { task -> filter.completed == null || snapshot.isCompleted(task.id) == filter.completed }
            .filter { task -> filter.requiredTagIds.all { tagId -> TaskTagAssignment(task.id, tagId) in snapshot.assignments } }
            .filter { task -> filter.search.isBlank() || task.title.contains(filter.search.trim(), ignoreCase = true) || task.description.contains(filter.search.trim(), ignoreCase = true) }
            .map { it.id }.toSet()
        return snapshot.tasks.values.filter { it.id in ids }
    }

    fun board(snapshot: TaskSnapshot, boardId: String, filter: TaskFilter = TaskFilter(), highlight: DateHighlight = DateHighlight.None): List<ProjectedColumn> {
        val board = snapshot.boards[boardId] ?: return emptyList()
        val tasks = filterTasks(snapshot, boardId, filter)
        val config = snapshot.configurations.firstOrNull { it.boardId == boardId && it.scope == board.activeScope }
        val scope = config?.scope ?: board.activeScope
        val highlightedDate = when (highlight) {
            DateHighlight.None -> null
            DateHighlight.Today -> time.today()
            is DateHighlight.Selected -> highlight.date
        }
        if (scope == TaskScopes.DATES) {
            val dates = (tasks.mapNotNull { it.dueAtUtcMillis?.let(time::dateOf) } + listOfNotNull(highlightedDate)).distinct().sorted()
            val columns = dates.map { date ->
                val inDate = tasks.filter { it.dueAtUtcMillis?.let(time::dateOf) == date }
                ProjectedColumn(TaskScopes.date(date), date.toString(), order(snapshot, boardId, scope, TaskScopes.date(date), inDate, board.sort).map { projected(snapshot, it, date == highlightedDate) }, date == highlightedDate)
            }.toMutableList()
            val undated = tasks.filter { it.dueAtUtcMillis == null }
            columns += ProjectedColumn(TaskScopes.UNDATED, "Undated", order(snapshot, boardId, scope, TaskScopes.UNDATED, undated, board.sort).map { projected(snapshot, it, false) })
            if (highlightedDate != null) columns.sortWith(compareByDescending<ProjectedColumn> { it.highlighted }.thenBy { if (it.key == TaskScopes.UNDATED) 1 else 0 }.thenBy { it.key })
            return columns
        }
        val groupId = TaskScopes.group(scope) ?: return listOf(ProjectedColumn(TaskScopes.FALLBACK, "Tasks", order(snapshot, boardId, scope, TaskScopes.FALLBACK, tasks, board.sort).map { projected(snapshot, it, false) }))
        if (groupId !in snapshot.groups) return listOf(ProjectedColumn(TaskScopes.FALLBACK, "Other", order(snapshot, boardId, scope, TaskScopes.FALLBACK, tasks, board.sort).map { projected(snapshot, it, false) }))
        val configured = snapshot.columns.filter { it.boardId == boardId && it.groupId == groupId }
            .sortedWith(compareBy<TagColumn> { it.position }.thenBy { it.tagId })
        val visible = configured.filter { snapshot.tags[it.tagId]?.enabled == true }
        val taggedIds = visible.map { it.tagId }.toSet()
        val result = visible.map { column ->
            val tag = snapshot.tags[column.tagId]!!
            val matched = tasks.filter { TaskTagAssignment(it.id, tag.id) in snapshot.assignments }
            val projected = order(snapshot, boardId, scope, TaskScopes.tag(tag.id), matched, board.sort).map { task ->
                val isHighlighted = highlightedDate != null && task.dueAtUtcMillis?.let(time::dateOf) == highlightedDate
                projected(snapshot, task, isHighlighted)
            }.sortedByDescending { it.highlighted }
            ProjectedColumn(TaskScopes.tag(tag.id), column.displayName ?: tag.name, projected)
        }.toMutableList()
        val fallback = tasks.filter { task -> snapshot.assignments.none { it.taskId == task.id && it.tagId in taggedIds } }
        result += ProjectedColumn(TaskScopes.FALLBACK, "Other", order(snapshot, boardId, scope, TaskScopes.FALLBACK, fallback, board.sort)
            .map { projected(snapshot, it, highlightedDate != null && it.dueAtUtcMillis?.let(time::dateOf) == highlightedDate) }.sortedByDescending { it.highlighted })
        return result
    }

    private fun projected(snapshot: TaskSnapshot, task: TaskRecord, highlighted: Boolean) = ProjectedTask(
        task, highlighted,
        snapshot.assignments.asSequence().filter { it.taskId == task.id }.mapNotNull { snapshot.tags[it.tagId] }
            .filterNot { it.enabled }.map { it.id }.toSet(),
    )

    private fun order(snapshot: TaskSnapshot, boardId: String, scope: String, key: String, tasks: List<TaskRecord>, sort: TaskSort): List<TaskRecord> {
        val manual = snapshot.orders.filter { it.boardId == boardId && it.scope == scope && it.columnKey == key }
            .groupBy { it.taskId }.mapValues { (_, rows) -> rows.minOf { it.position } }
        val fallback = compareBy<TaskRecord> { it.createdAtUtcMillis }.thenBy { it.id }
        return when (sort) {
            TaskSort.MANUAL -> tasks.sortedWith(compareBy<TaskRecord> { manual[it.id] ?: Long.MAX_VALUE }.then(fallback))
            TaskSort.DUE -> tasks.sortedWith(compareBy<TaskRecord> { it.dueAtUtcMillis == null }.thenBy { it.dueAtUtcMillis }.thenBy { it.id })
            TaskSort.CREATED -> tasks.sortedWith(compareByDescending<TaskRecord> { it.createdAtUtcMillis }.thenBy { it.id })
            TaskSort.MODIFIED -> tasks.sortedWith(compareByDescending<TaskRecord> { it.updatedAtUtcMillis }.thenBy { it.id })
            TaskSort.TITLE -> tasks.sortedWith(compareBy(NaturalNameOrder, TaskRecord::title).thenBy { it.id })
        }
    }
}
