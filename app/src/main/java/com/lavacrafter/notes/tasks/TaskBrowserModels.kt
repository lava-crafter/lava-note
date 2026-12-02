// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import com.lavacrafter.notes.tasks.domain.*
import kotlinx.serialization.Serializable
import java.time.LocalDate

@Serializable
enum class TaskViewMode { BOARD, GROUPED, TRASH }
@Serializable
data class TaskViewPreference(val mode: TaskViewMode = TaskViewMode.BOARD, val groupId: String? = null)
@Serializable
data class TaskViewPreferences(val selectedBoardId: String? = null, val boards: Map<String, TaskViewPreference> = emptyMap())
@Serializable
data class TaskEditorRequest(
    val sessionId: String,
    val taskId: String? = null,
    val boardId: String? = null,
    val columnKey: String? = null,
    val prefillTarget: com.lavacrafter.notes.references.ObjectIdentity? = null,
)
@Serializable
data class TaskBrowserSession(
    val boardId: String? = null,
    val search: String = "",
    val requiredTagIds: Set<String> = emptySet(),
    val completed: Boolean? = null,
    val highlight: String? = null, // null, today, or ISO local date; manual dates never advance at midnight.
    val editor: TaskEditorRequest? = null,
)

data class TaskBrowserState(
    val snapshot: TaskSnapshot? = null,
    val session: TaskBrowserSession = TaskBrowserSession(),
    val view: TaskViewPreference = TaskViewPreference(),
    val columns: List<ProjectedColumn> = emptyList(),
    val trash: List<TaskRecord> = emptyList(),
    val loading: Boolean = true,
    val busy: Boolean = false,
    val error: String? = null,
    val batchRevision: Long = 0,
) {
    val board: TaskBoard? get() = snapshot?.boards?.get(session.boardId)
    val highlighting get() = session.highlight != null
}

fun TaskBrowserSession.dateHighlight(): DateHighlight = when (val value = highlight) {
    null -> DateHighlight.None
    "today" -> DateHighlight.Today
    else -> DateHighlight.Selected(LocalDate.parse(value))
}
