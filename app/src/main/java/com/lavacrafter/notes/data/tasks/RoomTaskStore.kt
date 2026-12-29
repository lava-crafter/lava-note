// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.tasks

import androidx.room.withTransaction
import com.lavacrafter.notes.references.ObjectIdentity
import com.lavacrafter.notes.references.ObjectReference
import com.lavacrafter.notes.tasks.domain.*
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged

/** Room-backed transactional store. The caller's block and all resulting writes commit atomically. */
class RoomTaskStore(private val database: com.lavacrafter.notes.data.AppDatabase) : TaskStore {
    private val dao = database.taskDao()
    override suspend fun snapshot(): TaskSnapshot = database.withTransaction { readSnapshot() }
    override fun observe() = database.invalidationTracker.createFlow(
        "tasks", "task_tag_groups", "task_tags", "task_boards", "task_roles", "task_board_configurations",
        "task_tag_columns", "task_tag_assignments", "task_board_memberships", "task_orders", "task_references", "task_reminders",
        emitInitialState = true,
    ).map { snapshot() }.distinctUntilChanged()

    override suspend fun <T> transaction(block: suspend (TaskSnapshot) -> Pair<TaskSnapshot, T>): T =
        database.withTransaction {
            val before = readSnapshot()
            val (after, result) = block(before)
            persist(before, after)
            result
        }

    private suspend fun readSnapshot(): TaskSnapshot {
        val role = requireNotNull(dao.roles()) { "Task bootstrap is missing; refusing to silently recreate user configuration" }
        val tasks = dao.tasks().associate { it.id to TaskRecord(it.id, it.title, it.createdAtUtcMillis, it.updatedAtUtcMillis,
            it.description, TextFormat.MARKDOWN, it.materials, TextFormat.valueOf(it.materialsFormat),
            it.dueAtUtcMillis, it.dueDateOnly, it.deletedAtUtcMillis, it.hasCompletionHistory, it.previousStatusTagId, it.materialsEnabled,
            it.dueReminderLeadMinutes) }
        return TaskSnapshot(
            roles = TaskRoles(role.statusGroupId, role.completedTagId, role.defaultTagId, role.globalBoardId), tasks = tasks,
            groups = dao.groups().associate { it.id to TagGroup(it.id, it.name, TagSelection.valueOf(it.selection), it.position) },
            tags = dao.tags().associate { it.id to TaskTag(it.id, it.groupId, it.name, it.enabled, it.color, it.position) },
            boards = dao.boards().associate { it.id to TaskBoard(it.id, it.name, it.activeScope, TaskSort.valueOf(it.sort)) },
            configurations = dao.configurations().map { BoardConfiguration(it.boardId, it.scope, it.defaultColumnKey) }.toSet(),
            columns = dao.columns().map { TagColumn(it.boardId, it.groupId, it.tagId, it.displayName, it.position) }.toSet(),
            assignments = dao.assignments().map { TaskTagAssignment(it.taskId, it.tagId) }.toSet(),
            memberships = dao.memberships().map { BoardMembership(it.boardId, it.taskId) }.toSet(),
            orders = dao.orders().map { TaskOrder(it.boardId, it.scope, it.columnKey, it.taskId, it.position) }.toSet(),
            references = dao.references().map { ObjectReference(it.id, ObjectIdentity(it.sourceKind, it.sourceId),
                ObjectIdentity(it.targetKind, it.targetId), it.role, it.invalidated) }.toSet(),
            reminders = dao.reminders().associate { it.id to TaskReminder(it.id, it.taskId, it.atUtcMillis, it.message) },
        )
    }

