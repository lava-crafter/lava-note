// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.lavacrafter.notes.data.backup

import com.lavacrafter.notes.references.ObjectIdentity
import com.lavacrafter.notes.references.ObjectKinds
import com.lavacrafter.notes.references.ObjectReference
import com.lavacrafter.notes.tasks.domain.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import java.time.LocalDate

@Serializable
data class ArchivedObjectIdentity(
    @ProtoNumber(1) val kind: String,
    @ProtoNumber(2) val id: String,
)

@Serializable
data class ArchivedObjectReference(
    @ProtoNumber(1) val id: String,
    @ProtoNumber(2) val source: ArchivedObjectIdentity,
    @ProtoNumber(3) val target: ArchivedObjectIdentity,
    @ProtoNumber(4) val role: String,
    @ProtoNumber(5) val invalidated: Boolean = false,
)

@Serializable
data class ArchivedTask(
    @ProtoNumber(1) val id: String,
    @ProtoNumber(2) val title: String,
    @ProtoNumber(3) val createdAtUtcMillis: Long,
    @ProtoNumber(4) val updatedAtUtcMillis: Long,
    @ProtoNumber(5) val description: String = "",
    @ProtoNumber(6) val descriptionFormat: String = "PLAIN",
    @ProtoNumber(7) val materials: String = "",
    @ProtoNumber(8) val materialsFormat: String = "PLAIN",
    @ProtoNumber(9) val dueAtUtcMillis: Long? = null,
    @ProtoNumber(10) val dueDateOnly: Boolean = false,
    @ProtoNumber(11) val deletedAtUtcMillis: Long? = null,
    @ProtoNumber(12) val hasCompletionHistory: Boolean = false,
    @ProtoNumber(13) val previousStatusTagId: String? = null,
    @ProtoNumber(14) val materialsEnabled: Boolean? = null,
    @ProtoNumber(15) val dueReminderLeadMinutes: Int? = null,
)

@Serializable
data class ArchivedGroup(
    @ProtoNumber(1) val id: String,
    @ProtoNumber(2) val name: String,
    @ProtoNumber(3) val selection: String,
)

@Serializable
data class ArchivedTag(
    @ProtoNumber(1) val id: String,
    @ProtoNumber(2) val groupId: String,
    @ProtoNumber(3) val name: String,
    @ProtoNumber(4) val enabled: Boolean = true,
    @ProtoNumber(5) val color: String? = null,
)

@Serializable
data class ArchivedBoard(
    @ProtoNumber(1) val id: String,
    @ProtoNumber(2) val name: String,
    @ProtoNumber(3) val activeScope: String,
    @ProtoNumber(4) val sort: String = "MANUAL",
)

@Serializable
data class ArchivedConfiguration(
    @ProtoNumber(1) val boardId: String,
    @ProtoNumber(2) val scope: String,
    @ProtoNumber(3) val defaultColumnKey: String? = null,
)

@Serializable
data class ArchivedColumn(
    @ProtoNumber(1) val boardId: String,
    @ProtoNumber(2) val groupId: String,
    @ProtoNumber(3) val tagId: String,
    @ProtoNumber(4) val displayName: String? = null,
    @ProtoNumber(5) val position: Long,
)

@Serializable
data class ArchivedAssignment(
    @ProtoNumber(1) val taskId: String,
    @ProtoNumber(2) val tagId: String,
)

@Serializable
data class ArchivedMembership(
    @ProtoNumber(1) val boardId: String,
    @ProtoNumber(2) val taskId: String,
)

@Serializable
data class ArchivedOrder(
    @ProtoNumber(1) val boardId: String,
    @ProtoNumber(2) val scope: String,
    @ProtoNumber(3) val columnKey: String,
    @ProtoNumber(4) val taskId: String,
    @ProtoNumber(5) val position: Long,
)

@Serializable
data class ArchivedReminder(
    @ProtoNumber(1) val id: String,
    @ProtoNumber(2) val taskId: String,
    @ProtoNumber(3) val atUtcMillis: Long,
    @ProtoNumber(4) val message: String = "",
)

