// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.tasks

import androidx.room.Entity
import androidx.room.ColumnInfo
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "tasks")
data class TaskEntity(@PrimaryKey val id: String, val title: String, val createdAtUtcMillis: Long, val updatedAtUtcMillis: Long,
    val description: String, val descriptionFormat: String, val materials: String, val materialsFormat: String,
    val dueAtUtcMillis: Long?, val dueDateOnly: Boolean, val deletedAtUtcMillis: Long?, val hasCompletionHistory: Boolean,
    val previousStatusTagId: String?, @ColumnInfo(defaultValue = "0") val materialsEnabled: Boolean = false,
    val dueReminderLeadMinutes: Int? = null)

@Entity(tableName = "task_reminders", indices = [Index(value = ["taskId"]), Index(value = ["atUtcMillis"])])
data class TaskReminderEntity(@PrimaryKey val id: String, val taskId: String, val atUtcMillis: Long, val message: String)

@Entity(tableName = "task_tag_groups", indices = [Index(value = ["normalizedName"], unique = true)])
data class TaskTagGroupEntity(@PrimaryKey val id: String, val name: String, val normalizedName: String, val selection: String,
    @ColumnInfo(defaultValue = "0") val position: Long = 0)

@Entity(tableName = "task_tags", indices = [Index(value = ["groupId", "normalizedName"], unique = true)])
data class TaskTagEntity(@PrimaryKey val id: String, val groupId: String, val name: String, val normalizedName: String,
    val enabled: Boolean, val color: String?, @ColumnInfo(defaultValue = "0") val position: Long = 0)

@Entity(tableName = "task_boards")
data class TaskBoardEntity(@PrimaryKey val id: String, val name: String, val activeScope: String, val sort: String)

@Entity(tableName = "task_board_configurations", primaryKeys = ["boardId", "scope"])
data class TaskBoardConfigurationEntity(val boardId: String, val scope: String, val defaultColumnKey: String?)

@Entity(tableName = "task_tag_columns", primaryKeys = ["boardId", "groupId", "tagId"])
data class TaskTagColumnEntity(val boardId: String, val groupId: String, val tagId: String, val displayName: String?, val position: Long)

@Entity(tableName = "task_tag_assignments", primaryKeys = ["taskId", "tagId"])
data class TaskTagAssignmentEntity(val taskId: String, val tagId: String)

@Entity(tableName = "task_board_memberships", primaryKeys = ["boardId", "taskId"])
data class TaskBoardMembershipEntity(val boardId: String, val taskId: String)

@Entity(tableName = "task_orders", primaryKeys = ["boardId", "scope", "columnKey", "taskId"])
data class TaskOrderEntity(val boardId: String, val scope: String, val columnKey: String, val taskId: String, val position: Long)

/** A single row carries the system roles and is also the bootstrap-complete marker. */
@Entity(tableName = "task_roles")
data class TaskRoleEntity(@PrimaryKey val singletonId: Int = 1, val statusGroupId: String, val completedTagId: String,
    val defaultTagId: String, val globalBoardId: String)

@Entity(tableName = "task_references", indices = [Index("sourceKind", "sourceId"), Index("targetKind", "targetId")])
data class TaskReferenceEntity(@PrimaryKey val id: String, val sourceKind: String, val sourceId: String,
    val targetKind: String, val targetId: String, val role: String, val invalidated: Boolean)
