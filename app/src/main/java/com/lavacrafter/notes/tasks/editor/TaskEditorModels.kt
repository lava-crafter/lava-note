// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.editor

import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import kotlinx.serialization.Serializable

/** Draft-only protocol, deliberately separate from the formal backup protocol and Room entities. */
@Serializable
data class EditorLink(val id: String? = null, val target: ObjectIdentity, val role: String, val invalidated: Boolean = false)

/** A reminder in the editor. [id] is chosen when the reminder is added and kept when it is saved. */
@Serializable
data class EditorReminder(val id: String, val atUtcMillis: Long, val message: String = "") {
    companion object {
        /** The stored form: messages trimmed, ordered by time. Blank IDs and over-long messages are refused on save. */
        fun normalized(reminders: List<EditorReminder>) = reminders.map { it.copy(message = it.message.trim()) }
            .sortedWith(compareBy({ it.atUtcMillis }, { it.id }))
    }
}

@Serializable
data class TaskEditValues(
    val title: String = "",
    val description: String = "",
    val descriptionFormat: TextFormat = TextFormat.MARKDOWN,
    val materials: String = "",
    val materialsFormat: TextFormat = TextFormat.PLAIN,
    val dueAtUtcMillis: Long? = null,
    val dueDateOnly: Boolean = false,
    val tagIds: Set<String> = emptySet(),
    val links: List<EditorLink> = emptyList(),
    /** Unapplied form inputs are draft state too; invalid input must survive process recovery. */
    val dueDateInput: String? = null,
    val dueTimeInput: String? = null,
    val materialsEnabled: Boolean = false,
    /** Null follows the app setting; [DueReminder.OFF] turns the due reminder off. */
    val dueReminderLeadMinutes: Int? = null,
    val reminders: List<EditorReminder> = emptyList(),
) {
    companion object {
        fun from(snapshot: TaskSnapshot, id: String, includeDeleted: Boolean = false): TaskEditValues {
            val task = requireNotNull(snapshot.tasks[id]) { "Task no longer exists" }
            require(includeDeleted || task.deletedAtUtcMillis == null) { "Task is in Trash" }
            return TaskEditValues(task.title, task.description, TextFormat.MARKDOWN, task.materials,
                task.materialsFormat, task.dueAtUtcMillis, task.dueDateOnly,
                snapshot.assignments.filter { it.taskId == id }.mapTo(linkedSetOf()) { it.tagId },
                snapshot.references.filter { it.source == ObjectIdentity(ObjectKinds.TASK, id) }
                    .sortedWith(compareBy({ it.role }, { it.id })).map { EditorLink(it.id, it.target, it.role, it.invalidated) },
                materialsEnabled = task.materialsEnabled, dueReminderLeadMinutes = task.dueReminderLeadMinutes,
                reminders = snapshot.remindersFor(id).map { EditorReminder(it.id, it.atUtcMillis, it.message) })
        }
    }
}

/**
 * Adds [reminder], or replaces the one with its ID. The list stays in its stored form, so a saved
 * draft compares equal to the formal value it was saved as.
 */
fun TaskEditValues.withReminder(reminder: EditorReminder): TaskEditValues =
    copy(reminders = EditorReminder.normalized(reminders.filterNot { it.id == reminder.id } + reminder))

fun TaskEditValues.withoutReminder(id: String): TaskEditValues = copy(reminders = reminders.filterNot { it.id == id })

@Serializable
data class TaskEditorSession(
    val sessionId: String,
    val taskId: String? = null,
    val creationId: String,
    val boardId: String? = null,
    val columnKey: String? = null,
    val baseline: TaskEditValues? = null,
    val value: TaskEditValues,
    val revision: Long = 0,
    val schemaVersion: Int = 1,
    val prefillTarget: ObjectIdentity? = null,
    /** Whether [value] has a status, which its tags no longer say once a sync deleted one; null in older drafts. */
    val hasStatus: Boolean? = null,
)

/**
 * Whether this has a tag of the status group. A tag that is gone may have been one: then it is what [before] had,
 * unless that was one that is still there and was removed.
 */
fun TaskEditValues.hasStatus(library: TaskSnapshot, before: TaskEditorSession?): Boolean? {
    fun known(value: TaskEditValues) = value.tagIds.any { library.tags[it]?.groupId == library.roles.statusGroupId }
    return when {
        known(this) -> true
        tagIds.all { it in library.tags } || (before != null && known(before.value)) -> false
        else -> before?.hasStatus
    }
}

data class EditorResolvedLink(val link: EditorLink, val target: ResolvedTarget)
sealed interface EditorAction {
    data object Close : EditorAction
    data class OpenTarget(val link: EditorLink) : EditorAction
    data class OpenWebLink(val url: String) : EditorAction
}
sealed interface TaskDetailAction {
    data object Complete : TaskDetailAction
    data object Reopen : TaskDetailAction
    data object Copy : TaskDetailAction
    data object Delete : TaskDetailAction
    data object Restore : TaskDetailAction
    data object PermanentlyDelete : TaskDetailAction
    data class CreateBoard(val name: String) : TaskDetailAction
    data class Membership(val operation: TaskBatchOperation) : TaskDetailAction
    data class Move(val drop: TaskDrop) : TaskDetailAction
}
enum class EditorSaveStatus { SAVED, PENDING, INVALID, FAILED, CONFLICT }
sealed interface TaskEditorEvent {
    data class ActionSucceeded(val taskId: String, val action: TaskDetailAction) : TaskEditorEvent
    data class Saved(val taskId: String) : TaskEditorEvent
    data object DraftRetained : TaskEditorEvent
    data object Closed : TaskEditorEvent
    data class OpenTarget(val target: ResolvedTarget) : TaskEditorEvent
    data class OpenWebLink(val url: String) : TaskEditorEvent
}
data class TaskEditorUiState(
    val session: TaskEditorSession? = null,
    val snapshot: TaskSnapshot? = null,
    val loading: Boolean = true,
    val busy: Boolean = false,
    val error: String? = null,
    val conflicts: Set<String> = emptySet(),
    val resolvedLinks: List<EditorResolvedLink> = emptyList(),
    val editing: Boolean = true,
    val saving: Boolean = false,
    val saveStatus: EditorSaveStatus = EditorSaveStatus.SAVED,
) {
    val trashed: Boolean get() = snapshot?.tasks?.get(session?.taskId)?.deletedAtUtcMillis != null
    val dirty: Boolean get() = session?.let { it.baseline == null || it.value != it.baseline } ?: false
}

sealed interface EditorCommit {
    data class Saved(val taskId: String, val value: TaskEditValues) : EditorCommit
    data class Conflict(val fields: Set<String>) : EditorCommit
}
