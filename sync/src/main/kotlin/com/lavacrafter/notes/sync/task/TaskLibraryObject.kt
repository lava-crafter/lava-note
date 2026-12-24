// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalSerializationApi::class)

package com.lavacrafter.notes.sync.task

import com.lavacrafter.notes.sync.model.ObjectKey
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber

// The task library as one object. docs/sync-tasks.proto is its schema and a test keeps the two in step;
// docs/sync-tasks.md has the rules. Fields are declared in the order of their numbers, and every default
// is the proto3 default of its type, so that a field left out and a field holding its default are the same
// bytes. Encode and decode with TaskLibraryCodec only: it puts everything in its canonical order.

/** Everything that belongs to a record is inside it, so that a record is kept or removed as a whole. */
@Serializable
@SerialName("TaskLibraryObject")
data class TaskLibraryObject(
    /** The oldest format version that can represent this content; the codec sets it. */
    @ProtoNumber(1) val format: Int = 0,
    @ProtoNumber(2) val roles: SyncRoles = SyncRoles(),
    @ProtoNumber(3) val groups: List<SyncTagGroup> = emptyList(),
    @ProtoNumber(4) val tasks: List<SyncTask> = emptyList(),
    @ProtoNumber(5) val boards: List<SyncBoard> = emptyList(),
) {
    companion object {
        const val TYPE = "task-library"
        val KEY = ObjectKey(TYPE, "main")
    }
}

@Serializable
@SerialName("Roles")
data class SyncRoles(
    @ProtoNumber(1) @SerialName("status_group_id") val statusGroupId: String = "",
    @ProtoNumber(2) @SerialName("completed_tag_id") val completedTagId: String = "",
    @ProtoNumber(3) @SerialName("default_tag_id") val defaultTagId: String = "",
    @ProtoNumber(4) @SerialName("global_board_id") val globalBoardId: String = "",
)

@Serializable
@SerialName("TagGroup")
data class SyncTagGroup(
    @ProtoNumber(1) val id: String = "",
    @ProtoNumber(2) val name: String = "",
    /** A task may have several tags of the group. */
    @ProtoNumber(3) val multiple: Boolean = false,
    @ProtoNumber(4) val tags: List<SyncTag> = emptyList(),
)

@Serializable
@SerialName("Tag")
data class SyncTag(
    @ProtoNumber(1) val id: String = "",
    @ProtoNumber(2) val name: String = "",
    @ProtoNumber(3) val disabled: Boolean = false,
    @ProtoNumber(4) val color: String? = null,
)

@Serializable
@SerialName("Task")
data class SyncTask(
    @ProtoNumber(1) val id: String = "",
    @ProtoNumber(2) val title: String = "",
    @ProtoNumber(3) @SerialName("created_at") val createdAt: Long = 0L,
    @ProtoNumber(4) @SerialName("updated_at") val updatedAt: Long = 0L,
    @ProtoNumber(5) val description: String = "",
    @ProtoNumber(6) val materials: String = "",
    @ProtoNumber(7) @SerialName("materials_markdown") val materialsMarkdown: Boolean = false,
    @ProtoNumber(8) @SerialName("materials_enabled") val materialsEnabled: Boolean = false,
    @ProtoNumber(9) @SerialName("due_at") val dueAt: Long? = null,
    @ProtoNumber(10) @SerialName("due_date_only") val dueDateOnly: Boolean = false,
    @ProtoNumber(11) @SerialName("due_reminder_lead_minutes") val dueReminderLeadMinutes: Int? = null,
    @ProtoNumber(12) @SerialName("deleted_at") val deletedAt: Long? = null,
    @ProtoNumber(13) @SerialName("completion_history") val completionHistory: Boolean = false,
    @ProtoNumber(14) @SerialName("previous_status_tag_id") val previousStatusTagId: String? = null,
    @ProtoNumber(15) @SerialName("tag_ids") val tagIds: List<String> = emptyList(),
    @ProtoNumber(16) val links: List<SyncLink> = emptyList(),
    @ProtoNumber(17) val reminders: List<SyncReminder> = emptyList(),
    /** Without the global board, which has every task. */
    @ProtoNumber(18) @SerialName("board_ids") val boardIds: List<String> = emptyList(),
)

@Serializable
@SerialName("Link")
data class SyncLink(
    @ProtoNumber(1) val id: String = "",
    @ProtoNumber(2) val role: String = "",
    @ProtoNumber(3) @SerialName("target_kind") val targetKind: String = "",
    @ProtoNumber(4) @SerialName("target_id") val targetId: String = "",
)

@Serializable
@SerialName("Reminder")
data class SyncReminder(
    @ProtoNumber(1) val id: String = "",
    @ProtoNumber(2) val at: Long = 0L,
    @ProtoNumber(3) val message: String = "",
)

@Serializable
@SerialName("Board")
data class SyncBoard(
    @ProtoNumber(1) val id: String = "",
    @ProtoNumber(2) val name: String = "",
    /** The [SyncBoardLayout.scope] it shows. */
    @ProtoNumber(3) @SerialName("active_scope") val activeScope: String = "",
    @ProtoNumber(4) val sort: BoardSort = BoardSort.MANUAL,
    @ProtoNumber(5) val layouts: List<SyncBoardLayout> = emptyList(),
)

@Serializable
@SerialName("BoardSort")
enum class BoardSort {
    @ProtoNumber(0) MANUAL,
    @ProtoNumber(1) DUE,
    @ProtoNumber(2) CREATED,
    @ProtoNumber(3) MODIFIED,
    @ProtoNumber(4) TITLE,
}

/** How a board looks when it is classified by [scope]: `dates` or `tags:<group ID>`. */
@Serializable
@SerialName("BoardLayout")
data class SyncBoardLayout(
    @ProtoNumber(1) val scope: String = "",
    @ProtoNumber(2) @SerialName("default_column_key") val defaultColumnKey: String? = null,
    /** In display order. */
    @ProtoNumber(3) val columns: List<SyncColumn> = emptyList(),
    @ProtoNumber(4) val orders: List<SyncColumnOrder> = emptyList(),
)

@Serializable
@SerialName("Column")
data class SyncColumn(
    @ProtoNumber(1) @SerialName("tag_id") val tagId: String = "",
    @ProtoNumber(2) @SerialName("display_name") val displayName: String? = null,
)

/** The manual order of the tasks of one column. */
@Serializable
@SerialName("ColumnOrder")
data class SyncColumnOrder(
    @ProtoNumber(1) @SerialName("column_key") val columnKey: String = "",
    @ProtoNumber(2) @SerialName("task_ids") val taskIds: List<String> = emptyList(),
)