@Serializable
data class ArchivedTaskLibrary(
    @ProtoNumber(1) val version: Int = 1,
    @ProtoNumber(2) val statusGroupId: String,
    @ProtoNumber(3) val completedTagId: String,
    @ProtoNumber(4) val defaultTagId: String,
    @ProtoNumber(5) val globalBoardId: String,
    @ProtoNumber(6) val tasks: List<ArchivedTask> = emptyList(),
    @ProtoNumber(7) val groups: List<ArchivedGroup> = emptyList(),
    @ProtoNumber(8) val tags: List<ArchivedTag> = emptyList(),
    @ProtoNumber(9) val boards: List<ArchivedBoard> = emptyList(),
    @ProtoNumber(10) val configurations: List<ArchivedConfiguration> = emptyList(),
    @ProtoNumber(11) val columns: List<ArchivedColumn> = emptyList(),
    @ProtoNumber(12) val assignments: List<ArchivedAssignment> = emptyList(),
    @ProtoNumber(13) val memberships: List<ArchivedMembership> = emptyList(),
    @ProtoNumber(14) val orders: List<ArchivedOrder> = emptyList(),
    @ProtoNumber(15) val references: List<ArchivedObjectReference> = emptyList(),
    @ProtoNumber(16) val reminders: List<ArchivedReminder> = emptyList(),
)

/**
 * A reference to an archived note or folder names it as `note.v1` / `folder.v1` with its ID in the archive, the
 * same in every backup version; the import maps that to the new local object. Only a reference whose object is not
 * in the archive (an invalidated one) can keep a `note.v2` / `folder.v2` identity.
 */
private val ARCHIVED_NOTE_KINDS = setOf(ObjectKinds.LEGACY_NOTE, ObjectKinds.NOTE)
private val ARCHIVED_TARGET_KINDS = ARCHIVED_NOTE_KINDS + setOf(ObjectKinds.LEGACY_FOLDER, ObjectKinds.FOLDER)

private const val MISSING_PREFIX = "missing:"

/** The local ID of a note of another device can be that of a different note in the archive. */
private fun ObjectIdentity.outsideArchive(): ObjectIdentity =
    if (kind in setOf(ObjectKinds.LEGACY_NOTE, ObjectKinds.LEGACY_FOLDER) && !id.startsWith(MISSING_PREFIX)) copy(id = MISSING_PREFIX + id) else this

/**
 * [archivedTarget] gives the identity a reference target has inside the archive (see [ARCHIVED_NOTE_KINDS]), or null if
 * it is not in there. Then the reference is archived as invalidated, or the import would refuse the archive: a task from
 * another device can link to a note this one does not have.
 */
internal fun TaskSnapshot.toArchive(
    archivedTarget: (ObjectIdentity) -> ObjectIdentity? = { it },
): ArchivedTaskLibrary = ArchivedTaskLibrary(
    statusGroupId = roles.statusGroupId,
    completedTagId = roles.completedTagId,
    defaultTagId = roles.defaultTagId,
    globalBoardId = roles.globalBoardId,
    tasks = tasks.values.map { task ->
        ArchivedTask(
            task.id, task.title, task.createdAtUtcMillis, task.updatedAtUtcMillis,
            task.description, TextFormat.MARKDOWN.name, task.materials, task.materialsFormat.name,
            task.dueAtUtcMillis, task.dueDateOnly, task.deletedAtUtcMillis,
            task.hasCompletionHistory, task.previousStatusTagId, task.materialsEnabled,
            task.dueReminderLeadMinutes,
        )
    },
    groups = groups.values.map { ArchivedGroup(it.id, it.name, it.selection.name) },
    tags = tags.values.map { ArchivedTag(it.id, it.groupId, it.name, it.enabled, it.color) },
    boards = boards.values.map { ArchivedBoard(it.id, it.name, it.activeScope, it.sort.name) },
    configurations = configurations.map { ArchivedConfiguration(it.boardId, it.scope, it.defaultColumnKey) },
    columns = columns.map { ArchivedColumn(it.boardId, it.groupId, it.tagId, it.displayName, it.position) },
    assignments = assignments.map { ArchivedAssignment(it.taskId, it.tagId) },
    memberships = memberships.map { ArchivedMembership(it.boardId, it.taskId) },
    orders = orders.map { ArchivedOrder(it.boardId, it.scope, it.columnKey, it.taskId, it.position) },
    references = references.map { reference ->
        val target = archivedTarget(reference.target)
        ArchivedObjectReference(
            reference.id,
            ArchivedObjectIdentity(reference.source.kind, reference.source.id),
            (target ?: reference.target.outsideArchive()).let { ArchivedObjectIdentity(it.kind, it.id) },
            reference.role,
            reference.invalidated || target == null,
        )
    },
    reminders = reminders.values.map { ArchivedReminder(it.id, it.taskId, it.atUtcMillis, it.message) },
)

