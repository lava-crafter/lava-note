// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.domain

import com.lavacrafter.notes.references.ObjectIdentity
import java.time.LocalDate

data class TaskLinkInput(val target: ObjectIdentity, val role: String)
object TaskLinkRoles {
    const val DESCRIPTION = "description"
    const val MATERIAL = "material"
}
data class NewTask(
    val title: String,
    val description: String = "",
    val descriptionFormat: TextFormat = TextFormat.MARKDOWN,
    val materials: String = "",
    val materialsFormat: TextFormat = TextFormat.PLAIN,
    val dueAtUtcMillis: Long? = null,
    val dueDateOnly: Boolean = false,
    val tagIds: Set<String> = emptySet(),
    val links: List<TaskLinkInput> = emptyList(),
    val materialsEnabled: Boolean = false,
)
/** Explicit full-content update. Later editors must compare their baseline before calling this. */
data class TaskContent(
    val title: String,
    val description: String,
    val descriptionFormat: TextFormat,
    val materials: String,
    val materialsFormat: TextFormat,
    val materialsEnabled: Boolean,
)
sealed interface TaskBatchOperation {
    data class SetGroupTags(val groupId: String, val tagIds: Set<String>) : TaskBatchOperation
    data class AddTags(val tagIds: Set<String>) : TaskBatchOperation
    data class RemoveTags(val tagIds: Set<String>) : TaskBatchOperation
    data class SetDue(val utcMillis: Long?, val dateOnly: Boolean = false) : TaskBatchOperation
    data class AddToBoard(val boardId: String) : TaskBatchOperation
    data class RemoveFromBoard(val boardId: String) : TaskBatchOperation
    data class TransferBoard(val fromBoardId: String, val toBoardId: String) : TaskBatchOperation
    data object Complete : TaskBatchOperation
    data object Reopen : TaskBatchOperation
    data object Delete : TaskBatchOperation
}

/** Stable column identity and neighbour rather than a UI pixel position.
 * UI captures optional guards at gesture/menu admission; the transaction checks them again.
 */
data class TaskDrop(
    val taskId: String,
    val boardId: String,
    val scope: String,
    val sourceColumn: String,
    val targetColumn: String,
    val beforeTaskId: String? = null,
    val highlight: DateHighlight = DateHighlight.None,
    val filter: TaskFilter = TaskFilter(),
    val expectedSort: TaskSort? = null,
    val expectedColumns: Set<TagColumn>? = null,
    val expectedHighlightDate: LocalDate? = null,
    val expectedZoneId: String? = null,
)
