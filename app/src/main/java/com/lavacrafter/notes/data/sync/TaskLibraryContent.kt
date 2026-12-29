// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.sync

import com.lavacrafter.notes.references.ObjectIdentity
import com.lavacrafter.notes.references.ObjectKinds
import com.lavacrafter.notes.references.ObjectReference
import com.lavacrafter.notes.sync.task.BoardSort
import com.lavacrafter.notes.sync.task.SyncBoard
import com.lavacrafter.notes.sync.task.SyncBoardLayout
import com.lavacrafter.notes.sync.task.SyncColumn
import com.lavacrafter.notes.sync.task.SyncColumnOrder
import com.lavacrafter.notes.sync.task.SyncLink
import com.lavacrafter.notes.sync.task.SyncReminder
import com.lavacrafter.notes.sync.task.SyncRoles
import com.lavacrafter.notes.sync.task.SyncTag
import com.lavacrafter.notes.sync.task.SyncTagGroup
import com.lavacrafter.notes.sync.task.SyncTask
import com.lavacrafter.notes.sync.task.TaskLibraryObject
import com.lavacrafter.notes.tasks.domain.BoardConfiguration
import com.lavacrafter.notes.tasks.domain.BoardMembership
import com.lavacrafter.notes.tasks.domain.TagColumn
import com.lavacrafter.notes.tasks.domain.TagGroup
import com.lavacrafter.notes.tasks.domain.TagSelection
import com.lavacrafter.notes.tasks.domain.TaskBoard
import com.lavacrafter.notes.tasks.domain.TaskOrder
import com.lavacrafter.notes.tasks.domain.TaskRecord
import com.lavacrafter.notes.tasks.domain.TaskReminder
import com.lavacrafter.notes.tasks.domain.TaskRoles
import com.lavacrafter.notes.tasks.domain.TaskScopes
import com.lavacrafter.notes.tasks.domain.TaskSnapshot
import com.lavacrafter.notes.tasks.domain.TaskSort
import com.lavacrafter.notes.tasks.domain.TaskTag
import com.lavacrafter.notes.tasks.domain.TaskTagAssignment
import com.lavacrafter.notes.tasks.domain.TextFormat

// The task library between the app's tables and the object that syncs; docs/sync-tasks.md says what is left out.

internal fun TaskSnapshot.toSyncObject(): TaskLibraryObject {
    val tagIds = assignments.groupBy({ it.taskId }, { it.tagId })
    val boardIds = memberships.filter { it.boardId != roles.globalBoardId }.groupBy({ it.taskId }, { it.boardId })
    val links = references.filter { it.source.kind == ObjectKinds.TASK }.groupBy { it.source.id }
    val remindersOf = reminders.values.groupBy { it.taskId }
    val tagsOf = tags.values.sortedWith(compareBy({ it.position }, { it.id })).groupBy { it.groupId }
    // Equal positions show in this order (TaskProjection), and a move leaves some behind.
    val byPosition = compareBy<TaskOrder> { it.position }.thenBy { tasks.getValue(it.taskId).createdAtUtcMillis }.thenBy { it.taskId }
    return TaskLibraryObject(
        roles = SyncRoles(roles.statusGroupId, roles.completedTagId, roles.defaultTagId, roles.globalBoardId),
        groups = groups.values.sortedWith(compareBy({ it.position }, { it.id })).map { group ->
            SyncTagGroup(group.id, group.name, group.selection == TagSelection.MULTIPLE, tagsOf[group.id].orEmpty().map { SyncTag(it.id, it.name, !it.enabled, it.color) })
        },
        tasks = tasks.values.map { task ->
            SyncTask(
                id = task.id,
                title = task.title,
                createdAt = task.createdAtUtcMillis,
                updatedAt = task.updatedAtUtcMillis,
                description = task.description,
                materials = task.materials,
                materialsMarkdown = task.materialsFormat == TextFormat.MARKDOWN,
                materialsEnabled = task.materialsEnabled,
                dueAt = task.dueAtUtcMillis,
                dueDateOnly = task.dueDateOnly,
                dueReminderLeadMinutes = task.dueReminderLeadMinutes,
                deletedAt = task.deletedAtUtcMillis,
                completionHistory = task.hasCompletionHistory,
                previousStatusTagId = task.previousStatusTagId,
                tagIds = tagIds[task.id].orEmpty(),
                links = links[task.id].orEmpty().map { SyncLink(it.id, it.role, it.target.kind, it.target.id) },
                reminders = remindersOf[task.id].orEmpty().map { SyncReminder(it.id, it.atUtcMillis, it.message) },
                boardIds = boardIds[task.id].orEmpty(),
            )
        },
        boards = boards.values.map { board ->
            val configured = configurations.filter { it.boardId == board.id }.associateBy { it.scope }
            val columnsOf = columns.filter { it.boardId == board.id }.groupBy { TaskScopes.tags(it.groupId) }
            val ordersOf = orders.filter { it.boardId == board.id }.groupBy { it.scope }
            val scopes = (configured.keys + columnsOf.keys + ordersOf.keys).filter { it == TaskScopes.DATES || TaskScopes.group(it) in groups }
            SyncBoard(
                id = board.id,
                name = board.name,
                activeScope = board.activeScope,
                sort = when (board.sort) {
                    TaskSort.MANUAL -> BoardSort.MANUAL
                    TaskSort.DUE -> BoardSort.DUE
                    TaskSort.CREATED -> BoardSort.CREATED
                    TaskSort.MODIFIED -> BoardSort.MODIFIED
                    TaskSort.TITLE -> BoardSort.TITLE
                },
                layouts = scopes.map { scope ->
                    SyncBoardLayout(
                        scope = scope,
                        defaultColumnKey = configured[scope]?.defaultColumnKey,
                        columns = columnsOf[scope].orEmpty().sortedWith(compareBy<TagColumn> { it.position }.thenBy { it.tagId })
                            .map { SyncColumn(it.tagId, it.displayName) },
                        orders = ordersOf[scope].orEmpty().groupBy { it.columnKey }
                            .map { (key, rows) -> SyncColumnOrder(key, rows.sortedWith(byPosition).map { it.taskId }) },
                    )
                },
            )
        },
    )
}