internal fun ArchivedTaskLibrary.toSnapshot(): TaskSnapshot {
    require(version == 1) { "Unsupported task archive version: $version" }

    fun <T, K> unique(values: List<T>, key: (T) -> K, label: String): Set<T> {
        require(values.map(key).distinct().size == values.size) { "Duplicate $label" }
        return values.toSet().also { require(it.size == values.size) { "Duplicate $label" } }
    }

    fun <T> byId(values: List<T>, id: (T) -> String, label: String): Map<String, T> {
        require(values.all { id(it).isNotBlank() }) { "Blank $label ID" }
        return unique(values, id, "$label ID").associateBy(id)
    }

    val taskMap = byId(tasks, { it.id }, "task").mapValues { (_, task) ->
        enumValueOf<TextFormat>(task.descriptionFormat)
        TaskRecord(
            task.id, task.title, task.createdAtUtcMillis, task.updatedAtUtcMillis,
            task.description, TextFormat.MARKDOWN, task.materials,
            enumValueOf(task.materialsFormat), task.dueAtUtcMillis, task.dueDateOnly,
            task.deletedAtUtcMillis, task.hasCompletionHistory, task.previousStatusTagId,
            task.materialsEnabled ?: (task.materials.isNotEmpty() || references.any {
                it.source.kind == ObjectKinds.TASK && it.source.id == task.id && it.role == TaskLinkRoles.MATERIAL
            }),
            task.dueReminderLeadMinutes,
        )
    }
    // The lists are in display order.
    val groupMap = byId(groups, { it.id }, "group").values.mapIndexed { index, group ->
        TagGroup(group.id, group.name, enumValueOf(group.selection), index.toLong())
    }.associateBy { it.id }
    val tagMap = byId(tags, { it.id }, "tag").values.mapIndexed { index, tag ->
        TaskTag(tag.id, tag.groupId, tag.name, tag.enabled, tag.color, index.toLong())
    }.associateBy { it.id }
    val boardMap = byId(boards, { it.id }, "board").mapValues { (_, board) ->
        TaskBoard(board.id, board.name, board.activeScope, enumValueOf(board.sort))
    }
    val refs = references.map { reference ->
        require(reference.id.isNotBlank() && reference.source.id.isNotBlank() && reference.target.id.isNotBlank()) {
            "Blank reference identity"
        }
        require(reference.source.kind == ObjectKinds.TASK) { "Unsupported reference source kind: ${reference.source.kind}" }
        require(reference.target.kind in ARCHIVED_TARGET_KINDS) {
            "Unsupported reference target kind: ${reference.target.kind}"
        }
        require(reference.role == TaskLinkRoles.DESCRIPTION || reference.role == TaskLinkRoles.MATERIAL) {
            "Unsupported reference role: ${reference.role}"
        }
        require(reference.role != TaskLinkRoles.DESCRIPTION || reference.target.kind in ARCHIVED_NOTE_KINDS) {
            "Description references must target notes"
        }
        ObjectReference(
            reference.id,
            ObjectIdentity(reference.source.kind, reference.source.id),
            ObjectIdentity(reference.target.kind, reference.target.id),
            reference.role,
            reference.invalidated,
        )
    }
    require(refs.map { Triple(it.source, it.target, it.role) }.distinct().size == refs.size) {
        "Duplicate source/target/role reference"
    }
    require(refs.groupBy { it.source.id to it.role }.all { (key, values) ->
        key.second != TaskLinkRoles.DESCRIPTION || values.size <= 1
    }) { "Multiple description references" }

    val state = TaskSnapshot(
        roles = TaskRoles(statusGroupId, completedTagId, defaultTagId, globalBoardId),
        tasks = taskMap,
        groups = groupMap,
        tags = tagMap,
        boards = boardMap,
        configurations = unique(configurations, { it.boardId to it.scope }, "configuration")
            .map { BoardConfiguration(it.boardId, it.scope, it.defaultColumnKey) }.toSet(),
        columns = unique(columns, { Triple(it.boardId, it.groupId, it.tagId) }, "column")
            .map { TagColumn(it.boardId, it.groupId, it.tagId, it.displayName, it.position) }.toSet(),
        assignments = unique(assignments, { it.taskId to it.tagId }, "assignment")
            .map { TaskTagAssignment(it.taskId, it.tagId) }.toSet(),
        memberships = unique(memberships, { it.boardId to it.taskId }, "membership")
            .map { BoardMembership(it.boardId, it.taskId) }.toSet(),
        orders = unique(orders, { listOf(it.boardId, it.scope, it.columnKey, it.taskId) }, "order")
            .map { TaskOrder(it.boardId, it.scope, it.columnKey, it.taskId, it.position) }.toSet(),
        references = unique(refs, { it.id }, "reference ID"),
        reminders = byId(reminders, { it.id }, "reminder").mapValues { (_, reminder) ->
            TaskReminder(reminder.id, reminder.taskId, reminder.atUtcMillis, reminder.message)
        },
    )
    TaskRepository.validate(state)
    require((state.tasks.values.mapNotNull { it.previousStatusTagId }).all { id ->
        id.isNotBlank() && (state.tags[id] == null || state.tags.getValue(id).groupId == state.roles.statusGroupId)
    }) { "Previous status tag must belong to status group when present" }
    require(state.columns.all { column ->
        state.configurations.any { it.boardId == column.boardId && it.scope == TaskScopes.tags(column.groupId) }
    }) { "Column has no matching group-scope configuration" }
    state.configurations.forEach { configuration ->
        configuration.defaultColumnKey?.let { key ->
            checkColumn(state, configuration.boardId, configuration.scope, key, requireVisible = true)
        }
    }
    state.orders.forEach { order ->
        require(state.configurations.any { it.boardId == order.boardId && it.scope == order.scope }) {
            "Order has no matching configuration"
        }
        // Removing a membership preserves that board's old manual order for a later re-add.
        checkColumn(state, order.boardId, order.scope, order.columnKey, requireVisible = false)
    }
    return state
}

private fun checkColumn(
    state: TaskSnapshot,
    boardId: String,
    scope: String,
    key: String,
    requireVisible: Boolean,
) {
    if (scope == TaskScopes.DATES) {
        require(key == TaskScopes.UNDATED || key.startsWith("date:").also {
            if (it) LocalDate.parse(key.removePrefix("date:"))
        }) { "Invalid date column key" }
        return
    }
    val groupId = TaskScopes.group(scope) ?: error("Invalid task scope: $scope")
    require(groupId in state.groups) { "Unknown task scope group" }
    if (key == TaskScopes.FALLBACK) return
    require(key.startsWith("tag:")) { "Invalid tag column key" }
    val tag = state.tags[key.removePrefix("tag:")] ?: error("Unknown tag column")
    require(tag.groupId == groupId) { "Tag column outside scope" }
    if (requireVisible) {
        require(state.columns.any { it.boardId == boardId && it.groupId == groupId && it.tagId == tag.id }) {
            "Default tag column is not configured"
        }
    }
}
