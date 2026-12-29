// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.domain

import com.lavacrafter.notes.references.ObjectReference
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

enum class TagSelection { SINGLE, MULTIPLE }
@kotlinx.serialization.Serializable
enum class TextFormat { PLAIN, MARKDOWN }
enum class TaskSort { MANUAL, DUE, CREATED, MODIFIED, TITLE }

data class TaskRecord(
    val id: String,
    val title: String,
    val createdAtUtcMillis: Long,
    val updatedAtUtcMillis: Long,
    val description: String = "",
    val descriptionFormat: TextFormat = TextFormat.MARKDOWN,
    val materials: String = "",
    val materialsFormat: TextFormat = TextFormat.PLAIN,
    val dueAtUtcMillis: Long? = null,
    val dueDateOnly: Boolean = false,
    val deletedAtUtcMillis: Long? = null,
    // Null previous tag + history=true means the user explicitly had no status.
    val hasCompletionHistory: Boolean = false,
    val previousStatusTagId: String? = null,
    val materialsEnabled: Boolean = false,
    /** Due reminder lead for this task: null follows the app setting, [DueReminder.OFF] turns it off. */
    val dueReminderLeadMinutes: Int? = null,
)

/** A reminder the user set on a task. A blank [message] shows the task title instead. */
data class TaskReminder(val id: String, val taskId: String, val atUtcMillis: Long, val message: String = "") {
    companion object { const val MAX_MESSAGE_LENGTH = 200 }
}

object DueReminder {
    /** Stored as a task's lead to turn its due reminder off regardless of the app setting. */
    const val OFF = -1
    /** The longest lead a task or the app setting may use: one week. */
    const val MAX_LEAD_MINUTES = 7 * 24 * 60
    /** The app's due reminder lead until the user changes it in settings. */
    const val DEFAULT_APP_LEAD_MINUTES = 60
    /** The leads offered in the editor and in settings, in minutes. */
    val LEADS = listOf(0, 15, 60, 3 * 60, 24 * 60)
    fun isValidLead(minutes: Int) = minutes in 0..MAX_LEAD_MINUTES
}
/** Groups are shown by [position]; only its relative value matters, and numbers can be missing. */
data class TagGroup(val id: String, val name: String, val selection: TagSelection, val position: Long = 0)
/** Tags are shown by [position], which is counted over the tags of all groups together. */
data class TaskTag(val id: String, val groupId: String, val name: String, val enabled: Boolean = true, val color: String? = null, val position: Long = 0)
/** The position that puts a new group or tag after those at [used]. */
internal fun positionAfter(used: List<Long>): Long = (used.maxOrNull() ?: -1) + 1
data class TaskRoles(val statusGroupId: String, val completedTagId: String, val defaultTagId: String, val globalBoardId: String)
data class TaskBoard(val id: String, val name: String, val activeScope: String, val sort: TaskSort = TaskSort.MANUAL)
data class BoardConfiguration(val boardId: String, val scope: String, val defaultColumnKey: String? = null)
data class TagColumn(val boardId: String, val groupId: String, val tagId: String, val displayName: String?, val position: Long)
data class TaskTagAssignment(val taskId: String, val tagId: String)
data class BoardMembership(val boardId: String, val taskId: String)
data class TaskOrder(val boardId: String, val scope: String, val columnKey: String, val taskId: String, val position: Long)

object TaskScopes {
    const val DATES = "dates"
    const val FALLBACK = "fallback"
    const val UNDATED = "undated"
    fun tags(groupId: String) = "tags:$groupId"
    fun tag(tagId: String) = "tag:$tagId"
    fun date(date: LocalDate) = "date:$date"
    fun group(scope: String): String? = scope.takeIf { it.startsWith("tags:") }?.removePrefix("tags:")
}

/** [groups] and [tags] of a stored library iterate in the order they are shown in. */
data class TaskSnapshot(
    val roles: TaskRoles,
    val tasks: Map<String, TaskRecord> = emptyMap(),
    val groups: Map<String, TagGroup> = emptyMap(),
    val tags: Map<String, TaskTag> = emptyMap(),
    val boards: Map<String, TaskBoard> = emptyMap(),
    val configurations: Set<BoardConfiguration> = emptySet(),
    val columns: Set<TagColumn> = emptySet(),
    val assignments: Set<TaskTagAssignment> = emptySet(),
    val memberships: Set<BoardMembership> = emptySet(),
    val orders: Set<TaskOrder> = emptySet(),
    val references: Set<ObjectReference> = emptySet(),
    val reminders: Map<String, TaskReminder> = emptyMap(),
) {
    fun isCompleted(taskId: String) = TaskTagAssignment(taskId, roles.completedTagId) in assignments
    fun tagsFor(taskId: String) = assignments.filter { it.taskId == taskId }.mapNotNull { tags[it.tagId] }
    fun remindersFor(taskId: String) = reminders.values.filter { it.taskId == taskId }.sortedWith(compareBy({ it.atUtcMillis }, { it.id }))
}

/**
 * Where a draft made for [boardId] and [columnKey] creates its task. It can be older than a sync that deleted the board
 * or tag, or gave it another ID: then this is the board of all tasks, and no column. Nor is there a column that a task
 * cannot be put in now: of another classification, hidden, or of a tag that was turned off.
 */
fun TaskSnapshot.editorPlace(boardId: String?, columnKey: String?): Pair<String?, String?> {
    val board = if (boardId == null || boardId in boards) boardId else roles.globalBoardId
    val shown = boards.getValue(board ?: roles.globalBoardId)
    val fits = when {
        columnKey == null -> false
        shown.activeScope == TaskScopes.DATES -> columnKey == TaskScopes.UNDATED || columnKey.startsWith("date:")
        columnKey == TaskScopes.FALLBACK -> true
        else -> tags[columnKey.removePrefix("tag:")]?.enabled == true && columns.any {
            it.boardId == shown.id && TaskScopes.tag(it.tagId) == columnKey && TaskScopes.tags(it.groupId) == shown.activeScope
        }
    }
    return board to columnKey.takeIf { fits }
}

/** Every date conversion uses a fresh device zone. Stored instants never change on a zone switch. */
class TaskTime(val clock: Clock = Clock.systemUTC(), val zone: () -> ZoneId = { ZoneId.systemDefault() }) {
    fun now() = clock.millis()
    fun today(): LocalDate = clock.instant().atZone(zone()).toLocalDate()
    fun dateOf(utcMillis: Long): LocalDate = java.time.Instant.ofEpochMilli(utcMillis).atZone(zone()).toLocalDate()
    fun input(date: LocalDate, time: LocalTime? = null): Long = date.atTime(time ?: LocalTime.of(23, 59)).atZone(zone()).toInstant().toEpochMilli()
    fun moveDate(task: TaskRecord, date: LocalDate): Long = input(date, if (task.dueDateOnly || task.dueAtUtcMillis == null) null
        else java.time.Instant.ofEpochMilli(task.dueAtUtcMillis).atZone(zone()).toLocalTime())
}

sealed interface DateHighlight {
    data object None : DateHighlight
    data object Today : DateHighlight
    data class Selected(val date: LocalDate) : DateHighlight
}

data class TaskFilter(val search: String = "", val requiredTagIds: Set<String> = emptySet(), val completed: Boolean? = null)
data class ProjectedTask(val task: TaskRecord, val highlighted: Boolean, val disabledTagIds: Set<String>)
data class ProjectedColumn(val key: String, val title: String, val tasks: List<ProjectedTask>, val highlighted: Boolean = false)