    private suspend fun persist(old: TaskSnapshot, value: TaskSnapshot) {
        val role = value.roles
        dao.putRoles(TaskRoleEntity(statusGroupId = role.statusGroupId, completedTagId = role.completedTagId,
            defaultTagId = role.defaultTagId, globalBoardId = role.globalBoardId))
        sync(old.tasks.values, value.tasks.values, { it.id }, dao::putTasks, dao::updateTasks, { dao.deleteTask(it.id) }) { r -> TaskEntity(r.id, r.title,
            r.createdAtUtcMillis, r.updatedAtUtcMillis, r.description, TextFormat.MARKDOWN.name, r.materials,
            r.materialsFormat.name, r.dueAtUtcMillis, r.dueDateOnly, r.deletedAtUtcMillis, r.hasCompletionHistory, r.previousStatusTagId, r.materialsEnabled,
            r.dueReminderLeadMinutes) }
        sync(old.groups.values, value.groups.values, { it.id }, dao::putGroups, dao::updateGroups, { dao.deleteGroup(it.id) }, { normalize(it.name) }) { g ->
            TaskTagGroupEntity(g.id, g.name, normalize(g.name), g.selection.name, g.position) }
        sync(old.tags.values, value.tags.values, { it.id }, dao::putTags, dao::updateTags, { dao.deleteTag(it.id) }, { it.groupId to normalize(it.name) }) { t ->
            TaskTagEntity(t.id, t.groupId, t.name, normalize(t.name), t.enabled, t.color, t.position) }
        sync(old.boards.values, value.boards.values, { it.id }, dao::putBoards, dao::updateBoards, { dao.deleteBoard(it.id) }) { b ->
            TaskBoardEntity(b.id, b.name, b.activeScope, b.sort.name) }
        sync(old.configurations, value.configurations, { it.boardId to it.scope }, dao::putConfigurations, dao::updateConfigurations,
            { dao.deleteConfiguration(it.boardId, it.scope) }) { TaskBoardConfigurationEntity(it.boardId, it.scope, it.defaultColumnKey) }
        sync(old.columns, value.columns, { Triple(it.boardId, it.groupId, it.tagId) }, dao::putColumns, dao::updateColumns,
            { dao.deleteColumn(it.boardId, it.groupId, it.tagId) }) { TaskTagColumnEntity(it.boardId, it.groupId, it.tagId, it.displayName, it.position) }
        sync(old.assignments, value.assignments, { it.taskId to it.tagId }, dao::putAssignments, dao::updateAssignments,
            { dao.deleteAssignment(it.taskId, it.tagId) }) { TaskTagAssignmentEntity(it.taskId, it.tagId) }
        sync(old.memberships, value.memberships, { it.boardId to it.taskId }, dao::putMemberships, dao::updateMemberships,
            { dao.deleteMembership(it.boardId, it.taskId) }) { TaskBoardMembershipEntity(it.boardId, it.taskId) }
        sync(old.orders, value.orders, { listOf(it.boardId, it.scope, it.columnKey, it.taskId) }, dao::putOrders, dao::updateOrders,
            { dao.deleteOrder(it.boardId, it.scope, it.columnKey, it.taskId) }) { TaskOrderEntity(it.boardId, it.scope, it.columnKey, it.taskId, it.position) }
        sync(old.references, value.references, { it.id }, dao::putReferences, dao::updateReferences, { dao.deleteReference(it.id) }) { r ->
            TaskReferenceEntity(r.id, r.source.kind, r.source.id, r.target.kind, r.target.id, r.role, r.invalidated) }
        sync(old.reminders.values, value.reminders.values, { it.id }, dao::putReminders, dao::updateReminders, { dao.deleteReminder(it.id) }) { r ->
            TaskReminderEntity(r.id, r.taskId, r.atUtcMillis, r.message) }
    }

    /** [unique] is what the table's unique index covers besides the key, if it has one. */
    private suspend fun <D, E, K> sync(old: Collection<D>, fresh: Collection<D>, key: (D) -> K,
        put: suspend (List<E>) -> Unit, update: suspend (List<E>) -> Unit, delete: suspend (D) -> Unit,
        unique: ((D) -> Any)? = null, encode: (D) -> E) {
        val oldByKey = old.associateBy(key)
        val freshByKey = fresh.associateBy(key)
        oldByKey.filterKeys { it !in freshByKey }.values.forEach { delete(it) }
        val added = freshByKey.filterKeys { it !in oldByKey }.values
        val changed = freshByKey.filter { (k, v) -> k in oldByKey && oldByKey[k] != v }.values
        // Rows are updated one by one: a row taking the name another one is giving up would collide with it.
        val holders = if (unique == null) emptyMap() else old.associate { unique(it) to key(it) }
        val (displacing, updated) = changed.partition { row -> unique != null && holders[unique(row)].let { it != null && it != key(row) } }
        displacing.forEach { delete(it) }
        if (updated.isNotEmpty()) update(updated.map(encode))
        val inserted = displacing + added
        if (inserted.isNotEmpty()) put(inserted.map(encode))
    }

    private fun normalize(name: String) = name.trim().lowercase(java.util.Locale.ROOT)
}
