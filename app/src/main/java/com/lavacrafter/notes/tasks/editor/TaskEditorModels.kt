package com.lavacrafter.notes.tasks.editor

import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import kotlinx.serialization.Serializable

/** Draft-only protocol, deliberately separate from the formal backup protocol and Room entities. */
@Serializable
data class EditorLink(val id: String? = null, val target: ObjectIdentity, val role: String, val invalidated: Boolean = false)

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
) {
    companion object {
        fun from(snapshot: TaskSnapshot, id: String): TaskEditValues {
            val task = requireNotNull(snapshot.tasks[id]) { "Task no longer exists" }
            require(task.deletedAtUtcMillis == null) { "Task is in Trash" }
            return TaskEditValues(task.title, task.description, TextFormat.MARKDOWN, task.materials,
                task.materialsFormat, task.dueAtUtcMillis, task.dueDateOnly,
                snapshot.assignments.filter { it.taskId == id }.mapTo(linkedSetOf()) { it.tagId },
                snapshot.references.filter { it.source == ObjectIdentity(ObjectKinds.TASK, id) }
                    .sortedWith(compareBy({ it.role }, { it.id })).map { EditorLink(it.id, it.target, it.role, it.invalidated) },
                materialsEnabled = task.materialsEnabled)
        }
    }
}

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
)

data class EditorResolvedLink(val link: EditorLink, val target: ResolvedTarget)
sealed interface EditorAction {
    data object Close : EditorAction
    data class OpenTarget(val link: EditorLink) : EditorAction
    data class OpenWebLink(val url: String) : EditorAction
}
enum class EditorSaveStatus { SAVED, PENDING, INVALID, FAILED, CONFLICT }
sealed interface TaskEditorEvent {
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
    val saving: Boolean = false,
    val saveStatus: EditorSaveStatus = EditorSaveStatus.SAVED,
) {
    val dirty: Boolean get() = session?.let { it.baseline == null || it.value != it.baseline } ?: false
}

sealed interface EditorCommit {
    data class Saved(val taskId: String, val value: TaskEditValues) : EditorCommit
    data class Conflict(val fields: Set<String>) : EditorCommit
}
