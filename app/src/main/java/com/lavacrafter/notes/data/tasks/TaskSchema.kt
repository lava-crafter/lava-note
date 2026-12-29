// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.tasks

import androidx.sqlite.db.SupportSQLiteDatabase
import com.lavacrafter.notes.tasks.domain.TaskDefaults
import java.util.Locale

/** Version 9 DDL. Room validates this against its generated schema on upgrade. */
internal object TaskSchema {
    fun create(db: SupportSQLiteDatabase) {
        listOf(
            "CREATE TABLE tasks (id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, createdAtUtcMillis INTEGER NOT NULL, updatedAtUtcMillis INTEGER NOT NULL, description TEXT NOT NULL, descriptionFormat TEXT NOT NULL, materials TEXT NOT NULL, materialsFormat TEXT NOT NULL, dueAtUtcMillis INTEGER, dueDateOnly INTEGER NOT NULL, deletedAtUtcMillis INTEGER, hasCompletionHistory INTEGER NOT NULL, previousStatusTagId TEXT)",
            "CREATE TABLE task_tag_groups (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, normalizedName TEXT NOT NULL, selection TEXT NOT NULL)",
            "CREATE UNIQUE INDEX index_task_tag_groups_normalizedName ON task_tag_groups(normalizedName)",
            "CREATE TABLE task_tags (id TEXT NOT NULL PRIMARY KEY, groupId TEXT NOT NULL, name TEXT NOT NULL, normalizedName TEXT NOT NULL, enabled INTEGER NOT NULL, color TEXT)",
            "CREATE UNIQUE INDEX index_task_tags_groupId_normalizedName ON task_tags(groupId, normalizedName)",
            "CREATE TABLE task_boards (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, activeScope TEXT NOT NULL, sort TEXT NOT NULL)",
            "CREATE TABLE task_board_configurations (boardId TEXT NOT NULL, scope TEXT NOT NULL, defaultColumnKey TEXT, PRIMARY KEY(boardId, scope))",
            "CREATE TABLE task_tag_columns (boardId TEXT NOT NULL, groupId TEXT NOT NULL, tagId TEXT NOT NULL, displayName TEXT, position INTEGER NOT NULL, PRIMARY KEY(boardId, groupId, tagId))",
            "CREATE TABLE task_tag_assignments (taskId TEXT NOT NULL, tagId TEXT NOT NULL, PRIMARY KEY(taskId, tagId))",
            "CREATE TABLE task_board_memberships (boardId TEXT NOT NULL, taskId TEXT NOT NULL, PRIMARY KEY(boardId, taskId))",
            "CREATE TABLE task_orders (boardId TEXT NOT NULL, scope TEXT NOT NULL, columnKey TEXT NOT NULL, taskId TEXT NOT NULL, position INTEGER NOT NULL, PRIMARY KEY(boardId, scope, columnKey, taskId))",
            "CREATE TABLE task_roles (singletonId INTEGER NOT NULL PRIMARY KEY, statusGroupId TEXT NOT NULL, completedTagId TEXT NOT NULL, defaultTagId TEXT NOT NULL, globalBoardId TEXT NOT NULL)",
            "CREATE TABLE task_references (id TEXT NOT NULL PRIMARY KEY, sourceKind TEXT NOT NULL, sourceId TEXT NOT NULL, targetKind TEXT NOT NULL, targetId TEXT NOT NULL, role TEXT NOT NULL, invalidated INTEGER NOT NULL)",
            "CREATE INDEX index_task_references_sourceKind_sourceId ON task_references(sourceKind, sourceId)",
            "CREATE INDEX index_task_references_targetKind_targetId ON task_references(targetKind, targetId)",
        ).forEach(db::execSQL)
    }

    /** Called ONLY by onCreate, within its database transaction. */
    fun initialize(db: SupportSQLiteDatabase) {
        initializeVersion9(db)
        numberLabels(db)
    }

    /** What the 8->9 migration starts with. The tables of a new database have more columns, so the tag inserts name theirs. */
    fun initializeVersion9(db: SupportSQLiteDatabase) {
        val seed = TaskDefaults.snapshot()
        seed.groups.values.forEach { db.execSQL("INSERT INTO task_tag_groups (id, name, normalizedName, selection) VALUES (?, ?, ?, ?)", arrayOf(it.id, it.name, it.name.lowercase(Locale.ROOT), it.selection.name)) }
        seed.tags.values.forEach { db.execSQL("INSERT INTO task_tags (id, groupId, name, normalizedName, enabled, color) VALUES (?, ?, ?, ?, ?, ?)", arrayOf<Any?>(it.id, it.groupId, it.name, it.name.lowercase(Locale.ROOT), if (it.enabled) 1 else 0, it.color)) }
        seed.boards.values.forEach { db.execSQL("INSERT INTO task_boards VALUES (?, ?, ?, ?)", arrayOf(it.id, it.name, it.activeScope, it.sort.name)) }
        seed.configurations.forEach { db.execSQL("INSERT INTO task_board_configurations VALUES (?, ?, ?)", arrayOf(it.boardId, it.scope, it.defaultColumnKey)) }
        seed.columns.forEach { db.execSQL("INSERT INTO task_tag_columns VALUES (?, ?, ?, ?, ?)", arrayOf<Any?>(it.boardId, it.groupId, it.tagId, it.displayName, it.position)) }
        val roles = seed.roles
        db.execSQL("INSERT INTO task_roles VALUES (1, ?, ?, ?, ?)", arrayOf(roles.statusGroupId, roles.completedTagId, roles.defaultTagId, roles.globalBoardId))
    }

    /**
     * Numbers groups and tags in the order of their rows. That is how they were shown before they had a position; a query
     * for the IDs alone would read them from the index of the key, in ID order.
     */
    fun numberLabels(db: SupportSQLiteDatabase) {
        for (table in listOf("task_tag_groups", "task_tags")) {
            db.execSQL("UPDATE $table SET position = (SELECT COUNT(*) FROM $table AS earlier WHERE earlier.rowid < $table.rowid)")
        }
    }
}
