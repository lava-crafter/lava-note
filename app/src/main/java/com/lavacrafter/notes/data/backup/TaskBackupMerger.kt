// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.backup

import com.lavacrafter.notes.references.ObjectIdentity
import com.lavacrafter.notes.references.ObjectKinds
import com.lavacrafter.notes.tasks.domain.*
import java.util.Locale
import java.util.UUID

/** Append-only identity remapping. Neither source IDs nor missing-target IDs can bind local objects. */
internal object TaskBackupMerger {
    fun merge(
        local: TaskSnapshot,
        source: TaskSnapshot,
        restoreInitialConfiguration: Boolean,
        // Target adapters supply this map; the task merger does not interpret kinds or numeric IDs.
        targetIdentities: Map<ObjectIdentity, ObjectIdentity>,
    ): TaskSnapshot {
        fun fresh() = UUID.randomUUID().toString()
        fun canonical(name: String) = name.trim().lowercase(Locale.ROOT)
        fun uniqueName(name: String, used: Collection<String>): String {
            val names = used.map(::canonical).toSet()
            if (canonical(name) !in names) return name
            var suffix = 1
            while (canonical("$name (imported $suffix)") in names) suffix++
            return "$name (imported $suffix)"
        }

        val base = if (restoreInitialConfiguration) TaskSnapshot(local.roles) else local
        val groups = base.groups.toMutableMap()
        val tags = base.tags.toMutableMap()
        val groupIds = mutableMapOf<String, String>()
        val tagIds = mutableMapOf<String, String>()
        val taskIds = source.tasks.keys.associateWith { fresh() }
        val boardIds = source.boards.keys.associateWith { fresh() }

        // What is new here goes after what is already here, in the order it has in the source.
        source.groups.values.forEach { group ->
            val existing = if (!restoreInitialConfiguration && group.id == source.roles.statusGroupId) {
                groups.getValue(local.roles.statusGroupId)
            } else groups.values.firstOrNull {
                it.id != local.roles.statusGroupId && canonical(it.name) == canonical(group.name) && it.selection == group.selection
            }
            val mapped = existing ?: group.copy(
                id = fresh(), name = uniqueName(group.name, groups.values.map { it.name }),
                position = positionAfter(groups.values.map { it.position }),
            ).also { groups[it.id] = it }
            groupIds[group.id] = mapped.id
        }

        source.tags.values.forEach { tag ->
            val groupId = groupIds.getValue(tag.groupId)
            val existing = if (!restoreInitialConfiguration && tag.id == source.roles.completedTagId) {
                tags.getValue(local.roles.completedTagId)
            } else tags.values.firstOrNull {
                it.groupId == groupId && canonical(it.name) == canonical(tag.name) &&
                    // A non-completed source label must never acquire local completion meaning.
                    (restoreInitialConfiguration || it.id != local.roles.completedTagId)
            }
            val mapped = existing ?: tag.copy(
                id = fresh(), groupId = groupId,
                name = uniqueName(tag.name, tags.values.filter { it.groupId == groupId }.map { it.name }),
                position = positionAfter(tags.values.map { it.position }),
            ).also { tags[it.id] = it }
            tagIds[tag.id] = mapped.id
        }

        fun scope(value: String): String = if (value == TaskScopes.DATES) value
            else TaskScopes.tags(groupIds.getValue(requireNotNull(TaskScopes.group(value))))
        fun column(value: String?): String? = value?.let {
            if (it.startsWith("tag:")) TaskScopes.tag(tagIds.getValue(it.removePrefix("tag:"))) else it
        }
        // Stale reopen histories retain a fresh, missing identity so reopening still falls back.
        val missingHistoryIds = mutableMapOf<String, String>()
        val tasks = source.tasks.values.associate { task ->
            val id = taskIds.getValue(task.id)
            id to task.copy(id = id, previousStatusTagId = task.previousStatusTagId?.let {
                tagIds[it] ?: missingHistoryIds.getOrPut(it, ::fresh)
            })
        }
        val boards = source.boards.values.associate { board ->
            val id = boardIds.getValue(board.id)
            id to board.copy(id = id, activeScope = scope(board.activeScope))
        }
        val memberships = source.memberships.map {
            BoardMembership(boardIds.getValue(it.boardId), taskIds.getValue(it.taskId))
        }.toSet()
        val roles = if (restoreInitialConfiguration) TaskRoles(
            groupIds.getValue(source.roles.statusGroupId), tagIds.getValue(source.roles.completedTagId),
            tagIds.getValue(source.roles.defaultTagId), boardIds.getValue(source.roles.globalBoardId),
        ) else local.roles
        val missingTargets = mutableMapOf<ObjectIdentity, ObjectIdentity>()
        val references = source.references.map { reference ->
            val mappedTarget = if (reference.invalidated) null else targetIdentities[reference.target]
            require(reference.invalidated || mappedTarget != null) { "Backup reference targets a missing object" }
            val target = mappedTarget
                ?: missingTargets.getOrPut(reference.target) { ObjectIdentity(reference.target.kind, "missing:${fresh()}") }
            reference.copy(id = fresh(), source = ObjectIdentity(ObjectKinds.TASK, taskIds.getValue(reference.source.id)), target = target)
        }.toSet()

        val result = base.copy(
            roles = roles, groups = groups, tags = tags, tasks = base.tasks + tasks, boards = base.boards + boards,
            configurations = base.configurations + source.configurations.map {
                BoardConfiguration(boardIds.getValue(it.boardId), scope(it.scope), column(it.defaultColumnKey))
            },
            columns = base.columns + source.columns.map {
                TagColumn(boardIds.getValue(it.boardId), groupIds.getValue(it.groupId), tagIds.getValue(it.tagId), it.displayName, it.position)
            },
            assignments = base.assignments + source.assignments.map { TaskTagAssignment(taskIds.getValue(it.taskId), tagIds.getValue(it.tagId)) },
            memberships = base.memberships + memberships + taskIds.values.map { BoardMembership(roles.globalBoardId, it) },
            orders = base.orders + source.orders.map {
                TaskOrder(boardIds.getValue(it.boardId), scope(it.scope), requireNotNull(column(it.columnKey)), taskIds.getValue(it.taskId), it.position)
            },
            references = base.references + references,
            reminders = base.reminders + source.reminders.values.map {
                TaskReminder(fresh(), taskIds.getValue(it.taskId), it.atUtcMillis, it.message)
            }.associateBy { it.id },
        )
        // Name reuse can merge formerly separate groups. Reject new single-selection conflicts,
        // never silently discard a source assignment or alter local metadata.
        TaskRepository.validate(result)
        return result
    }
}
