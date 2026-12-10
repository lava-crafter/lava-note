// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.tasks

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Update
import androidx.room.Query

@Dao
internal interface TaskDao {
    @Query("SELECT * FROM tasks") suspend fun tasks(): List<TaskEntity>
    @Query("SELECT * FROM task_tag_groups") suspend fun groups(): List<TaskTagGroupEntity>
    @Query("SELECT * FROM task_tags") suspend fun tags(): List<TaskTagEntity>
    @Query("SELECT * FROM task_boards") suspend fun boards(): List<TaskBoardEntity>
    @Query("SELECT * FROM task_board_configurations") suspend fun configurations(): List<TaskBoardConfigurationEntity>
    @Query("SELECT * FROM task_tag_columns") suspend fun columns(): List<TaskTagColumnEntity>
    @Query("SELECT * FROM task_tag_assignments") suspend fun assignments(): List<TaskTagAssignmentEntity>
    @Query("SELECT * FROM task_board_memberships") suspend fun memberships(): List<TaskBoardMembershipEntity>
    @Query("SELECT * FROM task_orders") suspend fun orders(): List<TaskOrderEntity>
    @Query("SELECT * FROM task_references") suspend fun references(): List<TaskReferenceEntity>
    @Query("SELECT * FROM task_reminders") suspend fun reminders(): List<TaskReminderEntity>
    @Query("SELECT * FROM task_roles WHERE singletonId = 1") suspend fun roles(): TaskRoleEntity?

    @Query("UPDATE tasks SET updatedAtUtcMillis = :now WHERE id IN (SELECT sourceId FROM task_references WHERE sourceKind = :sourceKind AND targetKind = :targetKind AND targetId = :targetId AND invalidated = 0)")
    suspend fun touchReferencingTasks(sourceKind: String, targetKind: String, targetId: String, now: Long)

    @Query("UPDATE task_references SET invalidated = 1 WHERE targetKind = :targetKind AND targetId = :targetId AND invalidated = 0")
    suspend fun invalidateTarget(targetKind: String, targetId: String)

    @Insert suspend fun putTasks(rows: List<TaskEntity>)
    @Insert suspend fun putGroups(rows: List<TaskTagGroupEntity>)
    @Insert suspend fun putTags(rows: List<TaskTagEntity>)
    @Insert suspend fun putBoards(rows: List<TaskBoardEntity>)
    @Insert suspend fun putConfigurations(rows: List<TaskBoardConfigurationEntity>)
    @Insert suspend fun putColumns(rows: List<TaskTagColumnEntity>)
    @Insert suspend fun putAssignments(rows: List<TaskTagAssignmentEntity>)
    @Insert suspend fun putMemberships(rows: List<TaskBoardMembershipEntity>)
    @Insert suspend fun putOrders(rows: List<TaskOrderEntity>)
    @Insert suspend fun putReferences(rows: List<TaskReferenceEntity>)
    @Insert suspend fun putReminders(rows: List<TaskReminderEntity>)
    @Update suspend fun putRoles(row: TaskRoleEntity)
    @Update suspend fun updateTasks(rows: List<TaskEntity>)
    @Update suspend fun updateGroups(rows: List<TaskTagGroupEntity>)
    @Update suspend fun updateTags(rows: List<TaskTagEntity>)
    @Update suspend fun updateBoards(rows: List<TaskBoardEntity>)
    @Update suspend fun updateConfigurations(rows: List<TaskBoardConfigurationEntity>)
    @Update suspend fun updateColumns(rows: List<TaskTagColumnEntity>)
    @Update suspend fun updateAssignments(rows: List<TaskTagAssignmentEntity>)
    @Update suspend fun updateMemberships(rows: List<TaskBoardMembershipEntity>)
    @Update suspend fun updateOrders(rows: List<TaskOrderEntity>)
    @Update suspend fun updateReferences(rows: List<TaskReferenceEntity>)
    @Update suspend fun updateReminders(rows: List<TaskReminderEntity>)

    @Query("DELETE FROM tasks WHERE id = :id") suspend fun deleteTask(id: String)
    @Query("DELETE FROM task_tag_groups WHERE id = :id") suspend fun deleteGroup(id: String)
    @Query("DELETE FROM task_tags WHERE id = :id") suspend fun deleteTag(id: String)
    @Query("DELETE FROM task_boards WHERE id = :id") suspend fun deleteBoard(id: String)
    @Query("DELETE FROM task_board_configurations WHERE boardId = :board AND scope = :scope") suspend fun deleteConfiguration(board: String, scope: String)
    @Query("DELETE FROM task_tag_columns WHERE boardId = :board AND groupId = :group AND tagId = :tag") suspend fun deleteColumn(board: String, group: String, tag: String)
    @Query("DELETE FROM task_tag_assignments WHERE taskId = :task AND tagId = :tag") suspend fun deleteAssignment(task: String, tag: String)
    @Query("DELETE FROM task_board_memberships WHERE boardId = :board AND taskId = :task") suspend fun deleteMembership(board: String, task: String)
    @Query("DELETE FROM task_orders WHERE boardId = :board AND scope = :scope AND columnKey = :column AND taskId = :task") suspend fun deleteOrder(board: String, scope: String, column: String, task: String)
    @Query("DELETE FROM task_references WHERE id = :id") suspend fun deleteReference(id: String)
    @Query("DELETE FROM task_reminders WHERE id = :id") suspend fun deleteReminder(id: String)
}