/** These name an object by the local ID it had on some device. Such a link is always broken, and here the ID may be another object's. */
private val LEGACY_KINDS = setOf(ObjectKinds.LEGACY_NOTE, ObjectKinds.LEGACY_FOLDER)

/** [current] is what this device has now: whether a link's target was deleted here is not in the object. */
internal fun TaskLibraryObject.toSnapshot(current: TaskSnapshot): TaskSnapshot {
    val invalidated = current.references.filter { it.invalidated }.associate { it.id to it.target }
    return TaskSnapshot(
        roles = TaskRoles(roles.statusGroupId, roles.completedTagId, roles.defaultTagId, roles.globalBoardId),
        tasks = tasks.associate { task ->
            task.id to TaskRecord(
                id = task.id,
                title = task.title,
                createdAtUtcMillis = task.createdAt,
                updatedAtUtcMillis = task.updatedAt,
                description = task.description,
                materials = task.materials,
                materialsFormat = if (task.materialsMarkdown) TextFormat.MARKDOWN else TextFormat.PLAIN,
                dueAtUtcMillis = task.dueAt,
                dueDateOnly = task.dueDateOnly,
                deletedAtUtcMillis = task.deletedAt,
                hasCompletionHistory = task.completionHistory,
                previousStatusTagId = task.previousStatusTagId,
                materialsEnabled = task.materialsEnabled,
                dueReminderLeadMinutes = task.dueReminderLeadMinutes,
            )
        },
        groups = groups.mapIndexed { index, group ->
            TagGroup(group.id, group.name, if (group.multiple) TagSelection.MULTIPLE else TagSelection.SINGLE, index.toLong())
        }.associateBy { it.id },
        tags = groups.flatMap { group -> group.tags.map { group.id to it } }.mapIndexed { index, (group, tag) ->
            TaskTag(tag.id, group, tag.name, !tag.disabled, tag.color, index.toLong())
        }.associateBy { it.id },
        boards = boards.associate { board ->
            board.id to TaskBoard(board.id, board.name, board.activeScope, when (board.sort) {
                BoardSort.MANUAL -> TaskSort.MANUAL
                BoardSort.DUE -> TaskSort.DUE
                BoardSort.CREATED -> TaskSort.CREATED
                BoardSort.MODIFIED -> TaskSort.MODIFIED
                BoardSort.TITLE -> TaskSort.TITLE
            })
        },
        configurations = layouts { board, layout -> listOf(BoardConfiguration(board, layout.scope, layout.defaultColumnKey)) },
        columns = layouts { board, layout ->
            val group = TaskScopes.group(layout.scope)
            layout.columns.mapIndexed { index, column ->
                TagColumn(board, requireNotNull(group) { "columns in ${layout.scope}" }, column.tagId, column.displayName, index.toLong())
            }
        },
        assignments = tasks.flatMapTo(LinkedHashSet()) { task -> task.tagIds.map { TaskTagAssignment(task.id, it) } },
        memberships = tasks.flatMapTo(LinkedHashSet()) { task -> (task.boardIds + roles.globalBoardId).map { BoardMembership(it, task.id) } },
        orders = layouts { board, layout ->
            layout.orders.flatMap { order -> order.taskIds.mapIndexed { index, task -> TaskOrder(board, layout.scope, order.columnKey, task, index.toLong()) } }
        },
        references = tasks.flatMapTo(LinkedHashSet()) { task ->
            task.links.map { link ->
                val target = ObjectIdentity(link.targetKind, link.targetId)
                ObjectReference(link.id, ObjectIdentity(ObjectKinds.TASK, task.id), target, link.role, invalidated[link.id] == target || link.targetKind in LEGACY_KINDS)
            }
        },
        reminders = tasks.flatMap { task -> task.reminders.map { TaskReminder(it.id, task.id, it.at, it.message) } }.associateBy { it.id },
    )
}

private fun <T> TaskLibraryObject.layouts(rows: (String, SyncBoardLayout) -> List<T>): Set<T> =
    boards.flatMapTo(LinkedHashSet()) { board -> board.layouts.flatMap { rows(board.id, it) } }
